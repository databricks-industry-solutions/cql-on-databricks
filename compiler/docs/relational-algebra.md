# Lowering CQL to Relational Algebra

A CQL define reads as a program for one patient: take this patient's encounters, keep the ones in the measurement period, and count them. The compiler runs that program for every patient at once (`ARCH-SET-EVAL`), so it restates each CQL operator in the algebra that a SQL engine plans and runs. This page explains which algebra the plan uses, why relational algebra in its textbook form can't express CQL, which Spark SQL features make the restatement practical, and which of those features the algebra itself can't describe. [compiler-internals.md](compiler-internals.md) describes the passes, and [the CQL to SQL guide](cql-to-sql-guide.md) shows the SQL for one library.

## A Superset of Relational Algebra

Codd's relational algebra works on relations that are sets of flat tuples. In its usual textbook form, it has six operators: selection (σ), projection (π), product (×), union (∪), difference (−), and rename (ρ). Join, semi-join (⋉), and anti-join (▷) are built from them. A SQL engine plans in this algebra, so a lowering that stays in it gets join reordering, predicate pushdown, and parallel execution from the engine. An opaque function call, by contrast, hides its shape from the planner ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).

The plan (`plan/Plan.scala`, `ARCH-PLAN-DAG`) keeps those operators and extends them in five ways. The next section shows the CQL construct that needs each one:

- **Bags with an Order Column:** A relation is a bag of rows, so duplicates stay, and each row has an `__ordinal` that orders the rows of one subject (`DATA-LIST-ENCODING`).
- **Grouping and Aggregation:** Grouping (γ) reduces a subject's rows to one value, as `Count`, `exists`, `First`, and the CQL aggregate functions do.
- **Outer Joins:** A left outer join to the subjects keeps a subject that has no rows, so it still gets an answer.
- **Nested Values:** A value can be a struct or an array. Unnest (μ) turns an array into rows, and nest (ν) collects rows into an array.
- **Order and Recursion:** A window over a subject's ordered rows numbers them and reads the row before. Recursion repeats a step until the step returns no rows, which a fold needs.

Each relation operator in the plan has one SQL form (`plan/PlanEmit.scala`). These are the main ones:

| Plan Node | Algebra | SQL Form |
|---|---|---|
| `Scan` | A base relation, keyed by subject | The bound view, numbered by `row_number()` over the resource id |
| `Filter` | Selection (σ), under CQL's three-valued logic | `WHERE`, with the predicate read through a generator |
| `Map` | Extended projection (π) | A `SELECT` of computed columns |
| `Product` | Product (×), within each subject | A join on `__subject_id` |
| `Concat` | Bag union (⊎) | `UNION ALL`, numbered again left arm first |
| `Distinct` | Duplicate elimination (δ), first row kept | `GROUP BY` the value's equality key, keeping the least ordinal |
| `Except`, `Intersect` | Anti-join (▷) and semi-join (⋉) on the value | `LEFT ANTI JOIN` and `LEFT SEMI JOIN` with null-safe equality |
| `Unnest`, `Flatten` | Unnest (μ) | `LATERAL VIEW posexplode` |
| `Sort` | Sort (τ) | `row_number()` over the sort keys, ties in input order |
| `Collapse` | An ordered scan of each subject's rows | `lag`, a running `max`, and a running `sum` over a window |
| `Fold` | Least fixpoint | `WITH RECURSIVE` |
| `Reduce` | Grouping (γ), then an outer join to the subjects | `GROUP BY __subject_id`, a `LEFT OUTER JOIN` to the base view, and `coalesce` |

## Lifting a Per-Patient Program

The step from one patient to all of them adds a key. A CQL list for one patient becomes a relation of `(__subject_id, __ordinal, __val)` rows for every patient, and an aggregate for one patient becomes a grouping by `__subject_id` (`ARCH-GRAIN`). Every operator in the table above keeps the key, so no row of one patient meets a row of another unless the CQL relates them.

