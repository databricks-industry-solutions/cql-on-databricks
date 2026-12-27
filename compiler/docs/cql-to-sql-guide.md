# From CQL to SQL: A Worked Example

This guide follows one CQL library through the relational lowering and shows the Spark SQL it produces. The example is the conformance fixture `GuideWalkthrough`, and the differential checks each define against the HL7 reference engine on the shared synthetic FHIR deck (`data/fhir/`). [compiler-internals.md](compiler-internals.md) describes the passes, and [language-semantics.md](language-semantics.md) describes what each construct means.

## The Example

The library defines five expressions over `Patient`.

```cql
library GuideWalkthrough version '1.0.0'
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Diabetes": 'http://example.org/vs/diabetes'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2023-01-01T00:00:00, @2024-01-01T00:00:00)

context Patient

define "Diabetes Conditions": [Condition: "Diabetes"]
define "Has Diabetes": exists "Diabetes Conditions"
define "Visits In Period": [Encounter] E where E.period during "Measurement Period"
define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id
define "Visit Count": Count("Visits In Period")
```

The fixture has more defines. The SQL below is the script for these five, as the conformance harness lowers it, with the schema prefix and runtime catalog removed. Long statements are cut down, and each cut is marked `...`.

## Subjects and the Base View

Every script starts with the base view, one row per subject. Here the subject is a patient. The inner select reads the bound relation's `resource` as `__resource`, and the base view exposes it as the column `Patient`, so a define can read `Patient.birthDate`.

```sql
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT __subject_id, __resource AS Patient
FROM (SELECT CAST(resource.id AS STRING) AS __subject_id, resource AS __resource
      FROM global_temp.patient)
```

`__subject_id` is the subject key, and every relation the script makes has it as a column. The bound relation returns only `resource` and the optional root columns, never a `__*` column (`DATA-SYSTEM-COLUMNS`), so the script computes `__subject_id` itself, here from `resource.id`. The harness binds the patients to `global_temp.patient`. In the product, the caller binds them (`BIND-CALL-SITE`).

A define that gives one value per subject starts from this view and left-joins what it reads. A subject with no data still has a row, and it gets the define's empty answer.

## Retrieves and Value Sets

`[Condition: "Diabetes"]` is a retrieve: the resources of one type for each subject, filtered by codes, a profile, or dates. The planner makes it a scan. Each retrieve in a define is a call site, and the caller binds each site to a relation of that type (`BIND-CALL-SITE`). The harness binds each site to a view named `__site_retrieve_<hash>`.

The scan keys each resource by its subject and numbers the resources of a subject by id:

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY CAST(__resource.id AS STRING) ASC) AS __ordinal,
       __resource AS __val
FROM (SELECT substring_index(resource.subject.reference, '/', -1) AS __subject_id, resource AS __resource
      FROM __site_retrieve_75d0615a4cbb) AS __m
