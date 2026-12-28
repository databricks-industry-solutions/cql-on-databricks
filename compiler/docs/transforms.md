# CQL to SQL Transforms

This page is the reference for each CQL construct the compiler handles: what the construct means, where the compiler's answer differs from the CQF reference engine, the Spark SQL it becomes, and why that SQL takes its form. [Compiler Design](design.md) explains the plan these forms come from and the ideas that run through all of them.

Mistakes with nulls, dates, and units give wrong rates without any error. The authority is the CQL Reference (the operator definitions), not the CQL Author's Guide. The compiler applies CQL semantics through its own lowering rules, never straight onto Spark operators, because Spark's defaults differ from CQL on nulls, dates, and units. [A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra) explains the algebra those rules are written in. Requirement IDs (`LANG-*`) sit beside the rules they name. The registry is [requirements.md](requirements.md). Where the compiler's answer differs from the reference, the difference is declared on its fixture with a reason (`CONF-REF-DEVIATION`).

Each entry starts with the rule. Then it gives the CQL, the plan node, the SQL, and why the SQL takes that form. An entry with no SQL of its own says so.

## Reading the SQL

Every snippet is the SQL that the conformance harness wrote for the fixture the entry names, cut down to the part that shows the transform. Each cut is marked `...`, and the harness's schema prefix is removed. The harness stores each define as a table, where the product's default is a temporary view or a temporary table ([Defines as Views or Tables](design.md#defines-as-views-or-tables)). A fixture of literals, such as `Conditionals`, has no context, so its base view has one row with the subject `'*'`.

To see a fixture's whole script, start a Spark Connect server ([conformance.md](conformance.md#spark-connect-server)) and run its differential with a dump folder. The script is then in `<dir>/<Fixture>/<Fixture>.sql`:

```bash
./gradlew -Dcqldatabricks.dumpDir=<dir> "-Dcqldatabricks.only=<Fixture>" :compiler:conformance:test --tests '*SqlDifferentialSpec*'
```

The names in the SQL follow one scheme:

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
| `__pred`, `__kp` | A filter's predicate as a column, and the relation that holds it |
| `__keep` | A filter's predicate, read through a generator |
| `<define>_<kind>_<hash>` | A cut, where the kind is `red`, `in`, `let`, `deep`, or `fold` |
| `cql_<run>__<define>` | A run's object for a define, when `emit.object_prefix` is set |

## Subjects and Failures

### Contexts

Defines evaluate in a context, and each context maps to a grouping key (`LANG-CONTEXT`). Only `Patient` groups by `__subject_id`, and `Population` and `Unfiltered` have no per-subject grouping. A `Practitioner` context compiles, but a Practitioner row has a null subject key, so the context doesn't group by practitioner. The CQL specification says, "When no context is specified, the default is Unfiltered." The precedence for a define's context is the caller's explicit context, then the library's declared context (`context Patient`), then Unfiltered (`LANG-CONTEXT-DEFAULT`). A context-free define, such as `define "One": 1 + 1`, compiles to a one-subject frame with no data. It never compiles to a `[Patient]` retrieve.

**CQL:** `context Patient` (fixture `FhirRetrieve`), and a library with no context (fixture `AggregateFold`). **Plan:** The base view.

```sql
-- Patient: one row per patient
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT __subject_id, __resource AS Patient
FROM (SELECT CAST(resource.id AS STRING) AS __subject_id, resource AS __resource FROM global_temp.patient);

-- no context: one row, one subject
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT '*' AS __subject_id FROM (SELECT 1) AS __one;
```

**Why:** Every statement starts from the base view and joins on `__subject_id`, so the context only decides what the base view's rows are. A `Patient` context reads one row per patient from the bound Patient relation and exposes the resource as the column `Patient`, so a define can read `Patient.birthDate`. A context with no per-subject grouping is one row with the subject `'*'`, so the same statements compute one answer for the whole population. A define that gives one value per subject left-joins what it reads to the base view, so a subject with no data still has a row and gets the define's empty answer.

The bound relation returns only `resource` and the optional root columns, never a `__*` column (`DATA-SYSTEM-COLUMNS`), so the script computes `__subject_id` itself ([The Subject Key](../../docs/data-contract.md#the-subject-key)). Here it comes from `resource.id`, because the Patient relation has no `patient_id` column.

### Runtime Conditions

CQL defines runtime results for conditions such as a `singleton from` over many elements, an invalid unit conversion, or a division by zero (`LANG-RUNTIME-COND`). These depend on the row, and the result is the one the specification defines, often null. They become per-row results and never a job failure, so one patient's data can't fail a population run. A compile-time failure, by contrast, fails the whole measure ([Stages](design.md#stages)).

**CQL:** `2.0 / 3.0` (fixture `DecimalDivision`), and `({ 1, 2, 3 })[5]` (fixture `ListReductionsOverArrays`). **Plan:** A scalar expression.

```sql
CASE WHEN (CAST(3.0 AS DECIMAL(38,8)) = 0) THEN NULL
     ELSE round((CAST(CAST(2.0 AS DECIMAL(38,8)) AS DECIMAL(28,8)) / CAST(CAST(3.0 AS DECIMAL(38,8)) AS DECIMAL(28,8))), 8) END

get(array(1, 2, 3), 5)
```

**Why:** Spark runs under ANSI mode, so an overflow or a failed cast raises an error instead of returning a wrong value (`EMIT-SQL-ANSI-MODE`). Where CQL defines a null instead, the lowering writes it: a zero divisor gives null, and an index past the end reads with `get`, which is null there. `try_cast` and `try_element_at` do the same for casts and map lookups. A Decimal is `DECIMAL(28,8)`, and division rounds to 8 places.

## Data Access

### Retrieve

A retrieve returns the resources of one type for each subject, filtered by codes, a profile, or dates. A retrieve never yields a null list, only an empty one (`LANG-LIST-NULL`).

**CQL:** `exists [Condition]` (fixture `FhirRetrieve`). **Plan:** `Scan`.

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY CAST(__resource.id AS STRING) ASC) AS __ordinal,
       __resource AS __val
FROM (SELECT substring_index(resource.subject.reference, '/', -1) AS __subject_id, resource AS __resource
      FROM __site_retrieve_e6495a4cea98) AS __m
```

**Why:** The planner makes each retrieve a scan. Each retrieve in a define is a call site, and the caller binds each site to a relation of that type (`BIND-CALL-SITE`). The scan keys each resource by its subject and numbers the resources of a subject by id, so each list has an order that the data decides, since Spark keeps no row order across a shuffle (`DATA-LIST-ENCODING`, `CORE-DETERMINISM`). The subject key comes from the relation's `patient_id` when it returns one, and otherwise from the resource's own reference ([The Subject Key](../../docs/data-contract.md#the-subject-key)).

### Value-Set Filter

Value sets are expanded outside the compiler. The compiler reads them as semi-joins against the value-set table, never as per-row service calls (`LANG-TERMINOLOGY`, `DATA-TERMINOLOGY-ADAPTER`). A value set can be passed as a function argument, and its binding survives inlining (`LANG-FUNCTION-TERMINOLOGY`).

A Concept is held as the CodeableConcept struct that FHIRHelpers' `ToConcept` keeps, with its codings and its text. A conditional that gives a Concept, such as `if M.medication is Concept then M.medication as Concept else null`, is a `CASE` over that struct. A null Concept has the same layout.

A membership test reads one expansion of its value set, from the first relation in the terminology precedence that holds it (`LANG-VALUESET-VERSION`). The version decides which rows it reads:

- **Pinned:** The CQL Author's Guide (Valuesets) says that "if the binding specifies a valueset version, then the expansion set must be derived from that specific version." So a declaration with `version '<v>'` reads only the rows whose `version` is `<v>`.
- **Unpinned:** With no version, the guide says to use "the most current published version." A version is free text with no order in the compiler, so the compiler can't tell which version is most current. An unpinned value set must therefore hold one version, and several versions fail the run rather than merge their codes or guess.
- **Missing:** A value set that no relation holds fails the run, because it would otherwise match no code and under-count every population that retrieves through it.

The check is in the emitted SQL. One aggregate reads the rows, checks them, and collects the codes, so the check holds on every compute and for every relation, with no extra statement. It fires whenever the membership is evaluated over data rows, and with no data rows the value set can't change an answer. A library that declares one value set with different versions fails the compile when a membership test reads that value set.

**CQL:** `exists ([Condition: "Diabetes"])` (fixture `FhirValueSet`). **Plan:** `Scan` with a code filter.

```sql
FROM (SELECT substring_index(resource.subject.reference, '/', -1) AS __subject_id, resource AS __resource
      FROM __site_retrieve_e1b990e7c1bd) AS __m
CROSS JOIN (
  SELECT CASE WHEN (count(*) = 0) THEN raise_error('value set ... is in no terminology relation the run binds ...')
              WHEN (size(collect_set(coalesce(version, ''))) > 1) THEN raise_error(concat('value set ... holds several versions, ...'))
              ELSE collect_list(named_struct('system', system, 'code', code)) END AS __codes
  FROM (SELECT system, code, version
        FROM (SELECT ..., __layer, min(__layer) OVER () AS __first
              FROM (SELECT system, code, version, 0 AS __layer FROM valuesets
                    WHERE (valueset_id = 'http://example.org/vs/diabetes')
                    UNION ALL
                    SELECT system, code, version, 1 AS __layer FROM valuesets__base
                    WHERE (valueset_id = 'http://example.org/vs/diabetes')) AS __layers) AS __ranked
        WHERE (__layer = __first)) AS __vs_rows
) AS __vsc
WHERE arrays_overlap(arrays_zip(__resource.code.coding.system, __resource.code.coding.code), __vsc.__codes)
```

**Why:** A FHIR Condition holds its codes as `code.coding`, an array of structs inside the resource. Flattening it would make one row per coding and a join for every path a measure reads, so the test reads the codings in place: `arrays_zip` pairs each coding's system and code, and `arrays_overlap` keeps the resource when any pair is in the expansion. That works like a semi-join against the expansion, without a row per coding ([A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra)). The expansion is collected once per statement. The layers are the terminology relations in precedence order, and the first layer that holds the value set wins, so an overlay replaces a value set rather than merging it (`CLIENT-RESOLVER-OVERLAY`). The same aggregate checks the rows, so the version rules hold on every compute and for every relation, with no extra statement.

### Date Filter

A retrieve's date filter keeps the resources whose date falls in a window. The compiler may read more rows than the window admits, but never fewer.

**CQL:** `[Patient] P where P.birthDate in Interval[@1980-05-01, @1985-07-07]` (fixture `FhirCoarseDateFilter`). **Plan:** `Scan` with a date window, then `Filter`.

```sql
FROM (SELECT CAST(patient_id AS STRING) AS __subject_id, resource AS __resource
      FROM global_temp.patient
      WHERE ((max_date >= DATE'1980-04-30') AND (min_date <= DATE'1985-07-08'))) AS __m
...
) AS __kp LATERAL VIEW explode(array(__pred)) __k AS __keep
WHERE __keep
```

**Why:** Optimize moves a literal date window onto the retrieve it narrows (`ARCH-PUSHDOWN`). The retrieve request then holds the window (`date_property`, `date_low`, `date_high`), and when the bound relation returns `min_date` and `max_date`, the scan filters on them, with each bound widened by a day for time zones (`BIND-PREFILTER`). Those are plain date columns that the warehouse can skip files on. The coarse filter only has to keep a superset of the rows, because the exact precision-aware test still runs as the `__pred` filter above it ([Comparison at Mixed Precision](#comparison-at-mixed-precision)).

### Profile Filter

A retrieve can name a profile (`LANG-RETRIEVE-PROFILE`). The constraint is tested at the scan against `meta.profile`, and resources that claim no profile are kept.

**CQL:** A retrieve of a QI-Core profile, such as `[Encounter]` under `using QICore` (fixture `FhirFlattenLocations`). **Plan:** `Scan` with a profile filter.

```sql
FROM __site_retrieve_bec2228c3881
) AS __m
WHERE ((__resource.meta.profile IS NULL OR (size(__resource.meta.profile) < 1))
       OR array_contains(__resource.meta.profile, 'http://hl7.org/fhir/us/qicore/StructureDefinition/qicore-encounter'))
```

**Why:** Keeping the resources that claim no profile at all means data that never records profiles still counts.

### Reference Follow

Resources with no subject, such as `Medication`, join on reference equality in `such that`, not on `__subject_id` (`LANG-REFERENCE-FOLLOW`). `singleton from ([Encounter] E where E.id = <ref>)` lowers to a left outer join.

**CQL:** `[MedicationRequest] MR with [Medication] M such that M.id = Last(Split(MR.medication.reference.value, '/'))` (fixture `FhirReferenceFollow`). **Plan:** A stored `Scan` keyed by id, and a join on the reference.

```sql
CREATE TABLE MedRequestsWithFollowedMedication_let_cc64018c AS
SELECT CAST(__val.id AS STRING) AS __rid, __ordinal, __val
FROM (SELECT __subject_id, row_number() OVER (...) AS __ordinal, __resource AS __val
      FROM (SELECT CAST(NULL AS STRING) AS __subject_id, resource AS __resource
            FROM __site_retrieve_68ba30bdc58b) AS __m) AS __t;
...
  FROM (SELECT __subject_id, __k_MR, __v_MR,
               substring_index(__v_MR.medicationReference.reference, '/', -1) AS __ref
        FROM (SELECT __subject_id, __ordinal AS __k_MR, __val AS __v_MR FROM __q_6a88f0fd AS __o) AS __i
  ) AS __f JOIN MedRequestsWithFollowedMedication_let_cc64018c AS __t ON (__f.__ref = __t.__rid)
  GROUP BY __subject_id, __k_MR
```

**Why:** A Medication belongs to no one patient, so its subject key is null, and a join on `__subject_id` would find nothing. The lowering stores the Medications once, keyed by id, and joins each MedicationRequest's referenced id to that key. The `with` then becomes the per-row `exists` that [Correlation](#correlation) describes.

## Logic and Equality

### Three-Valued Logic

CQL booleans are `true`, `false`, or `null` (`LANG-3VL`). CQL's three-valued logic resembles SQL's but is not the same, so don't assume Spark's boolean semantics match. A conditional treats a null condition as not true and takes the `else` branch. The truth test is `cqlTrue(x)`, which is true only when `x` is exactly `true`. Its negation, `not cqlTrue(x)`, covers both `false` and `null`. Every boolean-producing CQL operator lowers through these rules (`sema/Bool3.scala`, and the lowering in `plan/PlanEmit.scala`).

`=` (equality) and `~` (equivalence) are different operators, especially around nulls and precision.

**CQL:** `true and null`, and `null implies true` (fixture `Logic3VL`). **Plan:** A scalar expression.

```sql
(true AND CAST(NULL AS BOOLEAN)) AS __val          -- null
(NOT CAST(NULL AS BOOLEAN) OR true) AS __val       -- true
```

**Why:** CQL's `and`, `or`, and `not` follow the same three-valued tables as SQL's, so they map directly, and `implies` is `not A or B`. Where CQL and SQL place the unknowns differently, the lowering writes the CQL rule itself: the truth test is `x <=> true` ([List-Valued If](#list-valued-if)), and membership treats a null as matching a null ([Membership](#membership)). [A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra) explains where the two languages differ.

### Equality and Equivalence

Equivalence (`~`) is total, so it never returns null (`LANG-EQUIV`). The per-type rules live in `SqlScalarForms.equivAt`:

- **String:** Lower-cased, with each `[ \t\r\n]` treated as a space. `'a\tb' ~ 'a b'` is true. `'a b' ~ 'a  b'` is false, because runs aren't collapsed and ends aren't trimmed.
- **Decimal:** Rounded to 2 places.
- **Other Types:** Null-safe equality on the canonical encoding. Dates and times, quantities with units, and codes and concepts have forms of their own, because their equivalence depends on precision, units, or code fields.

`distinct` and `in` use equality, not equivalence (CQL Reference). So `'diabetes' in { 'Diabetes' }` is false.

Two FHIR resources of one type are compared by id (`LANG-EQUIV-RESOURCE`). CQL compares a structured value element by element (Comparison Operators, Equal and Equivalent). The data holds one resource of a type per id. Two resources with one id are therefore one resource, and resources with different ids differ. `E !~ F` over two retrieves of `Encounter` is true when they are different encounters. Ids are compared as written, so `~` doesn't fold their case.

The CQF reference (4.8.0) does no whitespace normalization in string equivalence. The compiler follows the specification and declares the difference on the fixture (`CONF-REF-DEVIATION`).

**CQL:** `1 = null`, `1 ~ null`, and `'Diabetes\tmellitus' ~ 'Diabetes mellitus'` (fixture `Comparison`), and `E !~ F` over Encounters (fixture `FhirEncounterNotEquivalent`). **Plan:** A scalar comparison.

```sql
(1 = CAST(NULL AS INT)) AS __val                       -- null
(1 <=> CAST(NULL AS INT)) AS __val                     -- false
(translate(lower('Diabetes	mellitus'), '\u0009\u000d\u000a', '   ')
 <=> translate(lower('Diabetes mellitus'), '\u0009\u000d\u000a', '   ')) AS __val   -- true

NOT CASE WHEN __v0 IS NULL THEN __c0 WHEN __c0 THEN false ELSE (__v0.id = __val.id) END   -- E !~ F
```

**Why:** SQL's `=` already has CQL equality's null rule, so equality maps directly. Equivalence uses null-safe equality (`<=>`), which is never null, over each type's canonical form: a string lower-cased with its tabs and line breaks turned into spaces. Resources compare by `id` alone rather than field by field, which is both what the data's one-resource-per-id rule makes true and far cheaper than comparing two wide structs.

### Membership

`in` and `contains` test membership with equality, except that a null matches a null, so a null element is in a list that holds a null. A null list holds nothing, so the answer is false. An element whose equality with the given one is null is not a match (CQL Reference, List Operators, In).

**CQL:** `(null as Integer) in { 1, null }`, and `except` (fixtures `ListReductionsOverArrays` and `QueryClauses`). **Plan:** Null-safe equality.

```sql
CASE WHEN __c0 IS NULL THEN false                                          -- a null list
     WHEN __c1 IS NULL THEN (size(__c0) <> size(array_compact(__c0)))      -- a null element
     ELSE coalesce(array_contains(__c0, __c1), false) END

ON ((__l.__subject_id = __r.__subject_id) AND (__l.__val <=> __r.__val))   -- except
```

**Why:** In CQL, `null in { null }` is true. In SQL, `NULL IN (NULL)` is null ([A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra)). The lowering writes membership, `distinct`, `except`, and `intersect` with null-safe equality (`<=>`), and `in` over an array checks for a null element directly by comparing the list's size with and without its nulls.

## Queries

A query has a primary source, optional relationship clauses, a filter, a shaping clause, and ordering or aggregation. Every clause lowers to set-at-a-time operations that keep `__ordinal` (`LANG-QUERY`).

### Where

`where` is a filter through 3VL, so null excludes the row (`LANG-QUERY-WHERE`).

**CQL:** `exists ([Encounter] E where E.status = 'finished')` (fixture `FhirWhere`). **Plan:** `Filter`.

```sql
SELECT __subject_id, __ordinal, __val
FROM (SELECT __subject_id, __ordinal, __val, (__val.status = 'finished') AS __pred
      FROM (<the Encounter scan>) AS __i
) AS __kp LATERAL VIEW explode(array(__pred)) __k AS __keep
WHERE __keep
```

**Why:** Every filter the relational lowering writes projects its predicate as a column, `__pred`, and reads it through a generator. Spark pushes a plain `WHERE` down through the projections beneath it by copying each column's expression into the predicate. Over a deep chain of computed columns, the predicate grows with the statement. Spark does not push a filter on a generated column below its generator, so this form keeps the predicate at its own size. A null predicate drops the row, as false does (`LANG-QUERY-WHERE`).

### Define References

A clause can read another define (`LANG-QUERY-DEFREF`). A per-subject scalar define joins onto the query's frame by `__subject_id`.

**CQL:** `[Observation] O where "ObsCount" >= 2 return O.status` (fixture `FhirScalarDefInWhere`). **Plan:** A join to the define's value.

```sql
SELECT ..., __d_ObsCount, (__d_ObsCount >= 2) AS __pred
FROM (...) AS __i LEFT OUTER JOIN (
  SELECT __subject_id, __val AS __d_ObsCount FROM ObsCount
) AS __j_ObsCount USING (__subject_id)
```

**Why:** A scalar define is one value per subject, stored once, so each row of the query reads it by joining on its subject. The join is a left outer join, so a subject with no value for the define still keeps its rows, and the predicate then sees a null.

### Return and Return Distinct

`return` is a projection (`LANG-QUERY-RETURN`). `return distinct` deduplicates by equality.

**CQL:** `({ 1, 2, 2, 3, 3, 3 }) N return distinct N` (fixture `QueryClauses`). **Plan:** `Map`, then `Distinct`.

```sql
SELECT __subject_id, min(__ordinal) AS __ordinal, __val
FROM (SELECT __subject_id, __ordinal, __val AS __val
      FROM (SELECT __subject_id, __o AS __ordinal, __v AS __val
            FROM __frame_base AS __b LATERAL VIEW posexplode(array(1, 2, 2, 3, 3, 3)) __u AS __o, __v) AS __i) AS __i
GROUP BY __subject_id, __val
```

**Why:** A `return` maps each row to a new value. CQL's `return` is distinct by default, so the relation keeps the first row of each value. `return all` keeps every row.

### Correlation

`with` and `without` are semi-joins and anti-joins with a 3VL `such that` (`LANG-QUERY-WITH`). A related source that is no relation, such as a define that holds one value or a list held in a row, is tested in the `where` as `exists (R where such that)`, or as `(R where such that) is not null` for one value. A related source that reads the enclosing alias in the `where` of its union arms is each arm's source, and that `where` joins to the `such that`. A define that holds one resource or one tuple, named as a related source, is the list of that one value (Type Operators, ToList). A null is an empty list.

**CQL:** `"Visits In Period" E with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id` (fixture `GuideWalkthrough`). **Plan:** `Filter` over a correlated `Reduce`.

```sql
WITH __q_4aa4e5a4 AS (SELECT __subject_id, __ordinal, __val FROM Visits_In_Period)
SELECT * FROM __q_4aa4e5a4 AS __i LEFT OUTER JOIN (
  SELECT __subject_id, __k_E AS __ordinal, (count(__val) > 0) AS __r0
  FROM (
    SELECT ... FROM (
      SELECT ..., (__val.encounter.reference = concat('Encounter/', __v_E.id)) AS __pred
      FROM (SELECT ... FROM (SELECT __subject_id, __ordinal AS __k_E, __val AS __v_E FROM __q_4aa4e5a4 AS __o) AS __s
              JOIN (<the Observation scan>) AS __p USING (__subject_id)) AS __i
    ) AS __kp LATERAL VIEW explode(array(__pred)) __k AS __keep
    WHERE __keep
  ) AS __i
  GROUP BY __subject_id, __k_E
) AS __rj0 USING (__subject_id, __ordinal)
...
```

**Why:** `Visits With Observation` keeps each visit `E` that some Observation `O` points to. The `such that` condition reads `E`, a row of the enclosing query, so the inner relation is correlated. The relational lowering writes no correlated subquery. Instead, it decorrelates the query into joins (`EMIT-SQL-CORRELATED-JOIN`):

1. Each enclosing visit is keyed by its ordinal (`__k_E`) and value (`__v_E`).
2. The Observation rows join to the visits on the subject, so each Observation meets each visit of its patient.
3. The `such that` predicate filters those pairs.
4. The `exists` groups by the subject and `__k_E`, which gives one answer per visit.
5. The answer joins back to the visits on the subject and the ordinal.

`with` is an `exists` per row, and `without` is a `not exists`. The correlated relation is keyed only by the enclosing rows it reads. The common table expression `__q_4aa4e5a4` holds the visit input, so both sides read it from one written statement. [Lifting a Per-Patient Program](design.md#lifting-a-per-patient-program) explains the technique.

### Multiple Sources

A query over several sources is a Cartesian combination keyed by `__subject_id` (`LANG-QUERY-MULTISOURCE`). A query whose sources are all single values is one value, null when any source is null. The CQL Developer's Guide (Non-Retrieve Queries) says a query is a list only when a source is, and null when all its sources are null. CQF 4.8.0 treats a null single source as an empty list, so one null source is enough. With no `return`, the value is the tuple of the query's aliases. The relational lowering refuses a query that has both a list source and a single-value source.

**CQL:** `from ({ 1, 2 }) X, ({ 10, 20 }) Y return all X + Y` (fixture `MultiSource`). **Plan:** `Product`, then `Map`.

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY __po0 ASC, __po1 ASC) AS __ordinal,
       named_struct('X', __pv0, 'Y', __pv1) AS __val
FROM (SELECT __subject_id, __ordinal AS __po0, __val AS __pv0 FROM (<X>) AS __i) AS __p0
JOIN (SELECT __subject_id, __ordinal AS __po1, __val AS __pv1 FROM (<Y>) AS __i) AS __p1 USING (__subject_id)
```

**Why:** The join is on `__subject_id` only, so each subject's sources combine with each other and never with another subject's. Each pair becomes a struct of the aliases, which the `return` reads as `__val.X + __val.Y`. The pairs are numbered by the first source's order, then the second's.

### Single-Value Sources

A query whose one source is a single value is null when that value is null, and its `where` and `return` are not evaluated. The CQL Developer's Guide says, "If all the sources of a query evaluate to null, the result is null." A query that inlines to its `return`, with the source substituted, reads `if S is null then null else ...`.

**CQL:** `N X let Low: X - 1 return Interval[Low, X + 1]`, a function body over one Integer (fixture `SingleValueQuery`). **Plan:** None of its own.

**Why:** A query over one value has no rows to filter or project, so Normalize inlines it to its `return`, with the source substituted, and that expression reads `if S is null then null else ...`. The SQL is the inlined expression inside whatever reads it, here the interval each list element maps to.

### Sort

`sort` reorders the list and rewrites `__ordinal`, with CQL ordering (`LANG-QUERY-SORT`). ELM writes the direction as the CQL spells it: `asc` or `ascending`, and `desc` or `descending`. Each pair is one direction. An ascending sort puts nulls first, and a descending sort puts them last (CQL Author's Guide, Queries, Sorting).

**CQL:** `({3, null, 1}) X sort ascending` (fixture `SortDirectionWords`). **Plan:** `Sort`.

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY __val ASC NULLS FIRST, __ordinal ASC) AS __ordinal,
       __val
FROM (...)
```

**Why:** A sort rewrites `__ordinal` rather than reordering rows, since the rows have no order of their own ([A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra)). The input ordinal breaks ties, so equal keys keep their input order and the same input gives the same numbering.

### Let, Functions, and Parameters

A `let` is a value scoped to one source row, inlined at each reference (`LANG-QUERY-LET`). A parameter takes the caller's override or its default (`LANG-PARAMETER`).

CQL doesn't allow recursive functions. Bounded recursion uses `aggregate` (CQL Developer's Guide, `LANG-FUNCTION`). The compiler inlines functions in Normalize (`FunctionInliner`). The ELM already resolves each `FunctionRef` to one `FunctionDef`, and the compiler inlines that target. The call graph is acyclic, so inlining ends. Each inlined body's query binders take names that the calling define does not use (`ARCH-RESOLVED-NAMES`), so a body that binds `E` and is called with the caller's `E` reads the caller's row, as CQL scoping requires. A circular reference is a compile error, found in Resolve.

**CQL:** A `let`, a function call, or a parameter reference. **Plan:** None of its own.

**Why:** Normalize inlines each of them before the planner runs, so the SQL shows only the inlined expression ([Normalize](design.md#normalize)). Each inlined body's binders take names that the calling define does not use, so a body that binds `E` and is called with the caller's `E` reads the caller's row, as CQL scoping requires ([Normalize](design.md#normalize)).

## Lists

### Null and Empty Lists

CQL lists are ordered and allow duplicates (`LANG-LIST`). The default encoding is a relation with one row per element. Spark has no row order across a shuffle, so every relation-encoded list has an `__ordinal` column, which every operator that makes or reads a list keeps. Some constructs force the array encoding. The encoding is tracked, and it is converted at boundaries with `explode` and `collect_list` ([How Values Are Held](design.md#how-values-are-held)).

A relation-encoded list shows two different CQL values the same way, with no rows for the subject. An empty list has the subject with no elements. A null list means the define is null for that subject. A retrieve never yields a null list, only an empty one (`LANG-LIST-NULL`). A list can still be null, for example from `if C then [Encounter] else null`, and a few operators care about the difference.

Three states can be recovered without collecting elements per subject. Empty or not comes from whether the subject has rows, which is what `exists` reads. Null or not comes from the define's condition, a per-subject boolean that never needs the rows:

| Subject State | Null | Rows | List Value |
|---|---|---|---|
| Condition false | `true` | None | Null |
| Condition true, no elements | `false` | None | Empty |
| Condition true, elements | `false` | One or more | Non-empty |

Only these consumers tell a null list from an empty one (`LANG-LIST-NULL-STATE`):

- **Null Tests:** `IsNull` and `IsNotNull` over a list, where `{} is null` is false.
- **List Equality:** List `=` and `~` against a null operand.
- **Coalesce:** `Coalesce(list, …)`, where a null list falls through to the next operand and `{}` does not.
- **Output:** The output boundary, which renders null or `[]`.

Every other list consumer treats null and empty the same. These include `exists`, `Count`, `First`, `Last`, `singleton from`, `in`, `Sum`, `Min`, `Max`, and `Avg`. `Count` is 0 for both.

Every `if C then [X]` with no `else` is nullable, because ELM fills in `else null`.

**CQL:** `if exists [Condition] then [Encounter] E return E.status else null`, read by `"MaybeStatuses" is null` (fixture `FhirNullableList`). **Plan:** The list's rows, and a per-subject condition beside them.

```sql
SELECT __subject_id,
       CASE WHEN CASE WHEN __c0 THEN CAST(array() AS ARRAY<STRING>) ELSE NULL END IS NULL THEN NULL
            ELSE coalesce(__r1, CAST(array() AS ARRAY<STRING>)) END AS __val
FROM (SELECT __subject_id, (coalesce(__r0, false) <=> true) AS __c0 ...)  -- the define's condition
...
SELECT __subject_id, __d_MaybeStatuses IS NULL AS __val FROM __frame_base AS __b LEFT OUTER JOIN (...)
```

**Why:** As rows, a null list and an empty list look the same, with no rows for the subject. The define's condition decides null for each subject without reading the rows: when the condition is false the value is null, and otherwise it is the rows, or an empty list when there are none.

### Set Operations

`union`, `intersect`, and `except` work on lists by equality, and `union` and `distinct` keep the first of equal values. Two intervals are equal when their starts and ends are equal (Comparison Operators, Equal), so these operators compare intervals of plain or temporal points that way. An interval with an unknown start or end equals no interval, because `Equal` of it is null, so each one is kept. `union` of two lists of different types is a choice list ([Choice Types](#choice-types)).

**CQL:** `{ 1, 2, 3, 4 } except { 2, 4 }` and `{ 1, 2, 3 } union { 3, 4, 5 }` (fixtures `QueryClauses` and `SetUnion`). **Plan:** `Except`, and `Concat` then `Distinct`.

```sql
-- except
FROM (<the left list>) AS __l LEFT ANTI JOIN (<the right list>) AS __r
  ON ((__l.__subject_id = __r.__subject_id) AND (__l.__val <=> __r.__val))

-- union
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY __branch ASC, __ordinal ASC) AS __ordinal, __val
FROM (SELECT __subject_id, 0 AS __branch, __ordinal, CAST(__val AS INT) AS __val FROM (<the left list>) AS __i
      UNION ALL
      SELECT __subject_id, 1 AS __branch, __ordinal, CAST(__val AS INT) AS __val FROM (<the right list>) AS __i) AS __c
```

**Why:** `except` and `intersect` compare values with null-safe equality, because a null matches a null in these operators ([Membership](#membership)). `union` puts the left rows first by numbering on the branch, then the input order, and then drops duplicates as `distinct` does.

## Conditionals

A conditional, `if C then A else B`, has a condition `C`, a `then` expression `A`, and an `else` expression `B`. It gives `A` when `C` is true and `B` otherwise (CQL Reference, Conditional Operators). A `case` makes the same choice over several conditions: it gives the `then` of the first `when` whose condition is true, and the `else` when none is.

The compiler lowers a conditional by giving each branch a test for when that branch is taken. In `if C then A else B`, the `then` branch is taken when `C` is true, and the `else` branch when `C` isn't true. In a `case`, a `when` is taken when its condition is true and no earlier condition is, and the `else` is taken when no condition is true.

The compiler doesn't evaluate a conditional one subject at a time. It writes the condition, the `then` expression, and the `else` expression as three SQL expressions, and each one computes its result for the whole population at once, grouped by the context's subject (`__subject_id`). Take `if "HasCondition" then [Encounter] E where E.status = 'finished' else [Encounter] E where E.status = 'planned'`:

- **Condition:** One row per subject, with the condition's value. Here it's the `HasCondition` define, a boolean for every patient.
- **Then:** The `then` expression's result for every subject, whatever that subject's condition is. Here it's every patient's finished encounters.
- **Else:** The `else` expression's result for every subject. Here it's every patient's planned encounters.

Each branch then joins to the condition on `__subject_id` and keeps its rows only for the subjects that take it: the `then` keeps a patient's finished encounters where `HasCondition` is true, and the `else` keeps a patient's planned encounters where it isn't. For any one patient, exactly one of those two tests holds, so the patient keeps one branch's rows and loses the other's. Appending what the two branches kept gives every patient the result of the branch they take, with no patient in both and none in neither. A `case` follows the same pattern, with a condition and a result for each `when`, plus the `else`, and each keeps its rows where its own test holds.

When each branch gives one value per subject, the three results are values in one row per subject, and a `CASE` picks among them ([Scalar If and Case](#scalar-if-and-case)). When a branch gives a list, its result is many rows per subject, and the conditional filters and appends the rows ([List-Valued If](#list-valued-if)).

**Note:** A branch is taken only when its condition is true, and a null condition isn't true, so a null condition takes the `else` branch, as false does (`LANG-3VL`). `if null then 1 else 2` is 2. The test the lowering writes for a condition `C` is `C <=> true`, CQL's truth test, which is false rather than null when `C` is null. A plain `WHERE C` would drop a subject whose `C` is null from the `then` branch, and `WHERE NOT C` would drop it from the `else` branch as well, so the subject would get neither. With `C <=> true`, a null condition makes the `else` test true, and the partition still holds.

### Scalar If and Case

A conditional whose branches are single values gives one value per subject.

**CQL:** `case when 1 = 2 then 'a' when 2 = 2 then 'b' else 'c' end`, and `if null then 1 else 2` (fixture `Conditionals`). **Plan:** A scalar `CASE`.

```sql
SELECT __subject_id, CASE WHEN (1 = 2) THEN 'a' WHEN (2 = 2) THEN 'b' ELSE 'c' END AS __val FROM __frame_base AS __b

SELECT __subject_id, CASE WHEN CAST(NULL AS BOOLEAN) THEN 1 ELSE 2 END AS __val FROM __frame_base AS __b
```

**Why:** SQL's `CASE WHEN` tests its conditions in order and takes the first one that is true, which is the branch test above. It also treats a null condition as not true, so a scalar conditional maps onto it directly, with no `<=> true` of its own. The second statement shows the null condition taking the `else`.

### List-Valued If

A conditional whose branches are lists gives each subject the list of the branch it takes.

**CQL:** `define "HasCondition": exists [Condition]`, and `if "HasCondition" then [Encounter] E where E.status = 'finished' else [Encounter] E where E.status = 'planned'` (fixture `FhirConditionalUnion`). **Plan:** `Concat` of two filtered branches.

```sql
-- the condition: one row per patient
CREATE TABLE HasCondition AS
SELECT __subject_id, coalesce(__r0, false) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT __subject_id, (count(__val) > 0) AS __r0 FROM (<the Condition scan>) AS __i GROUP BY __subject_id
) AS __rj0 USING (__subject_id);

-- the conditional: each branch joined to the condition, filtered by its test, and appended
CREATE TABLE EncountersByCondition AS
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY __branch ASC, __ordinal ASC) AS __ordinal, __val
FROM (
  SELECT __subject_id, 0 AS __branch, __ordinal, __val
  FROM (SELECT ..., __c0 AS __pred
        FROM (SELECT ..., (__d_HasCondition <=> true) AS __c0
              FROM (<every patient's finished encounters>) AS __i LEFT OUTER JOIN (
                SELECT __subject_id, __val AS __d_HasCondition FROM HasCondition
              ) AS __j_HasCondition USING (__subject_id)) AS __l1
       ) AS __kp LATERAL VIEW explode(array(__pred)) __k AS __keep WHERE __keep
  UNION ALL
  SELECT __subject_id, 1 AS __branch, __ordinal, __val
  FROM (SELECT ..., NOT __c0 AS __pred
        FROM (SELECT ..., (__d_HasCondition <=> true) AS __c0
              FROM (<every patient's planned encounters>) AS __i LEFT OUTER JOIN (
                SELECT __subject_id, __val AS __d_HasCondition FROM HasCondition
              ) AS __j_HasCondition USING (__subject_id)) AS __l1
       ) AS __kp LATERAL VIEW explode(array(__pred)) __k AS __keep WHERE __keep
) AS __c;
```

**Why:** A `CASE` picks one value per row, but here each branch is many rows. The three parts are separate relations over the whole population. `HasCondition` gives one boolean per patient, and each arm of the `UNION ALL` starts from every patient's encounters with the branch's status. Each arm left-joins the condition on `__subject_id`, computes the branch's test as `__c0`, and keeps a row through the same filter that a `where` uses ([Where](#where)): the `then` arm where `__c0` is true, and the `else` arm where `NOT __c0` is (`ARCH-COND-UNION`). A patient with a condition keeps only their finished encounters, and a patient without one keeps only their planned encounters, so the `UNION ALL` needs no deduplication. A patient whose branch has no rows gets an empty list.

The condition is its own statement here because `HasCondition` is a define, so both arms read the stored value. An inline condition, such as `exists [Observation]` in the same fixture, is written as a subquery in each arm. A `case` over lists has one arm for each `when` and one for the `else`, each with its own test. The rows are numbered by branch, then by input order, which for any one patient is the order of the branch they take.

### Choice Types

A `Choice<T1, T2, …>` holds a value of one of several known types. Choices come from conditionals with different branch types, from `union` of differently typed lists, and from FHIR `value[x]` (`LANG-CHOICE`). A choice is encoded as typed slots, one per type, with one populated per row. `as`, `is`, and implicit conversions read the slot for the target type and give null on a mismatch.

A FHIR choice element used whole, such as `Condition.onset` passed to a function whose parameter is a choice, is the choice of the members its `value[x]` slots hold. Each slot is converted to its System type, and the populated slot is the value.

- **Model Choices (`LANG-CHOICE-MODEL`):** `value[x]` slots are used only for an element that is a choice of its own type, as the model says. For example, `quantity` is a choice of ServiceRequest but a plain Quantity of MedicationDispense. A choice that a profile fixes to one primitive type, read for its `value` (`O.effective.value`), is the one of its primitive slots that is present. On a single-type element such as `Encounter.status`, `as` and `is` are ordinary navigation.
- **Quantities:** The compiler reads a FHIR Quantity as the System Quantity that FHIRHelpers makes of it. A value that the translator types as a FHIR Quantity, and that the plan already reads as a System Quantity, keeps the System type through a query's `return`, a `First`, and a define, and in the defines that read it. Range and Period keep the translator's type. So `C.value as Quantity` under the FHIR model, returned from a query over components and compared with `130 'mm[Hg]'`, is read once, as a System Quantity. `FhirComponentValueAsQuantity` pins it.
- **Other Members:** An `as` to another member of a choice is null (Type Operators, As). For example, `(E as AllergyIntolerance)`, where `E` is a `Choice<AllergyIntolerance, Condition>` that holds a Condition, is null. An element read off that null is a null of the element's type. So `(E as AllergyIntolerance).verificationStatus ~ c` is false, and `... is not null` is false.
- **Conditionals:** The `then` of a conditional whose condition is `x is T` reads `x` as `x as T`, where the translator types that `then` as an interval of a choice. For example, `Interval[C.onset.low, C.onset.high)` under `C.onset is Interval<DateTime>` is an `Interval<DateTime>`. The conditional takes the one type of its branches. Any other `then` is planned as written.
- **Unreachable Branches:** A branch is not planned when its condition is false for every value its operand can hold. A helper over `Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>`, called with a plain dateTime (`DeviceRequest.authoredOn`), tests `choice is Interval<Quantity>`. That test is false for any DateTime. CQL evaluates a branch's `then` only when its condition is true (Conditional Operators), so `choice.low` is never read. A condition that may hold for some value keeps its branch, so a refusal there still stops the compile. A conditional that the translator types as a choice, such as `if false then 1 else 'x'`, keeps every branch, because its branches are the choice's members.
- **Bounds:** `low` and `high` of a choice value are those of the interval member that it is (Interval Operators). These are a Range's quantities, or a Period's start or end. A member with no bounds, such as a Quantity or a DateTime, gives null. This holds for a FHIR choice element, for a FHIR choice read as a tagged value (`Timing.repeat.bounds[x]` passed to QICoreCommon's `toInterval`, whose `Interval<Quantity>` arm reads `choice.low as Quantity`), and for a choice that a conditional builds from a FHIR choice element branch.
- **System Values:** A value of a System type is of no FHIR type, so `is FHIR.Timing`, `is FHIR.Period`, or `is FHIR.Quantity` of it is false (Type Operators, Is). CQF tests the value's class, and a System DateTime is no FHIR Timing. The System type is the translator's (`{urn:hl7-org:elm-types:r1}DateTime`) or a FHIRHelpers conversion's (`ToDateTime(R.authoredOn)`), not the plan's reading of an element. `Patient.birthDate` is a FHIR date that the plan reads as a Date, so `Patient.birthDate is FHIR.Timing` is still refused.
- **Profile-Fixed Choices:** A profile that fixes a choice element to one type has the translator convert the element itself. US Core's body height `value`, a Quantity, becomes `FHIRHelpers.ToQuantity(H.value)`. The relational lowering reads that as the choice's member of the result type, as `as` does.
- **Same Type:** An `as` to the type the operand already has is the operand itself. A QI-Core profile reads as its FHIR resource type, so `(O as ObservationScreeningAssessment)` of an `ObservationScreeningAssessment` is `O`.
- **Resources (`LANG-CHOICE-RESOURCE`):** A choice member can be a whole resource. `[Encounter] union [Condition]` stays relation-encoded, with tagged rows.

**CQL:** `if true then 1 else 'x'` (fixture `ChoiceTypes`), and a `case` over `Condition.onset` that tests `choice is DateTime`, then `choice is Quantity` (fixture `FhirChoiceCaseDispatch`). **Plan:** A struct of typed slots, and a `CASE` over them.

```sql
-- a choice built by a conditional: a tag and one slot per member type
named_struct('__choice', __c0,
             'asInteger', CASE WHEN true THEN 1 ELSE NULL END,
             'asString', CASE WHEN true THEN NULL ELSE 'x' END)