A nested query adds one more key. Take `Visits With Observation` from [the guide](cql-to-sql-guide.md#correlation):

```cql
define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id
```

For one patient, the `with` runs once per visit `E`, so it is a dependent join (the inner relation depends on the outer row). The lowering removes the dependence by carrying each visit's ordinal and value as key columns (`__k_E`, `__v_E`). The Observations join to the visits on `__subject_id`, the `such that` filters the pairs, and the `exists` groups by `(__subject_id, __k_E)`, which gives one answer per visit (`EMIT-SQL-CORRELATED-JOIN`). Each level of nesting in the CQL adds one key column, and the SQL has no correlated subquery. The technique is loop lifting, which relational compilers for XQuery use for that language's ordered, nested loops (see References).

## Where Plain Relational Algebra Falls Short

Each example below shows a CQL expression that Codd's algebra answers wrong, can't express, or can express only at a cost that grows with the square of a subject's rows, and the extension that fixes it.

### Lists Have Order and Duplicates

A CQL list is ordered and keeps duplicates (`LANG-LIST`). A set has neither, so `First("Visits In Period")` has no meaning over a set, and `Count([Encounter] E return all E.status)` over two finished encounters counts 1 after a set projection where CQL counts 2. The plan works over bags and keeps the order as data in `__ordinal`, because Spark keeps no row order across a shuffle. Each operator that makes a list defines the new order: `Concat` puts the left rows first, `Sort` orders by its keys with ties in input order (`LANG-QUERY-SORT`), and `Product` orders by the first source, then the second.

### An Empty Group Has No Row

`Count("Visits In Period")` is 0 for a patient with no visits. Grouping the visits by subject gives that patient no row at all, so a plain grouping drops the patient instead of answering 0. Query optimizers call this the count bug, and it appears whenever a correlated aggregate becomes a join. The lowering joins each grouped result back to the base view with a left outer join, which gives the missing patient a null, and then `coalesce` supplies the answer CQL defines for an empty list: 0 for `Count` and `false` for `exists`. `Max` of an empty list is null in CQL, so a `Max` has no `coalesce`.

A relation also shows a null list and an empty list the same way, with no rows. The few operators that tell them apart, such as `is null` and `Coalesce`, read a per-subject condition beside the rows (`LANG-LIST-NULL-STATE`).

### Three-Valued Logic Differs from SQL's

Codd's selection is two-valued. SQL adds a third value, and CQL has three values too (`LANG-3VL`), but the two languages place the unknowns differently:

- **Membership:** In CQL, `null in { null }` is `true`, because `in` of a null is true when the list holds a null (CQL Reference, List Operators, In). In SQL, `NULL IN (NULL)` is null. The lowering writes membership, `distinct`, `except`, and `intersect` with null-safe equality (`<=>`).
- **Precision:** In CQL, `@2012 < @2012-05-01` is null, because a date known only to the year might fall on either side of May 1. A SQL timestamp has no precision, so the comparison is always true or false. The lowering holds each date's precision as data and compares at the precision both values have (`LANG-INTERVAL`).

Equivalence (`~`) is a third rule, total and never null. [language-semantics.md](language-semantics.md) has the rules for each type.

### A Resource Is a Tree

A FHIR Condition holds its codes as `code.coding`, an array of structs, inside a resource that has dozens of other nested elements. Codd's algebra requires first normal form, where every value is atomic, so storing a resource means one table per repeating element and a join for each path a measure reads. Normalizing a resource loses no query (see [What the Algebra Expresses at a Cost](#what-the-algebra-expresses-at-a-cost)), but it costs those tables and joins. The plan keeps each resource as one nested value and unnests only where a computation iterates. A value-set test reads the codings in place, `arrays_overlap(arrays_zip(code.coding.system, code.coding.code), <expansion>)`, which works like a semi-join against the expansion (`LANG-TERMINOLOGY`), without a row per coding.

### A Fold Is Not an Aggregate

The aggregates that grouping offers (`count`, `sum`, `min`, `max`) give the same answer in any row order, which lets the engine split a group across workers and combine the parts. A CQL `aggregate` clause is a left fold: each step reads the running value and the next element, in order (`LANG-QUERY-AGGREGATE`). A medication rollout (the fixture `AggregateRollout`) moves each supply interval to start after the one before it ends, so each interval's start depends on every interval before it. For lists of any length, no combination of selection, projection, join, and grouping expresses that dependence, because relational algebra has no iteration (it can't even compute a transitive closure). The lowering writes the fold as a recursive common table expression, a least fixpoint with one level per row of the longest list. A running sum is the exception, since addition gives the same total in any grouping of the rows, so it lowers as a `sum`.

