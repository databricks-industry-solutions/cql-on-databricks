# Execution model

How the optimized IR becomes Spark SQL, and how that SQL runs. Covers the `EXEC-*` and `EVAL-*`
requirements.

## The script

The compiler emits a Spark SQL script (`EXEC-SQL-BACKEND`): one statement per define, in dependency order.
Most defines are `CREATE OR REPLACE TEMP VIEW`. Materialization barriers are temporary tables or tables
(`DATA-MATERIALIZE-STORAGE`). The client runs it
with `spark.sql`.

Every define is evaluated set-at-a-time across the population, keyed by `__subject_id`.

The script is text, so it can be read and reviewed (`EXEC-PLAN-VISIBILITY`). It also keeps the compiler
off the execution classpath: the compiler never needs a Spark session (`ARCH-PURITY`).

## Two layers — `EVAL-TWO-LAYER`

Each define lowers into two layers woven into one plan:

- The data-access layer: relational structure (`FROM`, `JOIN`, `WHERE`, `GROUP BY`, `EXISTS`).
- The calc layer: CQL scalar semantics (3VL, precision-aware temporals, intervals, quantities).

Calc results flow back into relational operators, so pushdown still works.

Data-access layer:

- `EVAL-RETRIEVE-RELATIONAL`: a retrieve lowers to a relational subplan over the retrieve function.
- `EVAL-VS-PUSHDOWN`: value-set membership is a semi-join at the retrieve.
- `EVAL-JOIN-PUSHDOWN`: `with` and `without` lower to semi- and anti-joins with a 3VL `such that`.
- `EVAL-STATUS-RELATIONAL`: status and profile helpers inline to relational predicates.

Calc layer:

- `EVAL-OP-GRANULARITY`: a fixed, versioned catalog of operators. No measure-specific UDFs.
- `EVAL-3VL-VIA-SQL`: logical and null operators lower to native Spark SQL, whose Kleene logic matches
  CQL.
- `EVAL-NATIVE-MARSHAL`: operators take and return native Spark types (structs, arrays). The arrays lowering passes ISO strings to its UDFs.
- `EVAL-COMPOSITE-IN-PLAN`: tuples and lists are built with native constructors such as `named_struct`.
  The catalog UDF `cql_to_interval` returns a struct.
- `EVAL-UNION-DEFER`: a heterogeneous `union` becomes `UNION ALL` of homogeneous arms, with the
  operator after it pushed into each arm.
- `EVAL-HOF-CONTROL`: control flow lowers to `CASE`. The arrays lowering also uses higher-order functions (`aggregate`,
  `transform`, `filter`). The relational lowering uses `aggregate` for two folds only.
- `EVAL-CHOICE-NARROW`, `EMIT-SQL-FLAT-CHOICE`: Choice navigation lowers natively, to demand-pruned
  top-level slots per union arm. Emitted SQL calls no Choice UDF. The catalog still lists `cql_variant_valid`, which no emitter calls.

## Native first, opaque where it explodes — `EXEC-NATIVE-FIRST`, `EXEC-OPAQUE-UDF`

Some CQL constructs (partial-precision temporals, `toInterval`, unit conversion) expand into deep
`CASE`/`struct` trees that make Catalyst analysis expensive. SQL-body functions don't help, because
Catalyst inlines them. An opaque JVM UDF is a black box to the analyzer, so one call replaces the tree.

Under the arrays lowering, the compiler uses native SQL where it is compact and relational (3VL, same-precision comparison, value-set semi-joins), and an opaque UDF where the native form would explode. Under that lowering, repeated pure-scalar operators default to the UDF (`EXEC-UDF-FIRST`, `EMIT-SQL-TEMPORAL-UDF-OPAQUE`). The relational lowering writes these forms in native SQL.

Native SQL stays for: relational and set operations, filters that must push down, constant-foldable
literals, values with no fixed return type (built in-plan with `named_struct`) and towers already behind
a barrier.

Under the arrays lowering, a composite UDF that folds a recurring composition is allowed only when each part is also callable on its
own, the composite measurably beats the parts, and it is named for the pattern (`EXEC-UDF-COARSE`).

## The UDF catalog — `EXEC-UDF-LIBRARY`, `EXEC-UDF-CATALOG`