-- a FHIR choice element: each `is T` tests the slot for T
CASE WHEN NOT __val.onsetDateTime IS NULL THEN ...
     WHEN NOT __val.onsetAge IS NULL THEN ...
     ...
```

**Why:** A FHIR choice element, such as `value[x]`, has one slot per member type. `is T` tests the slot that holds a `T`, and `as T` reads it. For example, `O.value as Quantity` reads `valueQuantity`, and an Observation with a string value gives null. A choice as typed slots is the same shape FHIR stores for `value[x]`, so a FHIR choice element needs no conversion, and `is T` costs one null check on the slot for `T` ([The Stock Shape](../../docs/data-contract.md#the-stock-shape)). Only the slots the bound relation returns are tested ([Data](design.md#data)). A choice the plan builds also has a `__choice` tag that records which member it holds.

## Aggregation

### Reductions

Whole-list operators are relational reductions, so they run at subject grain without boxing the list into an array (`ARCH-RELATION-REDUCE`). A box is still needed for a list inside a tuple, for a nested list, and for a positional `Indexer`. Over a relation, each reduction groups the subject's rows:


| Operator | At Relation Grain |
|---|---|
| `Count` | `count(__val)` per subject, over the distinct rows after `return distinct`, and 0 for a subject with no rows |
| `exists` | `count(__val) > 0` per subject |
| `First`, `Last` | Arg-min or arg-max by `__ordinal` per subject |
| `Sum`, `Min`, `Max`, `Avg` | `GROUP BY __subject_id` |
| `in` | `bool_or` of null-safe equality with `__val`, per subject |
| `union`, `intersect`, `except` | Relation set operations |

**CQL:** `exists "Diabetes Conditions"` and `Count("Visits In Period")` (fixture `GuideWalkthrough`). **Plan:** `Reduce`.

```sql
SELECT __subject_id, coalesce(__r0, false) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT __subject_id, (count(__val) > 0) AS __r0
  FROM (SELECT __subject_id, __ordinal, __val FROM Diabetes_Conditions) AS __i
  GROUP BY __subject_id
) AS __rj0 USING (__subject_id)

