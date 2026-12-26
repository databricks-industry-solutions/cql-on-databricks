# Tables made by SQL on FHIR ViewDefinitions

If you flatten FHIR into tables with SQL on FHIR v2 ViewDefinitions, CQL can run over those tables (`BIND-VIEWDEF`).
Give the client the ViewDefinitions and their tables. You write no mapping back to FHIR. The client rebuilds each
FHIR type from its table and checks, for each measure, that the tables kept everything the measure reads. A measure
gives the answer it gives over the FHIR the tables came from, or it is refused before it runs, naming the fix.

Notebook [09_sql_on_fhir_views](../../../examples/09_sql_on_fhir_views.ipynb) shows every step on the example
patients. The rebuild and the check are specified in [data-binding.md](../../docs/data-binding.md), and the reasons
are in [view-definition-binding.md](../../../docs/decisions/view-definition-binding.md) (`DEC-VIEWDEF-BINDING`).

## Bind the tables

Read each ViewDefinition, then bind them with their tables. Two functions bind, and they make the same rebuilds
(`BIND-VIEWDEF-REBUILD`):

| | `bind_view_definitions` | `publish_view_definitions` |
|---|---|---|
| The tables | DataFrames, by ViewDefinition name | Tables, `catalog.schema.table`, by ViewDefinition name |
| The rebuilds | DataFrames of this Spark session | One view per type in a schema you name |
| Writes | Nothing to a catalog | One view per type. You need `CREATE TABLE` on the schema |
| A SQL warehouse run | Refused | Reads the views by name |
| Results kept | Never | Yes, tied to the rebuilds and the declarations |

```python
from cql_databricks.compiler import cql, use_resolvers
from cql_databricks.data_bindings.view_definitions import (bind_view_definitions, publish_view_definitions,
                                                           read_view_definition)

views = [read_view_definition(raw) for raw in view_definitions_json]

tables = {v.name: f"acme.analytics.{v.name}" for v in views}

# For this session only: nothing is written.
rebuilt = bind_view_definitions(spark, view_definitions=views,
                                frames={name: spark.table(table) for name, table in tables.items()})

# Or as views in a schema of your own, for Jobs and SQL warehouses.
rebuilt = publish_view_definitions(spark, "acme.fhir_rebuilt", view_definitions=views, tables=tables)

use_resolvers(data=rebuilt)
cql(library="AdultFluImmunization").with_measurement_period("2026-01-01", "2026-12-31").exec()
```

- The resource key comes from a column whose path is `getResourceKey()` or `id`. The patient comes from a
  `getReferenceKey(Patient)` column on `subject`, `patient`, `beneficiary` or `for`, outside any `forEach`. For
  `Patient`, the key is the patient.
- A rebuild holds only the paths a ViewDefinition keeps. CQL that reads any other path fails to compile, naming
  it. It is never read as null (`DATA-PATH-IN-SCHEMA`).
- Several ViewDefinitions may cover one type, each with a `where` the others fail. The type is their union
  (`BIND-VIEWDEF-UNION`). A resource two of them keep refuses the binding, naming both.
- `run_forward(spark, view, fhir=table)` makes a ViewDefinition's table from FHIR on the data contract, as a
  DataFrame (`BIND-VIEWDEF-FORWARD`). Use it to try a ViewDefinition on FHIR you already have.

## What the reader accepts

