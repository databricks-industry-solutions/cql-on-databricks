# From CQL to SQL: a guide to the relational lowering

This guide walks a new reader through how the compiler turns a CQL library into a Spark SQL script. It follows the
compile in order, on one worked example, and names each concept where it first appears. It describes the relational
lowering, the default (`EMIT-SQL-LOWERING-KEY`). The array lowering is still selectable with `lowering = arrays`
until it is removed. Section 20 says where it differs.

The guide explains. The reference docs define:

| Topic | Reference |
|---|---|
| The compiler's parts and passes | [engine-design.md](engine-design.md) |
| What each CQL construct means in the engine | [language-semantics.md](language-semantics.md) |
| How values and lists are held in SQL | [data-format.md](data-format.md) |
| How a script runs | [execution-model.md](execution-model.md) |
| The data a compile binds | [data-binding.md](data-binding.md), [data-model.md](data-model.md) |
| Tests and gates | [testing-and-conformance.md](testing-and-conformance.md) |
| Every requirement ID | [requirements.md](requirements.md) |

## 1. The worked example

The example is the conformance fixture `GuideWalkthrough`
(`compiler/conformance/src/test/resources/cql/fhir/GuideWalkthrough.cql`). The differential runs it against the HL7
reference engine on the shared synthetic FHIR deck (`data/fhir/`), so every answer below is checked.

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
define "Visit Count": Count("Visits In Period")
define "Visit Hours":
  "Visits In Period" E
    let Hours: hours between start of E.period and end of E.period
    return Hours
define "Longest Visit Hours": Max("Visit Hours")
define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id
define "First Visit Start": start of First("Visits In Period" E sort by start of period).period
define "High Result": [Observation] O where (O.value as Quantity) > 7 'mg'
define "In Population": "Has Diabetes" and "Visit Count" > 0
```

The SQL in this guide is the fixture's script as the conformance harness lowers it, with the schema prefix and the
runtime catalog removed so it reads more easily. Long statements are cut down, and each cut is marked `...`. In a
notebook, `cql(...).compile_pipeline()` returns any library's statements, one recipe per stored define
(`PIPE-SQL-DAG-REUSE`).

## 2. What the compiler does

CQL describes what is true of one patient. The compiler answers it for every patient at once. It writes one SQL
script. Each define becomes one relation with one row per subject (`ARCH-SET-EVAL`). A subject is a row of the
context resource: a patient here, under `context Patient`.

The script runs on Spark, on a cluster or a SQL warehouse. Spark plans and runs the SQL. The compiler never reads data
while it compiles, and it needs no Spark session to do so (`ARCH-NO-RUNTIME-SCHEMA`, `TYPE-OFFLINE-COMPILE`).

## 3. The stages

```
CQL --translate--> ELM --Load--> IR --Resolve, Normalize--> IR --Optimize--> IR
    --Plan--> logical plan --Emit--> SQL script
```

| Stage | Code | What it decides |
|---|---|---|
| Translate | `translate/CqlToElmCli.scala` (the HL7 translator) | Parses and types the CQL. ELM is its output, a typed tree in JSON. |
| Load | `load/ElmCodec.scala` | Lifts ELM into the IR, a sealed Scala tree (`ir/Ir.scala`). Keeps the translator's type on each node (`ARCH-TYPE-DIRECTED-LOWER`). |
| Resolve | `passes/Pipeline.scala` | Builds the define graph and refuses a reference cycle. |
| Normalize | `passes/` | Inlines functions and parameters, resolves codes and value sets, gives every query binder a unique name (`ARCH-RESOLVED-NAMES`). |
| Optimize | `passes/Optimize.scala` | Pushes value-set, date and Period filters down to the retrieves they narrow (`ARCH-PUSHDOWN`). |
| Plan | `plan/Planner.scala` | Turns each define into a plan of values and relations (`ARCH-PLAN-DAG`). Decides the logical form only. |
| Emit | `plan/PlanEmit.scala` | Writes SQL from the plan: statements, joins, columns, cuts. |

`plan/RelationalLowering.scala` runs Plan and Emit. Before planning, it checks every path the library reads against
the shape of the bound data (`DATA-PATH-IN-SCHEMA`).

Two properties hold at every stage:

- **One node, one plan.** A `let`, an inlined argument or a define read twice is one IR node at each use. Every stage
  handles a node once, however many paths reach it (`ARCH-IR`). So the compile is linear in the library, even when
  its tree is exponentially larger.
- **Refuse, never guess.** A construct the planner cannot plan fails the compile and names the define
  (`CORE-NO-SILENT-MISLOWER`). The compiler never emits SQL that may give a wrong answer.

## 4. Subjects and the base view

Every script starts with the base view of the subjects:

```sql
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT __subject_id, __resource AS Patient
FROM (SELECT CAST(resource.id AS STRING) AS __subject_id, resource AS __resource
      FROM global_temp.patient)