SELECT __subject_id, coalesce(__r0, 0) AS __val
FROM __frame_base AS __b LEFT OUTER JOIN (
  SELECT __subject_id, CAST(count(__val) AS INT) AS __r0
  FROM (SELECT __subject_id, __ordinal, __val FROM Visits_In_Period) AS __i
  GROUP BY __subject_id
) AS __rj0 USING (__subject_id)
```

**Why:** A reduction turns a relation into one value per subject. `exists`, `Count`, `First`, `Last`, `Sum`, `Max`, and `in` are reductions. The SQL groups the relation's rows by subject and joins the result back to the base view. A subject with no rows is missing from the grouped side, so the left join gives it a null. The `coalesce` then supplies the answer for an empty list: `false` for `exists` and `0` for `Count`. `Max` over no rows is null, as CQL specifies, so a `Max` has no `coalesce`. [A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra) explains why a plain grouping isn't enough.

### First and Last

`First` and `Last` give the first and last elements in list order, and null for an empty list.

**CQL:** `First("Visits In Period" E sort by start of period)` (fixture `GuideWalkthrough`). **Plan:** `Reduce` by ordinal.

```sql
SELECT __subject_id, min_by(__val, __ordinal) AS __r0
FROM (...)
GROUP BY __subject_id
```

**Why:** `First` and `Last` pick by ordinal. A `sort by` numbers the rows again in the sort order, with ties broken by input order (`LANG-QUERY-SORT`). `min_by(__val, __ordinal)` and `max_by(__val, __ordinal)` read each subject's rows once in one `GROUP BY`, where the algebra's own form is a self-join on `<`.

### Reductions over an Array in a Row

The rules are the same as for [Reductions](#reductions) and [Membership](#membership), applied to a list that is already an array in the row.

**CQL:** `"Rows" R return all exists R.l`, `Count({ null, 1, null, 2 })`, and `(null as Integer) in { 1, null }` (fixture `ListReductionsOverArrays`). **Plan:** An array function in a `Map`.

```sql
coalesce((size(array_compact(__val.l)) > 0), false) AS __val                -- exists R.l, per row

