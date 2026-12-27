# Execution model

How the optimized IR becomes Spark SQL, and how that SQL runs. Covers the `EXEC-*` and `EVAL-*`
requirements.

## The script

The compiler emits a Spark SQL script (`EXEC-SQL-BACKEND`): one statement per define and per cut, in dependency
order. Most defines are `CREATE OR REPLACE TEMP VIEW`. A stored statement is a temporary table or a table
(`DATA-MATERIALIZE-STORAGE`). The client runs it with `spark.sql`.

Every define is evaluated set-at-a-time across the population, keyed by `__subject_id`.

The script is text, so it can be read and reviewed (`EXEC-PLAN-VISIBILITY`). It also keeps the compiler
off the execution classpath: the compiler never needs a Spark session (`ARCH-PURITY`).

## Two layers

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

- `EVAL-3VL-VIA-SQL`: logical and null operators lower to native Spark SQL, whose Kleene logic matches
  CQL.
- Tuples and lists are built with native constructors such as `named_struct`.
- `EVAL-UNION-DEFER`: a heterogeneous `union` becomes `UNION ALL` of homogeneous arms, with the
  operator after it pushed into each arm.
- Control flow lowers to `CASE`. The only higher-order function is `aggregate`, for the two folds in
  [Native SQL](#native-sql).
- `EMIT-SQL-FLAT-CHOICE`: a heterogeneous union's discriminated struct is flattened to top-level, demand-pruned
  slots per union arm.

## Native SQL

Every operator lowers to native Spark SQL. The emitted SQL calls no user-defined function (`EMIT-SQL-RELATIONAL`,
`DEC-RELATIONAL-LOWERING`). A list a computation iterates is a join, an aggregate, a window, a generator or a native
array function.

Two folds use one `aggregate` whose lambda reads only the running value and the next one:

- Min and Max of Dates or DateTimes whose precision can vary, since the answer depends on the order of the values.
- Product, over Integer, Long or Decimal items, which Spark SQL has no exact aggregate for.

## Temporal units in data

Most `date ± Quantity` has a unit known at compile time. FHIR `Age` carries its unit in the data
(`Age.code`), so the unit is a column. The lowering reads the unit per row, with `make_interval` over a `CASE` on the
calendar units (`plan/TemporalForms.scala`, `addQuantity`).

## Other requirements

- `EXEC-CANON-TYPE`, `EXEC-DEMAND-TYPING`: temporals, quantities and intervals are normalized once,
  above the retrieve, as structs of primitives, and only for the fields a measure computes on.
- `EXEC-PATIENT-PARTITION`: the plan partitions by `__subject_id`, so a patient's resources are
  colocated.
- `EXEC-CQF-LEVERAGE`: the CQF project supplies the ELM front end and the ground-truth oracle.

## Known trade-offs

- A patient with very many resources is one large row.
- Struct equality and ordering need canonical units and code order.
- Semi-join versus nested-loop choices need a cardinality signal the compiler doesn't have.

## Not done

- Spark UDTs for normalized types.