```

`__subject_id` is the subject key (`DATA-SUBJECT-KEY`). Every relation the script makes carries it. The base view
also holds the context resource, so a define can read `Patient.birthDate` as a column. Here the harness binds the
patients to `global_temp.patient`. In the product, the caller binds them (`BIND-CALL-SITE`).

A define that gives one value per subject starts from the base view and left-joins what it reads. So every subject
has a row, and a subject with no data gets the define's empty answer (section 7).

## 5. Values and relations

The plan has two kinds of node (`plan/Plan.scala`):

- A **scalar** (`Scalar`) is one value per subject: a Boolean, a number, a date, a tuple, a resource. In SQL it is a
  column. A define's scalar is published as `__val`.
- A **relation** (`Rel`) is a list a computation iterates. In SQL it is rows of `(__subject_id, __ordinal, __val)`
  (`DATA-LIST-ENCODING`). `__ordinal` orders the rows of one subject. It may have gaps, so a positional operator
  numbers the rows again first.

A list is a relation wherever the compiler computes over it. It is an array only where a value holds it whole: a
define's published list of values, a tuple's list field, or a list a reader passes on unchanged. `Unnest` turns an
array into rows (`posexplode`). The `Nest` reduction turns rows back into an array, in order
(`sort_array(collect_list(named_struct('o', __ordinal, 'v', __val))).v`).

A list of resources is published as its rows. `Diabetes Conditions` and `Visits In Period` are such defines. A list of
other values is published as one array per subject. `Visit Hours` is one: `p1` has `[100]`, and `p3` has `[]`.

## 6. Retrieves

`[Condition: "Diabetes"]` is a retrieve: the resources of one type for each subject, filtered by codes, a profile or
dates. The planner makes it a `Scan`.

**Call sites.** Each retrieve in a define is a call site. The caller binds each site to a relation of that type
(`BIND-CALL-SITE`, `BIND-RETRIEVE-REQUEST`). Here the harness binds each site to a view named `__site_retrieve_<hash>`.
A site names its define and carries the parameters the define reads, so two defines can bind one type differently.

**The scan.** The SQL keys each resource by its subject and orders it by its id:

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY CAST(__resource.id AS STRING) ASC) AS __ordinal,
       __resource AS __val
FROM (SELECT substring_index(resource.subject.reference, '/', -1) AS __subject_id, resource AS __resource
      FROM __site_retrieve_75d0615a4cbb) AS __m
```

**Value sets.** A code filter by value set reads the expansion from the terminology relations the run binds
(`valuesets`, then `valuesets__base`), as one array of `(system, code)` pairs. A resource passes when one of its
codings is in it:

```sql
... CROSS JOIN (SELECT ... collect_list(named_struct('system', system, 'code', code)) AS __codes ...) AS __vsc
WHERE arrays_overlap(arrays_zip(__resource.code.coding.system, __resource.code.coding.code), __vsc.__codes)
```

The expansion step fails the run with a message if the value set is in no bound relation, or holds several versions
and the library pins none (`LANG-VALUESET-VERSION`).

**The bound shape.** The caller sends the shape of each bound relation with the request (`DATA-MODEL-SUBSET`). The
compiler checks every path the library reads against it and refuses a path the data lacks, naming it. A choice slot
the shape leaves out holds no value, so the SQL never names it (`sema/ViewSlots.scala`).

## 7. Reductions

A reduction (`Scalar.Reduce`) turns a relation into one value per subject: `exists`, `Count`, `First`, `Last`, `Sum`,
`Max`, `in` and the rest (`Reduction` in `plan/Plan.scala`). Its SQL groups the relation's rows by subject and joins
the result back to the base view:

```sql
CREATE TABLE Has_Diabetes AS
SELECT __subject_id, coalesce(__r0, false) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT __subject_id, (count(__val) > 0) AS __r0
  FROM (SELECT __subject_id, __ordinal, __val FROM Diabetes_Conditions) AS __i
  GROUP BY __subject_id
) AS __rj0 USING (__subject_id)
```

A subject with no rows is not in the grouped side, so the left join gives it a null. The `coalesce` then gives the
reduction's answer over an empty list: `false` for `exists`, `0` for `Count`, `[]` for a list. `Max` over no rows is
null, as CQL says, so `Longest Visit Hours` has no `coalesce`.

`First` and `Last` pick by ordinal (`min_by(__val, __ordinal)`). A `sort by` first numbers the rows again in the sort
order, ties broken by the input order (`LANG-QUERY-SORT`):

```sql
SELECT __subject_id, min_by(__val, __ordinal) AS __r0
FROM (SELECT __subject_id,
             row_number() OVER (PARTITION BY __subject_id ORDER BY <start of period> ASC NULLS FIRST, __ordinal ASC)
               AS __ordinal,
             __val
      FROM ...) AS __i
GROUP BY __subject_id
```

## 8. Queries

A query binds an alias to each element of its source and computes over it. In the plan, its clauses are relation
nodes over the source: `Filter` for `where`, `Map` for `return`, `Sort`, `Distinct`, and `Product` for several sources.
The alias is the `Element` scalar, the row's `__val`.

**`where`.** A filter keeps the rows where its predicate is true. Null drops a row, as false does (`LANG-QUERY-WHERE`).
Every filter the relational lowering writes reads its predicate through a generator:

```sql
FROM (...) AS __l5 LATERAL VIEW explode(array(<predicate>)) __k AS __keep
WHERE __keep
```

Spark pushes a plain `WHERE` down through the projections below it. To do that it copies each column's expression into
the predicate, at every level. Over a deep chain of computed columns the predicate then grows past the time limit.
Spark does not push a filter on a generated column below its generator, so this form keeps the predicate the size it
is. This is the third part of the cut rule (`ARCH-STMT-CUT`), applied inside one statement.

**`let` and computed columns.** A value the statement computes is a column. Values that depend on each other stack in
levels: each `SELECT` binds every column of one dependency level at once, and a level reads only the levels below it.
`Visit Hours` parses the period's two bounds from text, builds the interval, then takes the hours between its start and
end, one level each:

```sql
SELECT ..., __c6.low AS __c7, __c6.high AS __c8 FROM (          -- level 3: the bounds
  SELECT ..., CASE WHEN __val.period IS NULL THEN NULL
              ELSE named_struct('low', ..., 'high', ...) END AS __c6 FROM (   -- level 2: the interval
    SELECT ..., try_cast(... AS TIMESTAMP_NTZ) AS __c2, ... FROM (            -- level 1: the parsed text
      ...
```

The columns are named `__c<n>`, and each level is aliased `__l<k>`. A value read twice is one column, written once
(`ARCH-PLAN-DAG`).

**`return`.** A `return` maps each row to a new value. CQL's `return` is distinct by default, so the relation keeps the
first row of each value (`GROUP BY __subject_id, __val` with `min(__ordinal)`). `return all` keeps every row.

**Several sources.** A query over two sources is an inner join of them on the subject, one tuple of the aliases per
row (`LANG-QUERY-MULTISOURCE`).

## 9. Correlation

`Visits With Observation` keeps each visit `E` that some Observation `O` points to. The `such that` condition reads
`E`, a row of the enclosing query. A relation that reads an enclosing row is correlated.

The relational lowering writes no correlated subquery. It decorrelates into joins (`EMIT-SQL-CORRELATED-JOIN`):