The client reads an allowlisted part of the specification (`BIND-VIEWDEF-SUBSET`). The full list is in
[data-binding.md](../../docs/data-binding.md#tables-made-by-viewdefinitions--bind-viewdef).

| Part | Accepted |
|---|---|
| A column path | Element names, `[0]`, `ofType(T)`, `extension('<url>')`, `.where(...)` with a simple condition, `first()`, `exists()`, `getResourceKey()`, `getReferenceKey(<Type>)`, `%rowIndex` |
| A select | `column`, a nested `select`, `forEach`, `forEachOrNull` |
| A view | `resource` of a type the compiler models, `constant`, `where` with a simple condition |

A column that calls any other function, such as `join()` or `iif()`, is opaque: the rebuild leaves it out, unless an
assertion says which FHIR path it equals. `unionAll`, `repeat`, `resolve()`, any other `%` variable, and a type the
compiler doesn't model are refused, naming the ViewDefinition and the construct.

## What each label means

Every path a rebuild keeps carries a label that says what the ViewDefinition did to it (`BIND-VIEWDEF-LOSS`).
`rebuilt.rebuilds[type].labels.table()` lists them.

| Label | What the ViewDefinition did | A measure may read it when |
|---|---|---|
| `exact` | Kept the value as the FHIR has it | Always |
| `unordered` | Kept a list as `forEach` rows, so its order is lost | It only tests codes in the list, and never reads it by position |
| `merged` | Kept the elements of a list as one, so which element a value came from is lost | The same as `unordered` |
| `subset(φ)` | Kept only the resources or elements where φ held, or those with a value the view kept | The resources: every retrieve of the type filters by codes that pass φ. The elements: it only tests codes that pass φ |
| `first-only` | Kept a list's first element only | Never |
| `arm-only(T)` | Kept a choice element in its `T` form only | Always. A read of another form reads a path that is `absent` |
| `truncated(p)` | Held a date or time as a SQL `DATE` or `TIMESTAMP`, so its source precision is unknown | It compares the value at year precision only |
| `opaque` | Computed the column with a function the client doesn't invert | Never |
| `absent` | Kept nothing at the path | Never |

The measure's reads come from the compiler (`EMIT-DESCRIBE-DATA-REQUIREMENTS`): each path, whether it is read whole,
by position, or only to test its code against a value set, and at what precision. A read of an element whole needs
every path the model has under it, other than `id` and extensions.

## Read a refusal

A run checks the measure before it binds anything (`BIND-VIEWDEF-CHECK`). No setting skips the check. A refused
run raises `ViewDefinitionRefused`, and each line names the path and its loss, the defines that read it and how,
and the fix:

```text
The tables made by these ViewDefinitions can't answer this measure as its FHIR would.
AdultFluImmunization: refused
  - Immunization.vaccineCode.coding keeps only the first element of the list. "Denominator Exceptions" and "Numerator" read the whole list. Keep Immunization.vaccineCode.coding as a forEach with its values, or declare that it holds one element (fact single-element on Immunization.vaccineCode.coding)
```

Every fix is one of two kinds. Change the ViewDefinition so the path keeps what the measure reads, or declare what
you know about your data. A type with no ViewDefinition is refused with `Add a ViewDefinition over <Type>`.

The check is conservative. It decides from the labels and the measure's reads, never from the data, so it refuses
some measures whose answer would not change. A true fact declared for the path unblocks them.

## Write a declaration

Declarations sit in a file beside the ViewDefinitions, one per path, each naming the measures it covers
(`BIND-VIEWDEF-DECLARE`). There is no declaration for every measure or every path.

```json
{"declarations": [
  {"kind": "fact", "fact": "single-element", "path": "Immunization.vaccineCode.coding",
   "measures": ["AdultFluImmunization"]},
  {"kind": "approximation", "accepts": "truncated", "path": "Encounter.period.start",
   "measures": ["AnnualWellness"], "why": "visits are recorded by day"},
  {"kind": "assertion", "view": "condition_flat", "column": "onset", "equals": "Condition.onsetDateTime",
   "measures": ["DiabetesScreening"]}
]}
```

| Kind | Says | Checked |
|---|---|---|
| `fact` | The loss changes nothing on this data | Against FHIR for the same tables, when you give it |
| `approximation` | The loss is accepted. Name the label it `accepts`, its kind (`truncated`) or the whole label (`truncated(date)`), and say `why` | Never. The run lists it, and says results may differ |
| `assertion` | An opaque column, in `view`, `equals` a FHIR path | Against FHIR for the same tables, when you give it |

An approximation that accepts `absent` holds its path as null, so a measure that reads a path the tables can't keep
compiles. Say `why`.

A fact names what it rules out:

| Fact | Says | Covers |
|---|---|---|
| `single-element` | The list holds at most one element | `first-only`, `merged` |
| `all-match` | Every resource or element passes the ViewDefinition's filter | `subset(φ)` |
| `only-form` | The choice holds only the form the ViewDefinition keeps | The forms of an `arm-only(T)` choice it leaves out |
| `precision`, with a `value` such as `Day` | Every value is at least that precise, a time zone offset aside | `truncated(p)`, for a read at that precision or coarser, and never finer than `p` keeps |
| `same-answer`, with a `value` such as `2026-01-01/2026-12-31` and no path | The measures give the same answer over the tables as over their FHIR, for that period | Every loss, for those measures. It is always checked: each measure runs both ways, and every patient's answer in every population must be equal |

Read the file with `read_declarations(json.load(f))`, and pass it as `declarations=`. Pass `fhir=`, a table on the
data contract per type, and every fact and assertion is checked against it first. A false one refuses the binding,
naming how many resources break it. A run under declarations lists them in `rebuilt.last_report`, logs each as a
warning, and carries them in its resolver's identity, so a kept result is tied to them.

## Check many measures at once

`coverage` runs the check for each measure without running any (`BIND-VIEWDEF-COVERAGE`). Run it whenever the
ViewDefinitions or the declarations change:

```python
from cql_databricks.data_bindings import spark_runner
from cql_databricks.data_bindings.view_definitions import coverage
from cql_databricks.resolvers import EnvironmentResolver

environments = EnvironmentResolver(spark_runner(spark))
measures = {m: cql(library=m).with_measurement_period("2026-01-01", "2026-12-31")
            for m in ["AdultFluImmunization", "ColorectalScreening"]}
report = coverage(rebuilt, measures, terminology=environments.terminology(environments.default()),
                  run=spark_runner(spark))
print(report.summary)  # how many run, run under declarations, and are refused
report.rows()          # each measure's outcome and fixes
```

The check reads each value set's codes from `terminology` to decide a `subset(φ)`. Without it, a check that needs
the codes refuses.

## OMOP tables

OMOP CDM tables are one more place the same data can live. A ViewDefinition can't look up a concept or number a key,
so the step from its table to an OMOP table is a mapping you declare as data, `omop-mapping.json`
(`BIND-VIEWDEF-OMOP`). `load_omop` writes the OMOP tables from the ViewDefinitions' tables, and `read_back` gives the
ViewDefinitions' tables again from OMOP, so the rebuild runs over OMOP unchanged:

```python
from cql_databricks.data_bindings.view_definitions import (bind_view_definitions, load_omop, read_back,
                                                           read_omop_mapping, read_view_definitions)

views = read_view_definitions(["omop/view-definitions"])
mapping = read_omop_mapping("omop/omop-mapping.json")
load_omop(spark, "acme.omop", mapping=mapping, view_definitions=views, tables=tables)
rebuilt = bind_view_definitions(spark, view_definitions=views,
                                frames=read_back(spark, "acme.omop", mapping=mapping, view_definitions=views),
                                surrogate_keys=mapping.surrogate_keys(), declarations=declarations, fhir=fhir)
```

OMOP keeps less than FHIR. It keeps no status and no record that did not happen, one start time for a condition, one
time for a measurement, and its own number for each record in place of the FHIR id. So each ViewDefinition's `where`
keeps the records that happened, and a `same-answer` fact, checked against the FHIR the tables came from, shows a
measure gives the same answer over OMOP. Notebook [10_omop_from_sql_on_fhir](../../../examples/10_omop_from_sql_on_fhir.ipynb)
shows it on the example patients.

## Limits

- The ViewDefinitions must describe the tables you bind. A table changed downstream of its ViewDefinition, by other
  SQL, is not what the ViewDefinition says, and the client can't tell.
- The binding reads a table's columns as the specification defines them. A runner that departs from the
  specification in what a column holds gives wrong answers the check can't see.
- `decimal` values are `DOUBLE` in the FHIR model, as for any data the client binds, so a decimal's exact digits and
  trailing zeros are not kept.