coalesce(CASE WHEN __c0 IS NULL THEN 0 ELSE size(array_compact(__c0)) END, 0) AS __val   -- Count

CASE WHEN __c0 IS NULL THEN false                                            -- in
     WHEN __c1 IS NULL THEN (size(__c0) <> size(array_compact(__c0)))
     ELSE coalesce(array_contains(__c0, __c1), false) END
```

**Why:** When a list is already an array in the row, such as a tuple's list field or a list literal, unnesting it into rows, grouping them, and joining back would cost three operators for one value. The lowering calls the array function instead (`ARCH-OPT-ARRAY-REDUCTION`). `array_compact` drops nulls, because `exists` and `Count` ignore null elements. `First`, `Last`, and an index read with `get`, which is null past the end, where CQL is null too.

### Aggregate Functions

The CQL aggregate functions reduce a list to one value: `Count`, `Sum`, `Min`, `Max`, `Avg`, `Median`, `Mode`, `Variance`, `StdDev`, `PopulationVariance`, `PopulationStdDev`, `Product`, `GeometricMean`, `AllTrue`, and `AnyTrue` (`LANG-AGGREGATE-FUNCTIONS`). They ignore null elements. All of them except `Count`, `AllTrue`, and `AnyTrue` return null for an empty list or for a list with only nulls (CQL Reference, Aggregate Functions). `Count` is then 0, `AllTrue` is true, and `AnyTrue` is false. `Min` and `Max` compare with CQL ordering, so they work on dates, times, and quantities, not only numbers. An uncertain comparison, such as `@2012` against `@2012-05-01`, keeps the running value, as the reference does.

A list of quantities in one unit keeps that unit. A list in mixed units goes to its coarsest unit through the UCUM table (`sema/Ucum.scala`). For example, `Sum({ 1 'g', 500 'mg' })` is `1.5 'g'`. A unit that the table doesn't list counts as a factor of 1, so equal such units aggregate as they are. `Product` and `GeometricMean` over quantities fail the compile (`UnsupportedNode`), because they need compound-unit algebra, which the compiler does not implement.

**CQL:** `Median({ 3.0, 1.0, 2.0 })` and `Sum({ 1 'g', 500 'mg' })` (fixture `AggregateFunctions`). **Plan:** `Reduce`.

```sql
CASE WHEN (size(array_sort(collect_list(CAST(__val AS DECIMAL(28,8))))) = 0) THEN NULL
     ELSE ((get(array_sort(collect_list(...)), ((size(...) - 1) div 2))
          + get(array_sort(collect_list(...)), (size(...) div 2))) / 2) END