1. The enclosing rows are keyed: each carries its ordinal as `__k_E` and its value as `__v_E`.
2. The inner relation is joined to them on the subject, so each Observation row meets each visit of its patient.
3. The `such that` predicate filters those pairs.
4. The `exists` groups by the subject and `__k_E`, one answer per visit.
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
WHERE __keep   -- coalesce(__r0, false)
```

`with` is an `exists` per row and `without` a `not exists`. A correlated `First`, `Count` or aggregate takes the same
form with its own reduction.

The reduction keeps as keys only the enclosing rows it depends on. A row is a key when the reduction reads it. It is
a key too when it decides which value an ordinal of the input stands for, such as the row whose list an unnest reads. A row neither
reads is dropped, and the rows that then repeat are kept once. The optimization `ARCH-OPT-LIFT-READ-BINDERS` does this
dropping (section 16).

## 10. The shape of a statement

Each statement is built by one frame (`PlanEmit.Emitter.Frame`). A frame computes values over the rows of one input:
the base view, or a relation's rows. From the inside out a statement has:

1. **The input**, aliased `__b` for the base view or `__i` for a relation.
2. **The joins**, flat on the subject (and the enclosing keys): each define value it reads (`__j_<define>`, the value
   as `__d_<define>`) and each reduction (`__rj<n>`, the value as `__r<n>`).
3. **The levels** of computed columns, `__l1`, `__l2` and up.
4. **The output**: `__subject_id` and `__val`, with `__ordinal` for a relation.

`In Population` reads two defines, so it is two left joins and one expression:

```sql
CREATE TABLE In_Population AS
SELECT __subject_id, (__d_Has_Diabetes AND (__d_Visit_Count > 0)) AS __val
FROM __frame_base AS __b
  LEFT OUTER JOIN (SELECT __subject_id, __val AS __d_Has_Diabetes FROM Has_Diabetes) AS __j_Has_Diabetes
    USING (__subject_id)
  LEFT OUTER JOIN (SELECT __subject_id, __val AS __d_Visit_Count FROM Visit_Count) AS __j_Visit_Count
    USING (__subject_id)
```

**Common table expressions.** When a correlated reduction reads its frame's input, both read it through one common
table expression, `__q_<hash>`, so its SQL is written once. `__q_6dbdea2c` above is one. The hash is of its SQL, so
equal inputs have one name.

## 11. Cuts

Most of a define is one statement. A cut stores part of it as a statement of its own, which the rest reads by name
(`ARCH-STMT-CUT`). Each cut is a feasibility rule: it exists because a reproduction failed a hard limit without it
(section 16). A cut is named `<define>_<kind>_<hash>`, the hash of its SQL, so equal cuts have equal names.

| Kind | Where | Why |
|---|---|---|
| `_red_` | A correlated reduction inside a frame already keyed by an enclosing row: a second key change | Each nested reduction would re-read its enclosing input, and the statement's analyzer depth would grow with each level |
| `_in_` | The frame input a cut reads as a common table expression | The input would be written in two statements and computed twice |
| `_let_` | Two or more levels in a row that each read a column below more than once, under a `GROUP BY`, a `DISTINCT` or a per-subject collect | A SQL warehouse that plans the aggregate over the inlined chain copies each level once per read, and its planning time grows with the depth (`CONF-GATE-WAREHOUSE-PLAN`) |
| `_deep_` | A level that would take its frame past 16 analyzer iterations | Spark's analyzer stops at its iteration bound. The compiler's gate sets that bound to 25 |

`Visit Hours` has a let-chain cut. Its levels read the bounds more than once, and its `return` deduplicates, which is
an aggregate. So the levels are stored first as `Visit_Hours_let_8d83a328`, and `Visit_Hours` groups the stored rows.
`First Visit Start` has one too, under its `First`.

The depth estimate weighs 1 per nested `SELECT`, 2 per `explode` or `posexplode` and 3 per other generator, as
measured on Spark. A frame input a deep cut reads is stored as an `_in_` cut, so the levels above read it
stored and do not compute it again.

## 12. Defines

**View or table.** Each define is a temporary view or a stored relation. The materialize policy decides, the same for
both lowerings (`DATA-MATERIALIZE-POLICY`, `SqlMaterialization.decide`). The default, `costly`, stores the populations
and the defines that filter. `all` stores every define, as the harness does here, so each statement above is a
`CREATE TABLE`. A stored define is a session temporary table by default (`DATA-MATERIALIZE-STORAGE`). The result reports
where each one is (`storedObjects`), and every reader reads it there.

**Reading another define.** A define that reads another joins to its relation on the subject (section 10). A list
define of resources is read as its rows (`Rel.Rows`). A list of values is its array, unnested where it is iterated.
`Longest Visit Hours` unnests `Visit Hours` with `LATERAL VIEW posexplode(__d_Visit_Hours)`.

**The published value.** Each define's relation has the result encoding every reader expects (`EXEC-CANON-TYPE`). A
Date or DateTime is published as CQL text, so `First Visit Start` gives `2023-03-01T08:00:00` for `p1`. A reader of it
types the text again.

**Names.** A run's objects carry a prefix of their own (`cql_<run>__<define>`, `EMIT-SQL-OBJECT-PREFIX`). Two runs in
one session do not overwrite each other.

## 13. Types

The planner takes each node's type from the translator (`ARCH-TYPE-DIRECTED-LOWER`). Each operator takes its SQL form
from its operands' types. Both lowerings share the forms of scalar operators (`transpiler/lower/SqlScalarForms.scala`).

| CQL | SQL |
|---|---|
| Boolean | `BOOLEAN`. `and`, `or` and `not` are SQL's, which are three-valued as CQL's are (`EVAL-3VL-VIA-SQL`) |
| Integer, Long | `INT`, `BIGINT` |
| Decimal | `DECIMAL(28,8)`. Division is `try_divide`, null on a zero divisor |
| String | `STRING` |
| Quantity | `STRUCT<value DECIMAL(28,8), unit STRING>` |
| Code | `STRUCT<system, version, code, display, userSelected>` |
| Concept | The CodeableConcept it came from, with its codings |
| Tuple | A struct of its elements |
| Interval | A struct of its two bounds as they count, `low` and `high`. A library that reads `low` or `high` holds `start` and `end` too |
| Date, DateTime | `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (section 14) |
| A FHIR resource | The resource struct, as the bound relation holds it |