Min and Max of Dates and DateTimes at mixed precision need a fold too. `@2012` and `@2012-05-01` have no order between them, so a set of such dates has no total order, and SQL's `max` assumes one. The lowering follows the reference engine's left fold over the values in order ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).

### Merging Intervals Without Windows Is Quadratic

`collapse` merges the intervals of a list that overlap or meet. An interval starts a new merged interval when its start falls after the successor of the latest end among the intervals that start before it. The algebra can state that, with the successor as a scalar function, as a comparison of each interval with every interval that starts before it, but the work grows with the square of a subject's intervals. The lowering solves it as gaps and islands instead (`EVAL-COLLAPSE-ISLANDS`). It orders each subject's intervals by start, keeps a running `max` of the ends, and uses `lag` to read that running end at the row before. A row starts an island when its start falls after the successor of that end. A running `sum` of the island starts numbers the islands, and a grouping by island number gives each merged interval its least start and greatest end.

## Spark SQL Features Used During Lowering

The extensions above define what the plan computes. Each one also needs a SQL form that the engine plans as relational operators, not as a call it can't see into. The lowering relies on these Spark SQL features:

- **Nested Types as Columns:** `STRUCT`, `ARRAY`, and `MAP` are ordinary column types. A resource stays one struct from the bound view to the define that reads it, and Catalyst prunes nested columns, so a define that reads `code.coding` scans only those leaves and not the whole resource ([data-shapes.md](../../docs/decisions/data-shapes.md)).
- **Generators with Positions:** `LATERAL VIEW posexplode` unnests an array with each element's position, which becomes the new `__ordinal`. A filter also projects its predicate as a column and reads it through `LATERAL VIEW explode(array(__pred))`, because Spark does not push a filter on a generated column down through the projections beneath it, so the predicate keeps its own size.
- **Arg-Min and Arg-Max:** `min_by(__val, __ordinal)` is `First`, and `max_by(__val, __ordinal)` is `Last`, each in one `GROUP BY` with no self-join. `Distinct` keeps the first of equal values the same way.
- **Struct Ordering:** Spark compares and orders structs field by field, so a struct whose first field is a sort key orders by that key. `collect_list` doesn't guarantee an order, so a list that nests back into an array is collected as `named_struct('o', __ordinal, 'v', __val)` and sorted with `sort_array`. `collapse` keeps the latest end as `max(named_struct('at', <instant>, 'v', <end>))`, which picks by instant and keeps the end's own precision.
- **Window Functions:** `row_number`, `lag`, and running `max` and `sum` number the rows after a sort, a union, or a product, and they solve `collapse`.
- **Recursive Common Table Expressions:** A fold is `WITH RECURSIVE` with `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL`, so neither the recursion level nor a row limit stops a run because one patient has a long list.
- **Wall-Clock Timestamps:** A CQL Date or DateTime is `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (`EXEC-CANON-TYPE`). `TIMESTAMP_NTZ` holds a wall-clock time that the session time zone never shifts, so the value's own offset (`off`) and precision (`p`) sit beside it as data.
- **ANSI Mode and the `try_` Functions:** Under ANSI mode, an overflow or a failed cast raises an error instead of returning a wrong value (`EMIT-SQL-ANSI-MODE`). `try_cast` and `try_element_at` give null where CQL defines a per-row null (`LANG-RUNTIME-COND`), and `raise_error` fails the run where CQL requires a failure, such as a value set with several versions and none pinned (`LANG-VALUESET-VERSION`). Together they let the lowering pick, operator by operator, between a null for one patient and a failed run.
- **Session Temporary Tables:** Spark inlines a common table expression at each read, so a value that several statements read would be computed once per read. `CREATE OR REPLACE TEMPORARY TABLE` stores it once for the session, which is where stored defines and cuts are written (`ARCH-STMT-CUT`, `DATA-MATERIALIZE-STORAGE`).

## What Relational Algebra Can't Describe

Two limits are easy to confuse. Some constructs compute something that no expression in Codd's algebra computes, however long the expression. Others the algebra can express, but only with a join that compares each row with every other row of its subject, or only after the data changes shape. The first kind is why the plan extends the algebra, and the second is why the SQL uses Spark's forms instead of the algebra's.

Both follow from five properties of the original algebra:

- **No New Values:** Every value in a result appears in the input or as a constant in the query. A selection keeps rows, a projection keeps columns, and a join pairs rows, but no operator computes a new value.
- **No Row Order:** A relation is a set, so no operator can depend on which row comes first. Values can still be compared with `<`.
- **Flat Values:** Every value is atomic (first normal form).
- **Total Operators:** Every query returns a relation, never an error, and the original algebra has no null.
- **Fixed Depth:** The query fixes how many times each operator applies, so the data can't change how many steps the evaluation takes.

### What the Algebra Can't Compute

- **New Numbers:** `count`, `sum`, `avg`, `var_samp`, `var_pop`, `count_if`, `row_number`, and a running `sum` each compute a number from several rows, which the first property rules out. The limit goes deeper than the output. Codd's algebra has the same expressive power as first-order logic, and first-order logic can't tell a relation with an even number of rows from one with an odd number. No expression in the algebra can decide whether a patient has an even number of encounters, so none can count them. A fixed threshold is different: `Count("Visits In Period") >= 2` is a self-join on two visits with different ids, so "at least two visits" fits the algebra, but the count itself doesn't. Median and Mode need counting too. Grouping (γ) therefore has to be a new operator rather than a shorthand for the old ones, and Klug gave the extended algebra its formal definition (see References).
- **Numbering:** `row_number()` counts the rows before each row, so it is a new number as well. With ties in the order, it isn't even a function of its input, because two runs can number the tied rows differently. The lowering ends every order with a key that breaks ties (the input ordinal, the union branch, or the resource id, since the data holds one resource of a type per id), so the same input gives the same numbering (`CORE-DETERMINISM`).
- **Iteration:** A recursive common table expression repeats its step until the step returns no rows, so the data decides how many steps run. Relational algebra can't express that (it can't compute a transitive closure), and a CQL `aggregate` clause over lists of any length needs it ([A Fold Is Not an Aggregate](#a-fold-is-not-an-aggregate)). The same fold inside one row is Spark's `aggregate(array, start, (acc, x) -> step)`, which the lowering uses for Min and Max of Dates and DateTimes at mixed precision and for `Product` ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).
- **Nulls and Errors:** Three-valued logic came after the original algebra, as an extension, so every null rule in the SQL (`coalesce`, `CASE`, and null-safe equality with `<=>`) sits outside it. So do errors. `raise_error` and the ANSI checks on overflow and casts let a query fail instead of returning a relation, and `try_cast` and `try_element_at` turn a possible failure back into a null. The lowering chooses between the two for each operator: a null for one patient where CQL defines one, and a failed run where CQL requires one (`LANG-RUNTIME-COND`).

### What the Algebra Expresses at a Cost

- **Min, Max, Any, and All:** These return a value that is already in the input, so they fit. The maximum is the value with no larger value beside it, an anti-join on `<`, and `bool_or` is an `exists`. Spark's `max` and `bool_or` read each row once, whereas the anti-join compares each row with every other row of its subject.
- **Arg-Min, Arg-Max, `lag`, and a Running `max`:** Once ordinals exist, these fit the same way. The first row is the row with no smaller ordinal in its subject, the row before is the row with the greatest smaller ordinal, and a running maximum is the maximum over the rows with smaller ordinals. Each is a join on `<` that grows with the square of a subject's rows, whereas `min_by`, `max_by`, `lag`, and a window `max` read the rows in order once.
- **Merging Intervals:** `collapse` fits too, given the successor function that decides when two intervals meet ([Merging Intervals Without Windows Is Quadratic](#merging-intervals-without-windows-is-quadratic)).
- **Nested Values:** A query that reads flat tables and returns a flat result gains no expressive power from nested values (see Wong in References). A resource could be normalized into one table per repeating element, and every query would still be expressible. The cost is those tables and a join for each path a measure reads. The lowering unnests only where a computation iterates, and `arrays_zip`, `arrays_overlap`, `array_contains`, and `element_at` compute inside one row, so the value-set test `arrays_overlap(arrays_zip(code.coding.system, code.coding.code), <expansion>)` is a semi-join that never leaves its row ([A Resource Is a Tree](#a-resource-is-a-tree)).

### Outside the Algebra's Scope

A projection can compute `f(row)`, and the algebra leaves the meaning of `f` to the values it works on. No query algebra defines date arithmetic, so this is a matter of scope and not a flaw in this one, but it means the algebra accounts only for how rows flow. What `timestampadd` gives at the end of a month, how `try_element_at` over the UCUM factor map scales milligrams to grams, and what `make_interval` does with a calendar unit read from the data are all outside it. The mistakes that change a rate without raising an error (with nulls, dates, and units) happen in these functions. [language-semantics.md](language-semantics.md) gives the meaning of each operator, and the differential against the reference engine checks it ([conformance.md](conformance.md)).

## References

- **Relational Algebra:** E. F. Codd, "A Relational Model of Data for Large Shared Data Banks," *Communications of the ACM* 13, no. 6 (1970).
- **Relational Completeness:** E. F. Codd, "Relational Completeness of Data Base Sublanguages," in *Data Base Systems*, ed. R. Rustin (Prentice Hall, 1972).
- **Nulls:** E. F. Codd, "Extending the Database Relational Model to Capture More Meaning," *ACM Transactions on Database Systems* 4, no. 4 (1979).
- **Aggregates in the Algebra:** A. Klug, "Equivalence of Relational Algebra and Relational Calculus Query Languages Having Aggregate Functions," *Journal of the ACM* 29, no. 3 (1982).
- **Limits of First-Order Logic:** L. Libkin, *Elements of Finite Model Theory* (Springer, 2004).
- **No Recursion in the Algebra:** A. V. Aho and J. D. Ullman, "Universality of Data Retrieval Languages," *POPL* (1979).
- **The Count Bug:** W. Kiessling, "On Semantic Reefs and Efficient Processing of Correlation Queries with Aggregates," *VLDB* (1985).
- **Nested Collections:** P. Buneman, S. Naqvi, V. Tannen, and L. Wong, "Principles of Programming with Complex Objects and Collection Types," *Theoretical Computer Science* 149, no. 1 (1995).
- **Loop Lifting:** T. Grust, S. Sakr, and J. Teubner, "XQuery on SQL Hosts," *VLDB* (2004).
- **Nested Values Add No Power:** L. Wong, "Normal Forms and Conservative Extension Properties for Query Languages over Collection Types," *Journal of Computer and System Sciences* 52, no. 3 (1996).
- **Removing Dependent Joins:** T. Neumann and A. Kemper, "Unnesting Arbitrary Queries," *BTW* (2015).