`compiler/runtime/udf` is a versioned JAR with a fixed catalog of opaque UDFs, registered by name and
declared deterministic. The compiler never generates a UDF. Under the arrays lowering, each call site picks the catalog entry for the resolved type.

The catalog (`CqlRuntimeUdfs.catalog`): `cql_temporal_cmp`, `cql_temporal_same_prec`,
`cql_temporal_step`, `cql_date_add`, `cql_age_at`, `cql_temporal_boundary`, `cql_to_interval`,
`cql_convert_quantity`, `cql_variant_valid`.

CQL semantics live once in `runtime.eval.CqlOps` (`EVAL-OPS-CORE`). The UDFs are thin wrappers over it.
Expensive registries (UCUM, time zones) are built once per executor JVM (`EXEC-UDF-REGISTRY-CACHE`,
`EVAL-GLOBAL-PRELOAD`).

The arrays lowering's functions are registered two ways:

- With `spark.udf.register` after `spark.addArtifact`, for local Spark Connect and the conformance suite
  (`CqlRuntimeUdfs.install`).
- As Unity Catalog Scala UDFs, by `compiler/runtime/uc` from the manifest in `UcFunctionManifest`
  (`EXEC-UC-MANIFEST`).

## Temporal units in data — `EXEC-SQL-TEMPORAL-RUNTIME-UNIT`

Most `date ± Quantity` has a unit known at compile time. FHIR `Age` carries its unit in the data
(`Age.code`), so the unit is a column. Under the arrays lowering, the opaque-UDF path handles that. The arrays lowering's native `make_interval` path needs the unit at compile time, which is a known gap. The relational lowering reads the unit per row, with `make_interval` over a `CASE` on the calendar units (`plan/TemporalForms.scala`, `addQuantity`).

## Other requirements

- `EXEC-CANON-TYPE`, `EXEC-DEMAND-TYPING`: temporals, quantities and intervals are normalized once,
  above the retrieve, as structs of primitives, and only for the fields a measure computes on.
- `EXEC-PATIENT-PARTITION`: the plan partitions by `__subject_id`, so a patient's resources are
  colocated.
- `EXEC-CQF-LEVERAGE`: the CQF project supplies the ELM front end and the ground-truth oracle.
- `EXEC-SELFDIFF`: under the arrays lowering, the UDF and native forms must give identical results. A difference is a bug.
- `EMIT-SQL-CORRELATED-ARRAY`: under the arrays lowering, a query used as one value inside another query's clause
  (`First("Admissions" S where S.start after Visit.end sort by start of period)`) runs over one array per
  subject of each define or retrieve it reads, joined onto the outer rows, as higher-order functions whose
  lambdas read the outer alias. A query nested in it is a nested lambda. A single-source `exists` in a
  `where` stays a semi-join.
- `EMIT-SQL-LAMBDA-CSE`: under the arrays lowering, Spark does not eliminate common subexpressions inside a lambda. So an interval or
  temporal operand that reads a lambda's own variable is built once at that lambda, as a field of a one-element
  carrier array, and every use reads the field. An operand that reads only an enclosing lambda's variable is built
  at that lambda, and one that reads none at the enclosing row. A column or field read is never bound.
- `EMIT-SQL-ANALYZER-PASSES`: under the arrays lowering, Spark's analyzer resolves a plan node only after its child, so the analyzer passes of
  stacked SELECTs add up. Columns computed over a filter's result (`SELECT *, <cols> FROM (SELECT * FROM f WHERE p)`)
  are computed in one projection with the predicate (`SELECT *, <cols>, p AS __shw FROM f`), and the filter reads the
  predicate's column, so they resolve together. The optimizer pushes the filter back below the columns, so they are
  still computed for the kept rows only. Columns that can raise an error stay above the filter that guards them.

## Known trade-offs

- A patient with very many resources is one large row.
- Struct equality and ordering need canonical units and code order.
- Semi-join versus nested-loop choices need a cardinality signal the compiler doesn't have.

## Not done

- Per-patient evaluation inside a UDF or `mapPartitions`.
- Spark UDTs for normalized types.
- SQL-body functions for hard semantics, because Catalyst inlines them.
- Generating UDFs per compilation.