**Quantities.** A comparison converts the two units to one by the UCUM table. A unit known only per row is a map
lookup. `High Result` compares a FHIR Quantity in `mg` with `7 'mg'`:

```sql
(__c2.value * try_element_at(map('g', 1, 'kg', 1000, 'mg', 0.001, ...), __c2.unit)) / 0.001
  > named_struct('value', 7.0, 'unit', 'mg').value
```

**Choices.** A FHIR choice element, `value[x]`, has no value of its own (`LANG-CHOICE-MODEL`). Each member type is a
slot of its own: `valueQuantity`, `valueString`. `is T` tests the slot that holds a `T`, and `as T` reads it. A type
with no slot is false or null. `O.value as Quantity` reads `valueQuantity`. o2 and o4 hold a string, so their
Quantity is null and the `where` drops them.

**A FHIR type read as its System type.** A FHIR Quantity is read as the System Quantity FHIRHelpers makes of it, and a
FHIR Coding as its System Code. The SQL above builds `named_struct('value', ..., 'unit', ...)` from `valueQuantity`. It
reads the unit from `code`, else `unit`, and maps a UCUM time unit to its CQL calendar unit. A value with a
comparator or another system is null. FHIRHelpers 4.0.1 `ToQuantity` does the same. A value the translator types as a FHIR
Quantity keeps the System type the plan reads (`language-semantics.md`).

## 14. Dates and times