```

A code filter by value set reads the expansion from the terminology relations that the run binds. A resource passes when one of its codings is in the expansion:

```sql
... CROSS JOIN (SELECT ... collect_list(named_struct('system', system, 'code', code)) AS __codes ...) AS __vsc
WHERE arrays_overlap(arrays_zip(__resource.code.coding.system, __resource.code.coding.code), __vsc.__codes)
```

The expansion step fails the run when the value set is in no bound relation, or when it holds several versions and the library pins none (`LANG-VALUESET-VERSION`).

The caller sends the shape of each bound relation with the request (`DATA-MODEL-SUBSET`). The compiler checks every path the library reads against that shape, and it refuses a path the data lacks, naming the path.

## Reductions

A reduction turns a relation into one value per subject. `exists`, `Count`, `First`, `Last`, `Sum`, `Max`, and `in` are reductions. The SQL groups the relation's rows by subject and joins the result back to the base view:

```sql
SELECT __subject_id, coalesce(__r0, false) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT __subject_id, (count(__val) > 0) AS __r0
  FROM (SELECT __subject_id, __ordinal, __val FROM Diabetes_Conditions) AS __i
  GROUP BY __subject_id
) AS __rj0 USING (__subject_id)
```

A subject with no rows is missing from the grouped side, so the left join gives it a null. The `coalesce` then supplies the answer for an empty list: `false` for `exists` and `0` for `Count`. `Max` over no rows is null, as CQL specifies, so a `Max` has no `coalesce`.

`First` and `Last` pick by ordinal. A `sort by` numbers the rows again in the sort order, with ties broken by input order (`LANG-QUERY-SORT`).

## Queries and Where

A query binds an alias to each element of its source. In the plan, `where` becomes a filter, `return` becomes a map, and several sources become a product. `Visits In Period` keeps the encounters whose period falls in the measurement period.

Every filter the relational lowering writes reads its predicate through a generator:

```sql
FROM (...) AS __l5 LATERAL VIEW explode(array(<predicate>)) __k AS __keep
WHERE __keep
```

Spark pushes a plain `WHERE` down through the projections beneath it by copying each column's expression into the predicate. Over a deep chain of computed columns, the predicate grows past the time limit. Spark does not push a filter on a generated column below its generator, so this form keeps the predicate at its own size. A null predicate drops the row, as false does (`LANG-QUERY-WHERE`).

A `return` maps each row to a new value. CQL's `return` is distinct by default, so the relation keeps the first row of each value. `return all` keeps every row.

## Correlation

`Visits With Observation` keeps each visit `E` that some Observation `O` points to. The `such that` condition reads `E`, a row of the enclosing query, so the inner relation is correlated. The relational lowering writes no correlated subquery. It decorrelates the query into joins (`EMIT-SQL-CORRELATED-JOIN`):

1. Each enclosing visit is keyed by its ordinal (`__k_E`) and value (`__v_E`).
2. The Observation rows join to the visits on the subject, so each Observation meets each visit of its patient.
3. The `such that` predicate filters those pairs.
4. The `exists` groups by the subject and `__k_E`, which gives one answer per visit.
5. The answer joins back to the visits on the subject and the ordinal.

```sql
WITH __q_6dbdea2c AS (SELECT __subject_id, __ordinal, __val FROM Visits_In_Period)
SELECT * FROM __q_6dbdea2c AS __i LEFT OUTER JOIN (
  SELECT __subject_id, __k_E AS __ordinal, (count(__val) > 0) AS __r0
  FROM (
    SELECT ... FROM (SELECT __subject_id, __ordinal AS __k_E, __val AS __v_E FROM __q_6dbdea2c AS __o) AS __s
      JOIN (<the Observation scan>) AS __p USING (__subject_id)
  ) AS __i LATERAL VIEW explode(array((__val.encounter.reference = concat('Encounter/', __v_E.id)))) __k AS __keep
  WHERE __keep
  GROUP BY __subject_id, __k_E
) AS __rj0 USING (__subject_id, __ordinal)
...
```

`with` is an `exists` per row, and `without` is a `not exists`. The enclosing rows are keyed only by the rows the reduction reads. The common table expression `__q_6dbdea2c` holds the visit input, so both sides read it from one written statement.

## Defines as Views or Tables

Each define becomes a temporary view or a stored relation, and the materialize policy chooses between them (`DATA-MATERIALIZE-POLICY`). Under the default `costly`, the populations and the defines that prune rows are stored. Storage is a session temporary table by default (`DATA-MATERIALIZE-STORAGE`). A define that reads another joins to its relation on the subject. When a caller sets `emit.object_prefix`, each run's object names start with that prefix, so two libraries with a define of the same name do not overwrite each other in one session (`EMIT-SQL-OBJECT-PREFIX`). The compiler's default is no prefix.

`Visit Count` reads the visits and counts them per subject. The planner keeps the list of visits as rows and does not box it into an array. A list define of resources is published as its rows, and a Date or DateTime is published as CQL text, which a reader types again.

A statement sometimes becomes several statements. A cut stores part of a define so that the rest of it reads the stored rows. The cut kinds, and the reasons the planner makes them, are in [Cuts](compiler-internals.md#cuts).

## Types

The planner takes each node's type from the CQL translator, and each operator takes its SQL form from its operand types.

| CQL | SQL |
|---|---|
| Boolean | `BOOLEAN`. `and`, `or`, and `not` are three-valued, as in CQL. |
| Integer, Long | `INT`, `BIGINT` |
| Decimal | `DECIMAL(28,8)`. Division is `try_divide`, which returns null on a zero divisor. |
| String | `STRING` |
| Quantity | `STRUCT<value DECIMAL(28,8), unit STRING>` |
| Code | `STRUCT<system, version, code, display, userSelected>` |
| Interval | A struct of its `low` and `high` bounds |
| Date, DateTime | `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` |
| FHIR resource | The resource struct, as the bound relation holds it |

A FHIR choice element, such as `value[x]`, has one slot per member type. `is T` tests the slot that holds a `T`, and `as T` reads it. For example, `O.value as Quantity` reads `valueQuantity`, and an Observation with a string value gives null. The date and interval forms, and the rules for comparing them, are in [language-semantics.md](language-semantics.md).

## What the Compiler Refuses

The planner refuses a construct it does not plan, and it names the define and the construct (`CORE-NO-SILENT-MISLOWER`). It plans every define, so one compile reports every refused define.

The client refuses to run a script on a session where `spark.sql.ansi.enabled` is not `true` (`EMIT-SQL-ANSI-MODE`). The SQL forms rely on ANSI casts and errors, and without ANSI mode Spark returns a wrong value for an integer overflow or a failed cast.

A CQL run-time condition, such as `singleton from` over several elements, gives null (`LANG-RUNTIME-COND`). It does not fail the run.

## Checking Each Step

The verifiers (`CONF-VERIFIER`) turn each stage into a checked invariant, so a pass bug surfaces at the pass that caused it.

| After | Invariant | Check |
|---|---|---|
| Load | Every ELM node is lifted. An unmodeled node becomes an explicit unknown and fails the compile before Normalize, in every build (`CORE-NO-SILENT-MISLOWER`). | `OnlyKernelNodes`, `WellFormedLibrary` |
| Resolve | No reference cycles | `DefineGraph.assertAcyclic` |
| Normalize | The kernel type-checks, and every binder name is unique within its define. | `WellTyped`, `ResolvedNames` |
| Lower | Every node emits SQL, or the compile fails with `UnsupportedNode`. | The lowering refuses what it does not plan. |

## Names in the SQL

| Name | Meaning |
|---|---|
| `__frame_base` | The base view: one row per subject, with the context resource |
| `__subject_id` | The subject key |
| `__ordinal` | A row's position in its subject's list |
| `__val` | A define's value, or the value of a relation row |
| `__resource` | A row's resource struct, the bound relation's `resource` renamed |
| `__site_retrieve_<hash>` | A retrieve's call site, as the harness binds it |
| `__c<n>` | A computed column |
| `__l<k>` | Level `k` of a statement's computed columns |
| `__i`, `__b`, `__m` | A frame's relation input, the base view, and a scan's rows |
| `__j_<define>`, `__d_<define>` | The join to a define, and its value |
| `__rj<n>`, `__r<n>` | The join to a reduction, and its value |
| `__k_<binder>`, `__v_<binder>` | An enclosing row's ordinal and value, in a correlated relation |
| `__q_<hash>` | A frame input written as a common table expression |
| `__keep` | A filter's predicate, read through a generator |
| `<define>_<kind>_<hash>` | A cut, where the kind is `_red_`, `_in_`, `_let_`, or `_deep_` |
| `cql_<run>__<define>` | A run's object for a define, when `emit.object_prefix` is set |

## Running the Script

The client runs the statements on the caller's Spark session, after it checks that ANSI mode is on. On a SQL warehouse, it runs each stored statement once the statements that it reads are done, and it runs several statements at a time (`RUN-CLIENT-PARALLEL-DEFINES`). It then reads each target define from its object. In a notebook, each define that runs also becomes a temporary view named after the define, so a `%sql` cell can read it by name (`SVC-NOTEBOOK-SESSION-SCOPE`).