named_struct('value', CAST((sum((__val.value * CASE WHEN __val.value IS NOT NULL THEN
               coalesce(try_element_at(map('%', 0.01, '1', 1, ..., 'g', 1, ..., 'kg', 1000, ...), __val.unit), ...) ...
```

**Why:** `Sum`, `Min`, `Max`, and `Avg` are Spark's own aggregates over the group, which skip nulls as CQL does. `Median` needs the sorted values, so it collects and sorts them and averages the middle one or two. A quantity sum scales each value by its unit's factor from the UCUM map before it adds them.

### Aggregate Clause

An `aggregate` clause is a fold over the ordered elements, with an accumulator (`LANG-QUERY-AGGREGATE`). It starts at the starting value, which is null when none is given, and an empty or null list gives that starting value. A running sum of numbers is the start plus a sum. Any other fold to one value is a recursive common table expression, with one step per row. So is `R union { e }` when `e` reads `R` only as `Last(R)`, as in a medication rollout (the fixture `AggregateRollout`). The union adds `e` only when no element of `R` equals it, so `Last(R)` is the last value added. In a step, `Min` and `Max` of a list literal are the reference's left fold over its elements. A fold fails to compile when it reads its list other than as `Last(R)`, when it has another list accumulator, when it needs a step deeper than one statement holds, or when it is an aggregate over several sources with a `return`, a `sort`, or `let`s.

**CQL:** `({ 1, 2, 3, 4 }) N aggregate R starting 0: R + N` (fixture `AggregateFold`), and a fold whose step is any other expression, such as `({ 1, 1, 2 }) X aggregate distinct R starting 0: R * 10 + X` (fixture `AggregateRollout`). **Plan:** `Reduce` for a running sum, and `Fold` otherwise.

```sql
-- a running sum: null when any element is null, else the start plus the sum
CASE WHEN coalesce(__r0, false) THEN NULL ELSE (0 + coalesce(__r1, 0)) END AS __val
...  (count(__val) > 0) AS __r0  -- over the elements that are null
...  CAST(sum(__val) AS INT) AS __r1

-- any other fold
WITH RECURSIVE
  __fin_d5ee10c2 AS (SELECT * FROM DistinctFold_fold_d5ee10c2),
  __fold_d5ee10c2(__subject_id, __n, __acc) MAX RECURSION LEVEL 2147483647 AS (
    SELECT __subject_id, 0 AS __n, CAST(0 AS INT) AS __acc FROM (SELECT __subject_id FROM __fin_d5ee10c2 WHERE (__n = 1)) AS __i
    UNION ALL
    SELECT __subject_id, __n, CAST(((__acc * 10) + __val) AS INT) AS __acc  -- the step
    FROM __fold_d5ee10c2 AS __f JOIN __fin_d5ee10c2 AS __i
      ON ((__f.__subject_id = __i.__subject_id) AND (__i.__n = (__f.__n + 1))))
SELECT __subject_id, __n AS __ordinal, named_struct('v', __acc) AS __val FROM __fold_d5ee10c2 WHERE (__n > 0) LIMIT ALL
```

**Why:** The aggregates that grouping offers give the same answer in any row order, which lets the engine split a group across workers. A CQL `aggregate` clause is a left fold instead: each step reads the running value and the next element, in order ([A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra)). A running sum of numbers is the exception, since addition gives the same total in any grouping, so it lowers as a `sum`, and it is null when an element is null, because `R + null` is null. Any other step can be any CQL expression, such as a medication rollout that moves each supply interval to start after the one before it ends. That needs iteration, which relational algebra lacks, so the fold is a recursive common table expression with one level per element. Its input is a fold cut that numbers each subject's elements from 1 (`DistinctFold_fold_d5ee10c2`, which also drops the duplicate `1` for `aggregate distinct`), so each step joins to element `__n + 1`. `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL` let the recursion run as many levels, and return as many rows, as the longest list needs. The final value is the last step's, read with `max_by`.

### Folds inside a Row

`Min` and `Max` of Dates and DateTimes whose precision can differ, and `Product`, follow the reference engine's left fold over the values in list order, with the rules of [Aggregate Functions](#aggregate-functions).

**CQL:** `Max({ @2020-01-15, @2021-03-01, null })` and `Product({ 2, 3, 4 })` (fixture `AggregateFunctions`). **Plan:** `Reduce` with a lambda fold.

```sql
aggregate(sort_array(collect_list(named_struct('o', __ordinal, 'v', __val))).v,
          CAST(NULL AS STRUCT<ts: TIMESTAMP_NTZ, p: INT, off: INT>),
          (__acc, __x) -> CAST(CASE WHEN __x IS NULL THEN __acc WHEN __acc IS NULL THEN __x
                                    WHEN (<__x < __acc at the precision both have>) ... END ...))

CASE WHEN (count(__val) = 0) THEN CAST(NULL AS INT)
     ELSE aggregate(sort_array(collect_list(named_struct('o', __ordinal, 'v', coalesce(CAST(__val AS INT), 1)))).v,
                    CAST(1 AS INT), (__acc, __x) -> CAST((__acc * __x) AS INT)) END
```

**Why:** These are the only two places the SQL writes a lambda (`EMIT-SQL-RELATIONAL`). `@2012` and `@2012-05-01` have no order between them, so Dates and DateTimes whose precision can differ have no total order, and SQL's `max` assumes one. Spark has no product aggregate, so `Product` is the same fold with multiplication, with each null counted as 1. Each fold reads the subject's values in order from a sorted `collect_list` ([Nest and Unnest](#nest-and-unnest)).

## Nest and Unnest

A list keeps its order and its duplicates in either form, as rows or as an array, so turning one form into the other never changes a CQL value. `flatten` joins the lists of a list in order, and a null inner list adds nothing.

**CQL:** `flatten ([Encounter] E return E.location)` (fixture `FhirFlattenLocations`), and any list define whose result is an array, such as `({ 1, 2, 2, 3, 3, 3 }) N return distinct N` (fixture `QueryClauses`). **Plan:** `Unnest` or `Flatten`, and a nesting `Reduce`.

```sql
-- unnest: each element of each row's array becomes a row, numbered in order
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY __ordinal ASC, __fo ASC) AS __ordinal,
       __fv AS __val
FROM (... __val.location AS __val ...) AS __i LATERAL VIEW posexplode(__val) __f AS __fo, __fv

-- nest: a subject's rows become one array, in ordinal order
SELECT __subject_id, sort_array(collect_list(named_struct('o', __ordinal, 'v', __val))).v AS __r0
FROM (...) GROUP BY __subject_id
```

**Why:** A list is rows by default, because filters, projections, set operations, and aggregates are native on rows (`DATA-LIST-ENCODING`). It becomes an array only where it must: a struct field, a nested list, an operator that takes the whole list as one argument, or a list literal ([How Values Are Held](design.md#how-values-are-held)). `posexplode` turns an array into rows and keeps each element's position, which orders the new rows after the row they came from. `collect_list` turns rows back into an array, but it doesn't guarantee an order, so the lowering collects `(ordinal, value)` structs and sorts them, since Spark orders structs field by field, and keeps the values. An empty subject gets `array()` from the outer join's `coalesce`.

## Dates and Times

### Date and DateTime Values

CQL dates and times have a precision: year, month, day, or time. A comparison can be null when the precision is too coarse to decide. Spark `DATE` and `TIMESTAMP` values have no precision, so the compiler stores precision as data (`LANG-INTERVAL`). It implements temporal comparison and the interval algebra (`during`, `overlaps`, `meets`, `before`, `after`, `same X as`, `included in`, and the rest) itself, in SQL. It never maps them onto native Spark date operators. Intervals are typed, and each end can be open or closed.

**CQL:** A FHIR date read from data, such as `P.birthDate` (fixture `FhirCoarseDateFilter`), and a literal, such as `@2012` (fixture `Temporal`). **Plan:** A `Map` that builds the temporal struct.

```sql
-- from FHIR text: split off the offset, pad to a full timestamp, and record the precision
CASE WHEN endswith(__val.birthDate, 'Z') THEN 'Z'
     WHEN (translate(right(__val.birthDate, 6), '-0123456789', '+9999999999') = '+99:99') THEN right(__val.birthDate, 6)
     ELSE '' END AS __c0,                                          -- the offset text
...
try_cast(concat(__c1, substr('0001-01-01T00:00:00.000', (length(__c1) + 1))) AS TIMESTAMP_NTZ) AS __c2,
named_struct('ts', __c2,
             'p', CASE WHEN (length(__c1) > 19) THEN 6 ELSE ((length(__c1) - 4) div 3) END,
             'off', CASE WHEN (__c0 = '') THEN CAST(NULL AS INT) WHEN (__c0 = 'Z') THEN 0
                         ELSE (CASE WHEN (substr(__c0, 1, 1) = '-') THEN -1 ELSE 1 END
                               * ((CAST(substr(__c0, 2, 2) AS INT) * 60) + CAST(substr(__c0, 5, 2) AS INT))) END)

-- a literal
named_struct('ts', CAST('2012-01-01T00:00:00.000' AS TIMESTAMP_NTZ), 'p', 0, 'off', CAST(NULL AS INT))
```

**Why:** The value is `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (`EXEC-CANON-TYPE`). `ts` is the wall-clock time padded with the earliest value of each missing part, `p` is the precision (0 for a year, 1 month, 2 day, 3 hour, 4 minute, 5 second, and 6 millisecond, which the text's length gives), and `off` is the value's own offset in minutes, or null when it has none. `TIMESTAMP_NTZ` is never shifted by the session time zone, so the struct keeps the value exactly as written. The offset is cut from the text with fixed-position string functions, with no regular expression (`EMIT-SQL-NO-REGEX`).

### Comparison at Mixed Precision

A comparison can be null when the precision is too coarse to decide. In CQL, `@2012 < @2012-05-01` is null, because a date known only to the year might fall on either side of May 1. Two values compare at the precision both have.

**CQL:** `@2012 = @2012-06` (fixture `Temporal`). **Plan:** A scalar comparison.

```sql
CASE WHEN (__c0 IS NULL OR __c1 IS NULL) THEN NULL
     WHEN (substr(CAST(__c2 AS STRING), 1, 4) < substr(CAST(__c3 AS STRING), 1, 4)) THEN false
     WHEN (substr(CAST(__c2 AS STRING), 1, 4) > substr(CAST(__c3 AS STRING), 1, 4)) THEN false
     WHEN true THEN NULL ELSE true END
```

**Why:** Each `ts` is written as text and cut to the shared precision: 4 characters for a year, 7 for a month, 10 for a day, 13 for an hour, 16 for a minute, and the whole text for seconds and milliseconds, which compare as one decimal precision (Comparison Operators, Equal). The ISO text orders the same way as the time, so comparing the cut text decides the order. When the cut values are equal but one value is more precise, the answer is null, since `@2012` might be June 2012 or not. Here the precisions are known at compile time, so that last test is `WHEN true`. Over data, the cut length comes from each row's `p` ([Interval Operators](#interval-operators)).

### Named Precision

An interval operator or a point comparison can name a precision, as in `X during day of Y` or `X on or before day of Y` (`LANG-INTERVAL-PRECISION`). ELM gives the precision as an attribute on `IncludedIn`, `Overlaps`, `OverlapsBefore`, `OverlapsAfter`, `Includes`, `Starts`, `Ends`, `Before`, `After`, `SameOrBefore`, `SameOrAfter`, and `SameAs`. The precision belongs to the comparison, so both operands are truncated to it before they are compared. Without that truncation, a coarse bound against a fine value returns null, and two values on the same day compare by their times.

`X overlaps before Y` means that `X` starts before `Y` and overlaps it. `X overlaps after Y` means that `X` ends after `Y` and overlaps it. Both halves use the named precision (CQL Reference, Interval Operators).

**CQL:** `@2024-01-05T08:00:00.000 before day of @2024-01-05T10:00:00.000` (fixture `TemporalNamedPrecision`). **Plan:** A scalar comparison at the named precision.

```sql
CASE WHEN (__c0 IS NULL OR __c1 IS NULL) THEN NULL
     WHEN (substr(CAST(__c2 AS STRING), 1, 10) < substr(CAST(__c3 AS STRING), 1, 10)) THEN true
     WHEN (substr(CAST(__c2 AS STRING), 1, 10) > substr(CAST(__c3 AS STRING), 1, 10)) THEN false
     ELSE false END
```

**Why:** Both operands are cut to the day's 10 characters. Two times on the same day are then equal at day precision, so `before day of` is false, where a plain `before` compares their hours and is true. A comparison at a precision below hour compares each value in its own offset, so it compares each value's own calendar date ([Offsets](#offsets)).

### Interval Operators

The compiler implements the interval algebra (`during`, `overlaps`, `meets`, `before`, `after`, `same X as`, `included in`, and the rest) itself, from point comparisons at shared precision, and never maps it onto native Spark date operators (`LANG-INTERVAL`). Intervals are typed, and each end can be open or closed.

**CQL:** `@2012-06-15 during Interval[@2012-01-01, @2012-12-31]` (fixture `Temporal`), and `E.period during "Measurement Period"` over data (fixture `GuideWalkthrough`). **Plan:** A scalar test of both bounds.

```sql
(CASE WHEN (__c0 IS NULL OR __c1 IS NULL) THEN NULL
      WHEN (substr(CAST(__c3 AS STRING), 1, CASE WHEN (__c2 >= 5) THEN 26 ELSE (4 + (3 * __c2)) END)
          < substr(CAST(__c4 AS STRING), 1, CASE WHEN (__c2 >= 5) THEN 26 ELSE (4 + (3 * __c2)) END)) THEN true
      ...
      WHEN (__c2 < greatest(least(__c0.p, 5), 2)) THEN NULL ELSE true END
 AND
 CASE ... END) AS __val            -- the same test against the high bound
...
coalesce(<low>, named_struct('ts', CAST('0001-01-01T00:00:00.000' AS TIMESTAMP_NTZ), 'p', 2, ...)) AS __c0,
coalesce(<high>, named_struct('ts', CAST('9999-12-31T00:00:00.000' AS TIMESTAMP_NTZ), 'p', 2, ...)) AS __c5
```

**Why:** `X during I` is `start of I <= X` and `X <= end of I`, each a three-valued comparison, joined with `AND`. The cut length is computed per row from the shared precision, `4 + 3 * p`, capped at 26. A closed null bound counts as the point type's minimum or maximum, which is why each bound is `coalesce`d with `0001-01-01` or `9999-12-31` ([Interval Bounds](#interval-bounds)).

### Interval Bounds

An interval whose low and high are both null is null, as the CQF reference reads it. The rule reads the interval's own bounds and never the translator type, so it holds alike for a selector, an interval rebuilt from a choice's bounds, and an interval built from data. The Reference's Point From calls `Interval[null, null]` "the maximum interval," but the compiler follows CQF so that its results match the engine that checks the measures. A single closed null bound still counts as the point type's minimum or maximum (Interval Operators, Start and End), where the Reference and CQF agree. So the end of a FHIR Period with no end is `9999-12-31T23:59:59.999`, and a duration to it is a number (`FhirOpenPeriodEnd`).

The translator converts an interval `X` to another point type, or an interval of a choice to an interval of one member, as `Interval[f(X.low), f(X.high)]` with `X`'s closedness. The IR holds that as `IntervalPromotion(X, interval)`. The compiler keeps `X`'s closedness, so the promoted bounds count as `f` of `X`'s start and end.

**CQL:** `end of O.effective.toSpan() after @2030-01-01T00:00:00.000Z` over an Observation whose Period has no end (fixture `FhirOpenPeriodEnd`), and `start of` and `end of` an interval with a null bound (fixture `IntervalNullBound`). **Plan:** A scalar bound read.

```sql
coalesce(__c3, named_struct('ts', CAST('9999-12-31T23:59:59.999' AS TIMESTAMP_NTZ), 'p', 6, 'off', CAST(NULL AS INT)))
```

**Why:** `end of` an interval with a closed null high is the point type's maximum, so the SQL substitutes it with `coalesce`, at millisecond precision, and every later comparison or duration works on a real value.

### Offsets

A date-time with no offset takes the offset of the evaluation request (CQL Reference, Types, DateTime). A run sets that offset with the `evaluation.offset` setting, written as `+hh:mm` or `-hh:mm`. It is `+00:00` when the run sets none. The client takes it from `evaluation_offset("+05:30")`, from the Spark conf `spark.cqldatabricks.evaluationOffset`, or from the environment variable `CQL_DATABRICKS_EVALUATION_OFFSET` (`LANG-EVALUATION-OFFSET`). The compiler writes the offset into the SQL as a literal, and it stores a date-time with no offset as a plain value in the evaluation offset. A define that reads another reads that plain value, and so does a stored result, which later runs take as an input (`LANG-DATETIME-OFFSET`).

A date-time can have an offset of its own. Examples are a FHIR date-time read from data, text converted with `ToDateTime` of a String, and a date-time literal with an offset, such as `@2024-03-01T23:30:00.000-05:00`. A literal whose offset is computed, not written, fails the compile. A comparison, an ordering, or a duration moves such a value to the evaluation offset first, when the value has hour precision or finer. So `2024-07-01T23:30:00-05:00` is `2024-07-02T04:30:00` in UTC. Two values in different offsets then compare, order, and subtract by instant, as the reference does. A value of day precision or coarser never moves.

The compiler holds a Date or DateTime as `STRUCT<ts, p, off>` (`plan/TemporalForms.scala`, `EXEC-CANON-TYPE`). `ts` is the value's own wall-clock time, and `off` is its own offset, which is null for the evaluation offset. The value keeps both while its define computes it:

- **Named Precision Below Hour:** A comparison at a named precision below hour, such as `same day as` or `before day of`, compares each value in its own offset, so it compares each value's own calendar date, as the reference does.
- **`date from` and Components:** `date from` and the component extractors read the value in its own offset, as the reference does.
- **Everything Else:** Every other comparison, ordering, or duration moves a value of hour precision or finer to the evaluation offset with `timestampadd`, so no form depends on the session time zone.
- **Stored Defines:** A define stores a date-time as its text in the evaluation offset, with no offset of its own. A define that reads it therefore reads the moved value, and `date from` reads the date in the evaluation offset. No conformance test checks that case against the reference.

`DateTimeOffsetPrecision` checks these rules over literals, and `FhirDateTimeOffsetData` checks them over data. The compiler matches the reference on every offset cell. Its one deviation in `FhirDateTimeOffsetData`, `Starts At 04:30 UTC`, is about seconds and milliseconds, which the compiler compares as one precision, as a decimal (Comparison Operators, Equal). A value to the second equals a value to the millisecond with the same seconds, where CQF gives null. `DateTimeEvaluationOffset` runs at `+05:30`, and the compiler matches the reference there too.

A reader of a define's result reads through a read projection (`SqlValueRead`). Each define shape publishes it as `valueRead`, a SQL expression over `__val`. The projection appends the evaluation offset to each millisecond-precision date-time that the value's type reaches. Those are the value itself, an interval's bounds, a list's elements, and a tuple's elements. The offset is the run's evaluation offset, as a literal. A coarser date-time keeps no offset, as the reference renders it. The client's `exec()` frames and the conformance harness read through this projection (`DateTimeOffsetReturned` checks it). A date-time inside a Choice value reads with no offset.

**CQL:** `@2024-03-01T23:30:00.000-05:00 = @2024-03-02T04:30:00.000Z` (fixture `DateTimeOffsetPrecision`). **Plan:** A scalar comparison of instants.

```sql
CASE WHEN (__c0 IS NULL OR __c1 IS NULL) THEN NULL WHEN (__c2 < __c3) THEN false WHEN (__c2 > __c3) THEN false ELSE true END
...
CASE WHEN ((__c0.p >= 3) AND __c0.off IS NOT NULL) THEN timestampadd(MINUTE, (0 - __c0.off), __c0.ts) ELSE __c0.ts END AS __c2,
CASE WHEN ((__c1.p >= 3) AND __c1.off IS NOT NULL) THEN timestampadd(MINUTE, (0 - __c1.off), __c1.ts) ELSE __c1.ts END AS __c3
```

**Why:** `timestampadd` moves each value of hour precision or finer from its own offset to the evaluation offset, here `+00:00`, so no form depends on the session time zone. The `p >= 3` test leaves a value of day precision or coarser where it is, and a comparison at a named precision below hour skips the move, so `same day as` compares each value's own calendar date.

### Components

`year from X`, `month from X`, and the other component extractors return one component of a date, time, or date-time as an Integer. They return null when `X` is null or less precise than the component (`LANG-DATETIME-COMPONENT`, CQL Reference, Date and Time Operators, Component From). So `month from @2024` is null.

**CQL:** `month from @2024` and `year from @2024-03-15T10:30:45.123` (fixture `DateTimeComponent`). **Plan:** A scalar read gated by precision.

```sql
CASE WHEN (__c0.p >= 1) THEN month(__c0.ts) END AS __val    -- month from @2024: null
CASE WHEN (__c0.p >= 0) THEN year(__c0.ts) END AS __val     -- year from the DateTime: 2024
```

**Why:** `@2024` is padded to January in `ts`, so `month(ts)` alone would answer 1. The precision test makes it null instead.

### Durations, Differences, and Ages

A date or time known only to some precision stands for every instant in that span (`LANG-INTERVAL-UNCERTAINTY`, CQL Reference, Date and Time Operators, Duration and Difference, and Clinical Operators, CalculateAgeAt).

- **Precise Operands:** An operand at least as precise as the unit gives one value, with a missing component read as its first value. `years between @1980 and @2024-06-01` is 44, and `years between @1980-07-15 and @2024` is 43.
- **Coarse Operands:** An operand less precise than the unit gives an uncertainty interval. Each operand is taken at the unit's precision. A finer operand is cut to it, and a coarser one takes its first or last value there. `months between @1980 and @2024-06-01` is 522 to 533.
- **Comparisons:** A comparison (`<`, `<=`, `>`, `>=`, `=`) or an `in` with the interval is true or false when every value agrees, and null otherwise. `>= 520` is true, and `>= 530` is null.
- **Arithmetic:** `+` and `-` move both ends. The reference refuses arithmetic on an uncertainty interval, so no conformance test checks it.
- **Other Uses:** Any other use, including a define's returned value, gives the one value when the operands are precise enough for the unit, and null otherwise (`DEC-UNCERTAIN-INTEGER`). The reference returns the interval.
- **Years:** A count in years is always one value, since every date and time is at least year-precise, so an age in years needs no uncertainty interval.
- **Smaller Units:** An age in months, weeks, days, hours, minutes, or seconds is the duration in that unit between the birth date and the date given (CalculateAgeAt). A birth date known to the year gives an age in months that is an uncertainty interval. A birth date with no time gives an age in hours that is one value.

The `UncertaintyResolver` rule in Normalize turns each such node into its two ends. Lowering then computes the ends from the operands' precision at run time.

**CQL:** `months between @1980 and @2024-06-01 >= 530` (fixture `UncertainDuration`). **Plan:** Two ends from Normalize, then a three-valued comparison.

```sql
CASE WHEN (CASE WHEN (least(__c0.p, __c1.p) >= 1) THEN try_cast(timestampdiff(MONTH, __c2, __c3) AS INT)
                ELSE try_cast(timestampdiff(MONTH, <__c2 at its earliest or latest month>, <__c3 cut to the month>) AS INT) END ...
```

**Why:** Normalize gives each such duration its two ends (`UncertaintyResolver`), and the SQL computes them with `timestampdiff`, taking the coarse operand at its first and last value. When both operands are at least as precise as the unit, the two ends are equal and the SQL computes one `timestampdiff`. An age is the same duration from the birth date (fixture `FhirAgeInMonths`).

### Collapse

`collapse` merges the intervals of a list that overlap or meet, in order of their starts. Without `per`, two intervals meet when the next start is on or before the successor of the last merged end, at the point's own unit. With `per`, the next start and the last merged end are first cut to the `per` unit's precision. They join when the start is on or before the end plus the quantity. A merged interval keeps its own bounds.

Without `per`, `collapse` lowers for Integer, Date, and DateTime intervals, and a list of any other point type is refused. A span read from a FHIR Period with no start never merges, because an overlap test against a null bound is null (Interval Operators, Overlaps), and `FhirUnknownStartCollapse` checks it.

The compiler supports `per` only where that rule and the CQF reference agree. A DateTime list supports `per 1` of a year, month, day, hour, minute, or second. A Date list supports `per 1 day`. It refuses every other `per` with `UnsupportedNode`. That covers any `per` over Integer or Decimal intervals, a Date list per months, years, weeks, or more than 1 day, and a DateTime list per weeks, per milliseconds, or per more than 1 unit. A `per` that is not a literal quantity is refused too (`EVAL-COLLAPSE-ISLANDS`).

The three sources differ outside those cases. The CQL Reference's pseudo-code aligns to `per`-sized partitions from the first start. CQF 4.8.0 adds `per` to each end, merges on overlaps or meets, and can keep the extended end. Only for a temporal `per 1` does it compare the original intervals at the unit's precision. So `collapse {[@2026-01-01, @2026-01-02], [@2026-01-05, @2026-01-06]} per 2 days` is one interval in CQF and two under the successor rule.

**CQL:** `collapse { Interval[1, 5], Interval[3, 8], Interval[10, 12] }` (fixture `Collapse`). **Plan:** `Collapse`.

```sql
SELECT __subject_id, min(named_struct('at', __lo, 'v', __lo)).v AS __lo, max(named_struct('at', __hi, 'v', __hi)).v AS __hi
FROM (
  SELECT *, sum(CAST(((__unk OR (__rn = 1)) OR NOT coalesce((CAST(__lo AS BIGINT) <= (CAST(__prev.v AS BIGINT) + 1)), false)) AS INT))
              OVER (PARTITION BY __subject_id, __unk ORDER BY __lo ASC, __ordinal ASC) AS __isl
  FROM (
    SELECT *, lag(__run, 1) OVER (PARTITION BY __subject_id, __unk ORDER BY __lo ASC, __ordinal ASC) AS __prev
    FROM (
      SELECT *, max(named_struct('at', __hi, 'v', __hi)) OVER (PARTITION BY __subject_id, __unk ORDER BY __lo ASC, __ordinal ASC) AS __run,
                row_number() OVER (PARTITION BY __subject_id, __unk ORDER BY __lo ASC, __ordinal ASC) AS __rn
      FROM (SELECT *, (__lo IS NULL OR __hi IS NULL) AS __unk FROM (<the intervals' bounds>)) ...
GROUP BY __subject_id, __unk, __isl
```

**Why:** An interval starts a new merged interval when its start falls after the successor of the latest end among the intervals that start before it. Comparing each interval with every earlier one would grow with the square of a subject's intervals, so the lowering solves it as gaps and islands in one ordered pass ([A Superset of Relational Algebra](design.md#a-superset-of-relational-algebra)):

1. A running `max` of the ends, ordered by start, gives the latest end so far (`__run`).
2. `lag` reads that running end at the row before (`__prev`).
3. A row starts an island when its start is after the successor of that end, here `__prev + 1` for Integer intervals.
4. A running `sum` of the island starts numbers the islands (`__isl`).
5. Grouping by island gives each merged interval its least start and greatest end.

The ends are compared as `named_struct('at', <instant>, 'v', <end>)`, which picks by instant and keeps the end's own precision. An interval with an unknown bound (`__unk`) is kept in its own partition and never merges.

### Expand

`expand` gives the unit intervals of size `per` that cover the intervals of a list, once each and in order, or the points of one interval. The compiler lowers a Date interval with no `per` or with `per 1 day`, and an Integer interval with no `per` or with `per 1`, where the CQL Reference and CQF agree. An interval with a null bound raises an error at run time, as it does in CQF, since it runs to the point type's maximum. The compiler refuses `expand` over DateTime intervals. The CQL Reference cuts both bounds to the `per` unit and keeps each unit from the first to the last. So `expand { Interval[@T10:00, @T12:30] } per hour` is three intervals. CQF 4.8.0 cuts the bounds and drops the last unit. A stay from `2026-03-01T10:00` to `2026-03-04T09:00` is therefore three days in CQF and four by the Reference.

**CQL:** `expand "Stay Dates" per day`, over each finished encounter's `Interval[date from start of E.period, date from end of E.period]` (fixture `FhirExpandPerDay`). **Plan:** `Unnest` of a generated sequence, then `Distinct` and `Sort`.

```sql
CASE WHEN __val IS NULL THEN NULL
     WHEN (__val.low IS NULL OR __val.high IS NULL) THEN raise_error('expand of an interval with a null bound: it has no end to expand to')
     WHEN (CAST(__val.low.ts AS DATE) > CAST(__val.high.ts AS DATE)) THEN CAST(array() AS ARRAY<DATE>)
     ELSE sequence(CAST(__val.low.ts AS DATE), CAST(__val.high.ts AS DATE), make_interval(0, 0, 0, 1, 0, 0, 0)) END AS __val
... LATERAL VIEW posexplode(__val) __f AS __fo, __fv
...
SELECT __subject_id, min(__ordinal) AS __ordinal, min_by(__val, __ordinal) AS __val ... GROUP BY ...  -- each day once
...
named_struct('low', __val, 'high', __val) AS __val                                                     -- the day as a unit interval
```

**Why:** `sequence` generates each interval's days in one row, and `posexplode` turns them into rows, so the days of every interval become one relation. Grouping by day keeps each day once, as "once each" requires, and the sort orders them by date. Each day then becomes the unit interval `[d, d]`. A null bound has no end to expand to, so `raise_error` fails the run, as CQF does.

## Quantities

### Quantities and Units

A CQL quantity has a unit. Arithmetic and comparison need UCUM conversion (`LANG-QUANTITY`, `sema/Ucum.scala`). A quantity is a struct of `value` and `unit`.

A FHIR quantity becomes a System quantity the way FHIRHelpers 4.0.1 `ToQuantity` makes it. Its unit is its `code`, else its `unit`, else `'1'`. A UCUM duration code is read as its calendar unit (`ToCalendarUnit`: `d` is `day`, `wk` is `week`, and `a` is `year`). A comparison of a quantity whose unit is known only per row with one of a known unit scales the first to the second's unit, and it is null when the two units are not commensurable.

ELM's `Instance` builds a typed value from named slots, usually in FHIRHelpers (`ToQuantity`, `ToRatio`, `ToCode`). The IR node keeps the declared type, so it types as the System type and lowers to the canonical struct (`LANG-INSTANCE`).

**CQL:** `convert 36 'h' to 'd'`, and `convert First({ 30 days, 2 weeks }) to 'd'`, whose unit is known only per row (fixture `ConvertQuantity`). **Plan:** A scalar conversion.

```sql
-- a unit known at compile time: constant factors
named_struct('value', CAST(((<36 'h'>.value * CAST(3600000 AS DECIMAL(38,8))) / CAST(86400000 AS DECIMAL(38,8))) AS DECIMAL(28,8)), 'unit', 'd')

-- a unit known per row: a map lookup
((__c0.value * try_element_at(map('d', 86400000, 'h', 3600000, 'min', 60000, 'ms', 1, 's', 1000, 'wk', 604800000), __c0.unit))
 / CAST(86400000 AS DECIMAL(38,8))) AS __c1
```

**Why:** When both units are known at compile time, the factor is a constant from the UCUM table. A FHIR quantity's unit is in the data, so the factor is a map lookup per row, and `try_element_at` gives null for a unit the map doesn't list, which makes the conversion null rather than wrong. Calendar durations such as `30 days` are not UCUM units, so a row whose unit is a calendar word converts to null here, as the reference does. A FHIR `Age` builds its duration from its unit per row with `make_interval` instead ([What the SQL Calls](design.md#what-the-sql-calls)).

## Strings

### String Operators

The CQL string operators follow the CQL Reference, String Operators, operator by operator, including its null rules (`LANG-STRING`). `Upper`, `Lower`, `Length` of a string, `StartsWith`, `EndsWith`, and `PositionOf` are each null when an operand is null. `Substring` is null when the string or the start is null. The CQF reference agrees, except for `Length` of a null computed by another expression, such as `Length(Lower(null as String))`. That case raises an error in the reference. The harness has no deviation kind for a reference error (`CONF-REF-DEVIATION`), so the fixture checks only `Length(null as String)`. `&` treats a null operand as the empty string, and `+` on strings returns null when either operand is null. Indexes are zero-based.

`Length`, `Substring`, and `PositionOf` count UTF-16 code units, as the reference does, so a character outside the Basic Multilingual Plane counts as 2. `Substring` is null when its start is below 0, or at or past the end of the string. A null length, or a length past the end, reads to the end, as in the reference. A negative length gives the empty string. `PositionOf` is -1 when the pattern is absent, and 0 when the pattern is empty.

The compiler differs from the reference in two cases, and the `Strings` fixture declares both (`CONF-REF-DEVIATION`):


- **Half a Character:** A non-empty `Substring` that starts or ends between the two code units of a character outside the Basic Multilingual Plane is null. A Spark string can't hold half of a character, and one patient's text must not fail the run (`LANG-RUNTIME-COND`). The reference returns the half.

`LastPositionOf`, `Combine`, `Matches`, `ReplaceMatches`, and `SplitOnMatches` fail the compile after Load with `UnknownExpr`. Indexing a string, as in `'abc'[0]`, is refused at compile time (`UnsupportedNode`). `Split` takes only a constant separator. `Length` of a list fails at lowering (`UnsupportedNode`).

**CQL:** `Length('😀')` and `Substring('Hello', null as Integer)` (fixture `Strings`). **Plan:** A scalar expression over the UTF-16 encoding.

```sql
CAST((octet_length(encode('😀', 'UTF-16BE')) div 2) AS INT) AS __val      -- 2

CASE WHEN (((__c2 IS NULL OR __c1 IS NULL) OR (__c2 < 0)) OR (__c2 >= __c1)) THEN NULL
     WHEN ((substring(__c0, ((__c2 * 2) + 1), 1) >= X'DC') AND (substring(__c0, ((__c2 * 2) + 1), 1) <= X'DF')) THEN NULL
     ELSE decode(substring(__c0, ((__c2 * 2) + 1)), 'UTF-16BE') END AS __val
...  encode('Hello', 'UTF-16BE') AS __c0, CAST(NULL AS INT) AS __c2
```

**Why:** Spark's string functions count characters, but CQL counts UTF-16 code units, so the lowering encodes the string as UTF-16 and works on its bytes, 2 per code unit. A start that lands on a low surrogate (bytes `DC` to `DF`) would cut a character in half, so the result is null there. The SQL calls no regular expression function, except Spark's `split` for a CQL `Split` read as a list ([What the SQL Calls](design.md#what-the-sql-calls), `EMIT-SQL-NO-REGEX`).

## Storage

### Stored Defines and Cuts

Storing a define or part of one changes how often its query is analyzed and computed, never its value.

**CQL:** Any define the materialize policy stores, and any define the planner cuts, such as the fold above (fixture `AggregateRollout`) or a `let` chain (fixture `LetChainDepth`). **Plan:** A stored statement.

```sql
CREATE TABLE DistinctFold_fold_d5ee10c2 AS
SELECT __subject_id, row_number() OVER (PARTITION BY __subject_id ORDER BY __ordinal ASC) AS __n, __val
FROM (...) AS __i;
```

**Why:** A stored statement lets its readers scan stored rows rather than analyze its query again at each read. The planner cuts only where a reproduction failed a hard limit without the cut, and the materialize policy stores the defines worth keeping. The kinds of cut, and the reasons for each, are in [Cuts](design.md#cuts).