A Date or DateTime is `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (`plan/TemporalForms.scala`, `EXEC-CANON-TYPE`):

- `ts` is the value's own wall-clock time, cut to its precision.
- `p` is its precision, from 0 (year) to 6 (millisecond).
- `off` is its offset in minutes, or null for the evaluation offset.

A FHIR `date` or `dateTime` is parsed from its text where it is read. The text gives the precision (its length) and
the offset (a `Z` or `+hh:mm` at its end). `Visit Hours`'s first levels do this parsing.

**The evaluation offset.** A value with no offset takes the run's evaluation offset, `evaluation.offset`, a literal in
minutes (`LANG-EVALUATION-OFFSET`). No form reads the session time zone or the clock, so a script gives the same
answer in any time zone.

**Comparison at a precision.** CQL compares two date-times precision by precision. When they are equal as far as the
less precise one goes, the answer is null. The SQL cuts both values to the coarser precision, compares the text, and
gives null for such a tie. Seconds and milliseconds count as one precision (HL7 CQL 1.5.3 Reference, Comparison
Operators). A named precision below hour (`same day as`) compares each value in its own offset. Every other comparison
moves a value of hour precision or finer to the evaluation offset first.

**Arithmetic.** A date plus a calendar quantity steps with `make_ym_interval` or `make_dt_interval`. A month step
clamps to the last day of the month. The result is cut back to the value's precision.

**Durations.** `hours between` counts whole hours with `timestampdiff`. When a value is coarser than the unit, the
answer is an uncertainty interval, and the plan keeps its low and high ends where a reader needs them
(`LANG-INTERVAL-UNCERTAINTY`). `Visit Hours` counts only when both bounds are at hour precision or finer, as
`CASE WHEN (least(__c7.p, __c8.p) >= 3)` shows.

**Intervals.** An interval holds its bounds as they count (`LANG-INTERVAL`). An open bound on a discrete type closes at
its successor or predecessor. A closed null bound is the point type's minimum or maximum. An open null bound is
unknown, and a comparison with it is null. FHIRHelpers `ToInterval` makes a Period with no end a closed null high, so
the SQL fills it with `9999-12-31T23:59:59.999`. `during`, `overlaps`, `starts` and the other timing relations are
comparisons of the bounds.

**`collapse`.** Merging intervals is gaps and islands (`EVAL-COLLAPSE-ISLANDS`). Over the intervals in order of their
starts, a running `max` keeps the latest end, and an interval that starts after its successor begins a new island.

## 15. Conditionals, functions and libraries

**`if` and `case`.** Over values, a conditional is SQL's `CASE`, each branch converted to the expected type. Over
lists, each branch is a relation filtered by its condition, and the branches are a `UNION ALL` (`ARCH-COND-UNION`).
A choice a conditional builds answers `is` and `as` branch by branch.

**Functions.** Normalize inlines every function call (`FunctionInliner`). The planner never sees a call, only its body
with the arguments in place. A fluent function is the same. An argument read twice in the body is one node, so it is
one plan node and one column.

**Included libraries.** A measure's libraries are linked into one before Normalize (`LibraryLinker`,
`CONF-GATE-MEASURE`). FHIRHelpers is an included library. Its conversions inline like any other function, and the
planner reads the common ones directly from the FHIR value.

**Parameters.** A parameter is a literal in the SQL. `Measurement Period` above is two `TIMESTAMP_NTZ` literals. A
caller's value replaces the default in the compile request.

## 16. What the compiler refuses

The planner refuses a construct it does not plan and names it, through `refuse` (`CORE-NO-SILENT-MISLOWER`). It plans
every define, so one compile reports every refused define. A refusal is a compile error, never a run-time surprise.
The run path refuses too: the client refuses to run a script on a session without ANSI mode (`EMIT-SQL-ANSI-MODE`),
since the SQL forms rely on ANSI casts and errors.

A CQL run-time condition, such as `singleton from` over several elements, gives null (`LANG-RUNTIME-COND`). It does
not fail the run.

## 17. Correctness, feasibility and optimization

Every rule of the relational lowering is in one of three tiers (`ARCH-FEASIBILITY-REPRO`, `ARCH-OPTIMIZATION-OPTIONAL`):

| Tier | What it means | Example |
|---|---|---|
| Correctness | The answer matches the CQL Reference | the three-valued `where`, the uncertain duration |
| Feasibility | The plan stays inside a hard limit: the run time limit, the analyzer bound, a warehouse's statement size or planning time | the cuts of section 11, the filter form of section 8 |
| Optimization | The plan is only smaller or faster | the list below |

The base lowering writes each construct one plain way, as a person writes SQL. A feasibility rule enters only with a
reproduction that fails a hard limit without it. Each optimization is in `Config.optimizations`, and a run applies all
of them:

| ID | What it does |
|---|---|
| `ARCH-OPT-ARRAY-REDUCTION` | An `exists`, `Count` or `First` over an array the row holds reads the array, with no unnest |
| `ARCH-OPT-LIFT-READ-BINDERS` | A nested reduction keys only by the enclosing rows it reads |
| `ARCH-OPT-EQUAL-CUTS` | Two cuts with equal SQL are one statement |
| `ARCH-OPT-EQUAL-DEFINES` | A define or cut equal to an earlier stored relation reads it |
| `ARCH-OPT-SHARED-FIELD` | A field of a value two readers share is one column |

`NoOptimizationsDifferentialSpec` runs the whole differential with the list empty, so each one is shown to change no
answer (`CONF-GATE-NO-OPTIMIZATIONS`).

## 18. Running the script

The client runs the script on the caller's Spark session (`compiler/client`, [execution-model.md](execution-model.md)):

1. It checks that `spark.sql.ansi.enabled` is true (`EMIT-SQL-ANSI-MODE`).
2. It runs the statements in order. On a SQL warehouse it runs a stored statement once the statements it reads are
   done, several at a time (`RUN-CLIENT-PARALLEL-DEFINES`).
3. It reads each target define from its object.

A notebook's session library also lands each define it ran as a temporary view named after the define, so a `%sql`
cell reads `Answer` by name (`SVC-NOTEBOOK-SESSION-SCOPE`).

A pipeline compile cuts the script into recipes, one per stored define and one per cut (`PIPE-SQL-DAG-REUSE`,
`EMIT-SQL-CUT-RECIPE`). Each recipe is a dataset of a Spark Declarative Pipeline, and its readers read it by name.

## 19. How it is tested

| Check | What it shows | Where |
|---|---|---|
| The differential | Every define of every fixture and example measure gives the HL7 reference engine's answer for every subject, or a declared deviation the CQL Reference supports (`CONF-REF-DEVIATION`) | `SqlDifferentialSpec`, `Corpus.scala` |
| The ratchet | The gate cases that fail under relational. The list is empty | `relational-ratchet.txt`, `CONF-RELATIONAL-RATCHET` |
| The structure census | Statements, bytes, the largest statement, per fixture, for both lowerings, as a report | `StructureCensusSpec`, `build/structure-census.txt` |
| Growth | Generated families of size N reach N = 32 inside the analyzer bound and the time limit | `GrowthSpec`, `CONF-GATE-GROWTH` |
| No optimizations | The differential passes with no optimization | `NoOptimizationsDifferentialSpec` |
| The warehouse planner | A deep let chain plans in time on a SQL warehouse | `CONF-GATE-WAREHOUSE-PLAN` |
| Measure scores | The example measures' populations match | `MeasureScoreSpec` |

Every Spark call runs under a time limit (`CONF-RUN-TIME-LIMIT`). A limit hit fails the test.

## 20. Where the array lowering differs

The array lowering (`transpiler/lower/SqlFrameLowering.scala` and its neighbours) holds a list as an array column and
computes over it with higher-order functions and lambdas. Some operators call `cql_*` functions, which a deploy
registers (`SVC-RUNTIME-UDF-UC`). It shares the passes before Plan, the scalar forms and the materialize policy. It
gives different answers in a few declared cases, each listed in `language-semantics.md` with the Reference text that
supports the relational answer. It is selected with `lowering = arrays` until it is removed.

## 21. Names in the SQL

| Name | Meaning |
|---|---|
| `__frame_base` | The base view: one row per subject, with the context resource |
| `__subject_id` | The subject key |
| `__ordinal` | A row's position in its subject's list |
| `__val` | A define's value, or a relation row's element |
| `__site_retrieve_<hash>` | A retrieve's call site, as the harness binds it |
| `__c<n>` | A computed column |
| `__l<k>` | Level `k` of a statement's computed columns |
| `__i`, `__b`, `__m` | A frame's relation input, the base view, a scan's rows |
| `__j_<define>`, `__d_<define>` | The join to a define, and its value |
| `__rj<n>`, `__r<n>` | The join to a reduction, and its value |
| `__k_<binder>`, `__v_<binder>` | An enclosing row's ordinal and value, in a correlated relation |
| `__q_<hash>` | A frame input written as a common table expression |
| `__keep` | A filter's predicate, read through a generator |
| `__red` | A cut reduction's value |
| `<define>_<kind>_<hash>` | A cut: `_red_`, `_in_`, `_let_` or `_deep_` |
| `cql_<run>__<define>` | A run's object for a define |

## 22. Where the code is

| Part | File |
|---|---|
| Entry to the relational lowering | `compiler/core/src/main/scala/com/databricks/cql/plan/RelationalLowering.scala` |
| Plan nodes | `plan/Plan.scala` |
| The planner | `plan/Planner.scala` |
| The emitter, frames and cuts | `plan/PlanEmit.scala` |
| Binder columns named by content | `plan/BinderColumns.scala` |
| Date and time forms | `plan/TemporalForms.scala` |
| Quantity forms | `plan/QuantityForms.scala` |
| Scalar forms both lowerings share | `transpiler/lower/SqlScalarForms.scala` |
| Data and value-set sites | `transpiler/lower/SqlSites.scala` |
| The materialize policy | `transpiler/lower/SqlMaterialization.scala` |
| SQL rendering | `transpiler/emit/SqlRender.scala` |
