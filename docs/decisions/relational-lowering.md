# Relational Lowering

This record says why the compiler lowers CQL to relations instead of arrays. The requirements are in the [compiler registry](../../compiler/docs/requirements.md), and the design of the compiler stages is in [compiler-internals.md](../../compiler/docs/compiler-internals.md). The decision ID is `DEC-RELATIONAL-LOWERING`.

## Why Not Arrays

An array lowering writes each list operation as a lambda, a higher-order function, or a call to a catalog or SQL user-defined function. Spark's analyzer and optimizer cost grows with each level of nesting, and an opaque call hides the shape of the query from them. Each UDF call also adds a session start.

Statement count, not statement size, decides the cost. Every stored statement costs about the same fixed overhead on the warehouse, so a smaller largest statement does not make a run faster. The count of stored statements does.

## What the Relational Lowering Emits

The relational lowering emits no lambda, no higher-order function, and no catalog or SQL UDF. Two exceptions remain:

- **Min and Max of Dates or DateTimes:** When the precision can vary, the comparison is uncertain, so the values have no total order. The lowering uses CQF's left fold, one `aggregate` whose lambda reads only the running value and the next one. The lambda is a leaf over two scalars, so it adds no nesting.
- **Product:** Spark SQL has no exact product aggregate, and a product computed from logarithms in DOUBLE loses the last digits of a wide product. The lowering uses a left fold from the operand's own type. A Decimal item is held as `DECIMAL(17,8)`, and an item of 10^9 or more raises an error before that cast.

A list that a computation iterates is a relation, keyed by its parent's key and an ordinal. A list that is only passed along stays an array. Dates and date-times are typed once, where a relation is read.

Statements are cut where the plan changes grain, or where a node has readers in two statements. They are never cut by size. A statement is also cut when its analyzer depth would pass 16 iterations, because Spark analyses N nested levels in about N + 3 iterations against a bound of 25. The depth is the hard limit, so the cut follows depth and not node count. Each cut is its own recipe on the pipeline cut, `compilePipeline` (`ARCH-STMT-CUT`, `EMIT-SQL-CUT-RECIPE`).

## Decisions and Their Reasons

| Topic | Decision | Reason |
|---|---|---|
| Aggregates | A running sum is a sum. Any other fold to one value is a recursive CTE over the key and ordinal, with no row or level limit. Any other aggregate fails the compile. | A fold's answer depends on every step before it, so no join, aggregate, or window form expresses it. A row or level limit would fail a run for every subject because of one subject's data. |
| Null elements | A `singleton from` over several elements, and a `Message` with severity `Error`, yield null with a per-row runtime-condition flag. This is a declared deviation from CQF, which raises. | One statement computes every subject at once. A raised error would fail the run for all of them. A null plus a flag keeps the other subjects' results and still shows the condition. |
| Recipes | Each cut is a recipe of its own on the pipeline cut, and a reader's recipe reads it as a declared read. | Every stored statement costs about the same on the warehouse, whatever its form, so the cut count decides the cost. |
| `materialize.mode` | Chooses only which define results are published as tables. Cuts follow `ARCH-STMT-CUT` under every mode. | A publishing choice must not remove the cuts that keep each statement inside the analyzer bound and the time limit. |
| Rule tiers | Correctness and feasibility gate a change (`ARCH-FEASIBILITY-REPRO`). Counts, bytes, statements stored twice, and the reference-SQL budget are reports (`ARCH-OPTIMIZATION-OPTIONAL`). | A smaller plan alone is not a reason for a rule. A count is a number to read, and a hard limit is the gate. |
| Binder names | Binder names are resolved, so a binder never captures a caller's alias (`ARCH-RESOLVED-NAMES`). | A binder that captured an alias gave a wrong answer, and the fixture that showed it had no other cause. |
| Time limits | Five minutes for each statement's analysis and planning, and for each run (`CONF-RUN-TIME-LIMIT`). A limit hit is a result. | A check that runs after a statement returns cannot stop a hung statement. The limit cancels it, and it is never raised to get a pass (`CONF-PERF-STATEMENT-LIMIT`). |
| `describe` wire name | The name "carrier encoding" stays. | It is a wire contract with clients, and a rename would change the protocol without changing its meaning. |

## Rejected Alternatives

| Alternative | Why it was rejected |
|---|---|
| UDFs as a sharing device | A Unity Catalog Scala function is refused inside a lambda and in some join conditions. A plan of opaque calls grows quickly with nesting, and each session pays a cold start. |
| SQL UDFs | Spark inlines them, so they do not shrink the plan. |
| Raising `spark.sql.analyzer.maxIterations` | It moves the limit and keeps the growth. Predicates over shared values are the shape that grows fastest. |
| Cuts by size or node count | They hide the shape that grows, and they depend on thresholds. |
| One `WITH` query folding the cuts together | Spark inlines common table expressions, so the cuts do nothing. |
| Two lowerings side by side | CONTRIBUTING.md allows one implementation path per feature. |

## Current State

- `RelationalLowering.lower` is the one SQL lowering every caller uses. The array lowering, its carriers, the SQL sharing pass, the retrieve barriers, and the UDF catalog are removed.
- A request that sends the `lowering` setting, or another setting only the array lowering read, is refused, naming the setting (`SVC-PROTOCOL`).
- The lowering fails the compile on a construct it does not plan yet, with `UnsupportedNode`.
- A retrieve's folded date range stays on its scan, so the request carries the window and the relation is coarse-filtered by its `min_date` and `max_date` (`BIND-PREFILTER`). The plan applies the exact date test above the scan.
