# Compiler Internals

The compiler takes one CQL library and writes one Spark SQL script. The script has one statement per define, plus a statement for each cut the planner makes inside a define. This page follows a define through the passes that produce its statement. [The CQL to SQL guide](cql-to-sql-guide.md) shows the SQL for one library, and [language-semantics.md](language-semantics.md) says what each CQL construct means.

The compiler reuses the cqframework translator and the ELM model, so CQL is the input and ELM is a build artifact that is never committed. The Java CQF engine supplies the ground truth for the tests. The compiler rewrites operator execution as set-at-a-time SQL, and it does not expand value sets. Expansions are read from a table (`DATA-TERMINOLOGY-ADAPTER`).

## One Define at a Time

Each define is evaluated across every subject at once (`ARCH-SET-EVAL`). A subject is a row of the context resource, keyed by `__subject_id`. `Patient` groups subjects by resource id. A `Practitioner` context isn't supported, because the data contract gives a Practitioner row no subject key. `Population` and `Unfiltered` have no per-subject grouping, so the whole population becomes one synthetic subject. The engine walks the define graph once and lowers each define over all subjects. It never walks the ELM tree once per patient.

Each define keeps its natural grain (`ARCH-GRAIN`). A scalar is one value per subject. A list of resources is one row per element, keyed by `__subject_id` and `__ordinal`, instead of one array per subject. A consumer at the same grain then filters and projects the rows rather than joining and exploding them.

## The Passes

The pipeline runs in order: Load, Resolve, Normalize, Optimize, Lower, and Schedule. Only Load (ELM to IR) and Lower (IR to SQL) cross a representation. Every other pass rewrites the IR in place. The IR is a sealed ADT that mirrors the ELM node set (`ir/Ir.scala`). A rule names only the cases it rewrites, and each batch of rules runs to a fixpoint under an iteration cap (`rules.RuleExecutor`).

| Stage | Rule | What It Does |
|---|---|---|
| Load | `ARCH-TYPE-DIRECTED-LOWER` | Lifts ELM into the IR and keeps the translator's type on each expression |
| Resolve | `LANG-FUNCTION` | Builds the define graph and rejects reference cycles (`DefineGraph.assertAcyclic`) |
| Normalize | `CONF-MEASURE-LINK` | Flattens the dependency closure into one library and drops unreachable defines (`LibraryLinker`) |
| Normalize | `LANG-FUNCTION` | Inlines each call with its arguments bound. An overload resolves by the ELM call's operand types (`FunctionInliner`) |
| Normalize | `LANG-QUERY-LET` | Collapses a correlated query over one source into its body (`LetQueryInliner`) |
| Normalize | `LANG-PARAMETER` | Substitutes the default or the caller's override at the parameter's declared precision (`ParameterResolver`) |
| Normalize | `LANG-TERMINOLOGY` | Resolves codes and concepts to literals (`ConceptResolver`) |
| Normalize | `LANG-INTERVAL-PRECISION` | Turns a point `in` a container at a named precision into a unit interval test (`PrecisionInResolver`) |
| Normalize | `LANG-INTERVAL-UNCERTAINTY` | Gives each uncertain duration or age its low and high ends (`UncertaintyResolver`) |
| Normalize | `DATA-MODEL-SCHEMA` | Reads a model element that an extension backs, such as `Patient.race`, from the `value[x]` slot for its type (`ExtensionValueResolver`) |
| Normalize | `BUILD-CLIENT-OBSERVATION` | Before Normalize, gives a measure observation target that names a function a define of that name (`MeasureObservation`) |
| Normalize | `ARCH-RESOLVED-NAMES` | Gives every query binder a name unique within its define (`BinderNames`) |
| Normalize | `ARCH-TYPE-ATTR` | Computes each node's type on demand, so a rewrite cannot leave it stale (`TypeEncoding`) |
| Optimize | `ARCH-PUSHDOWN` | Moves value-set, date, and Period predicates onto the retrieve they narrow (`TerminologyPushdown`, `DateRangePushdown`, `PeriodRangePushdown`) |
| Lower | `ARCH-PLAN-DAG` | Plans each IR node once, as values, relations, and reductions (`plan/Planner.scala`) |
| Lower | `LANG-TERMINOLOGY` | Writes `in ValueSet(...)` as a semi-join against the value-set table, and compares a System.Code field by field |
| Lower | `LANG-LIST` | Writes `in` and `contains` on a list as an `exists` over it |
| Lower | `LANG-QUERY` | Projects columns from a one-row source with no scan or join, and returns null for a query over a null value |
| Lower | `LANG-QUERY-AGGREGATE` | Writes a running sum as a sum. Any other fold to one value is a recursive common table expression, stored as a statement |
| Lower | `LANG-INTERVAL` | Compares dates and times at the precision both have, and gives null when they are equal there but differ in precision |
| Lower | `EVAL-COLLAPSE-ISLANDS` | Merges intervals as gaps and islands. `collapse` lowers only for `per 1 <unit>` over DateTime lists and `per 1 day` over Date lists. `expand` lowers only for Date intervals with `per 1 day` and Integer intervals with `per 1`. Every other `per` is refused |
| Lower | `LANG-QUANTITY` | Converts known units by the UCUM table, and scales a unit known per row by a map lookup |
| Lower | `LANG-DATETIME-COMPONENT` | Reads `year from` and similar components from the ISO text, and gives null when the text is shorter than the component |
| Lower | `EMIT-SQL-CORRELATED-JOIN` | Writes correlated relations as joins, with no correlated subquery and no lambda (`plan/PlanEmit.scala`) |
| Lower | `ARCH-COND-UNION` | Lowers a list-valued `if` or `case` as `UNION ALL` of filtered branches. A scalar one becomes `CASE` |
| Lower | `LANG-CHOICE-MODEL` | Tests and reads a FHIR choice element through its typed slot |
| Lower | `EXEC-CANON-TYPE` | Holds a Date or DateTime as `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` |
| Schedule | `CORE-DETERMINISM` | Sorts the define graph in a stable order, with ties broken by name (`passes/Schedule.scala`) |
| Schedule | `DATA-MATERIALIZE` | Picks which defines become stored barriers and which stay views |

Pushdown only has to produce a superset. The precise filters stay downstream, so a pushed predicate may keep rows that a later filter drops. The whole-measure differential runs the optimized path against the Java reference, which catches a pushdown that drops a row it should keep (`CONF-GATE-MEASURE`).

Two properties hold at every stage. A node that several paths reach is handled once (`ARCH-IR`), so the compile is linear in the graph even when the tree it stands for is exponentially larger. A construct the compiler cannot plan fails the compile and names its define (`CORE-NO-SILENT-MISLOWER`). The compiler never emits SQL that might give a wrong answer.

## A Define Through the Passes

Take a library with a function `Double(n)` that returns `n * 2`, a parameter `Threshold` with default `3`, and a define `Score` that equals `Double(2) + Threshold`. Load lifts `Score` into an `Add` node whose operands are a `FunctionRef` and a `ParameterRef`. Normalize inlines the call, so the first operand becomes `Multiply(2, 2)`. It then replaces the parameter reference with its default, so `Score` becomes `Add(Multiply(2, 2), 3)`. Lower sees only arithmetic. It writes `Score` as one column of one statement over the base view, one value per subject.

The inlining happens before parameter binding, so a parameter read inside an inlined body is bound too.

## Binder Names

Normalize gives every query binder a name unique within its define. A binder is a source alias, a `let`, a related source, or an `aggregate` accumulator (`ARCH-RESOLVED-NAMES`). A define's binders are named first, outermost first. A later binder that reuses a name, and each binder of an inlined function body, takes `<name>_<k>`, so a name identifies its binder everywhere in the define. Two equal queries in one scope, and the bodies of two calls of one function with equal arguments, take equal names, because each pair is one value. The `ResolvedNames` verifier checks the rule after Normalize. Each bare sort-key identifier is bound to its query's alias before any binder is named, so equal expressions read equal values.

## The Relational Lowering

The compiler has one lowering, the relational lowering. It lowers each define through a logical plan (`ARCH-PLAN-DAG`). [relational-algebra.md](relational-algebra.md) explains which algebra that plan uses and why relational algebra alone can't express CQL.

The relational structure of a define, such as `FROM`, `JOIN`, `WHERE`, `GROUP BY`, and `EXISTS`, does the data access, and the CQL scalar semantics do the calculations: three-valued logic, precision-aware temporals, intervals, and quantities. Calculation results flow back into the relational operators, so pushdown still works over them.

The plan has three kinds of value. A scalar is one value per subject. A relation (`Rel`) is rows of `(__subject_id, __ordinal, __val)`, which is what a list is while the compiler computes over it. A reduction (`Reduce`), such as `exists`, `Count`, `First`, or `in`, turns a relation into a scalar. Each plan node is an immutable value, so two equal nodes are one node. A value that several statements read is written once.

`plan/PlanEmit.scala` writes the SQL from the finished plan. The base view comes first, and then each define is a view with its value in `__val`. A statement computes its values over one input, either the base view or a relation's rows. It joins flat on the subject to each define value and each reduction that it reads. A reduction groups its relation by subject and joins the result back to the base view. A subject with no rows gets the reduction's empty answer.

A correlated relation, one that reads an enclosing query's row, is planned per row of that query. The enclosing row's ordinal and value travel as key columns, so the reduction becomes a join and a `GROUP BY`. No correlated subquery and no lambda appear in the SQL (`EMIT-SQL-CORRELATED-JOIN`).

### Cuts

A cut stores part of a define as a statement of its own, which the rest of the define reads by name (`ARCH-STMT-CUT`). The planner cuts where the plan changes key a second time, and never by size or node count. Each cut is named by the define that first reads it, its kind, and the hash of its SQL, and it holds the common table expressions it reads, so it stands alone. A cut exists because a reproduction failed a hard limit without it. The planner makes five kinds:

- **Reduction Cuts (`_red_`):** A correlated reduction inside a frame that an enclosing row already keys. Its column is named `__red`. Without the cut, each nested reduction re-reads its enclosing input, and the analyzer depth grows with every level.
- **Input Cuts (`_in_`):** The frame input that a cut reads as a common table expression. Without the cut, the input is written in two statements and computed twice.
- **Let-Chain Cuts (`_let_`):** Two or more levels in a row that each read a column below more than once, under a `GROUP BY`, a `DISTINCT`, or a per-subject collect. A SQL warehouse that plans the aggregate over the inlined chain copies each level once per read, and its planning time grows with the depth (`CONF-GATE-WAREHOUSE-PLAN`).
- **Depth Cuts (`_deep_`):** A frame whose next level would take its relation past 16 analyzer iterations. Spark analyzes N nested levels in about N + 3 iterations, and the bound is 25. The depth estimate weighs 1 per nested `SELECT`, 2 per `explode` or `posexplode`, and 3 per other generator (`CONF-GATE-GROWTH`).
- **Fold Cuts (`_fold_`):** The input of an aggregate clause's recursive fold, with its rows numbered from 1 in order. Each step of the recursion reads it, so it is stored once.

A cut costs a stored statement, and the reader then scans stored rows rather than re-analyzing the query. Two details keep the cut from being undone by Spark. A filter reads its predicate as the one value a generator gives (`LATERAL VIEW explode(array(p))`), so Spark does not push the filter down through the projections that make the values it reads. Inside one statement, a `return` over a `where` of the same binder is one frame, so a value that both read is one column. No optimizer hint or barrier stands in for a cut.

### Feasibility and Optimization

Every rule of the relational lowering belongs to one of three tiers. The answer must match the CQL Reference. The plan must stay inside a hard limit, which means the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement size a warehouse accepts, and a warehouse planning time that grows with depth. Or the rewrite must only make the plan smaller or faster. A feasibility rule enters the base lowering only with a reproduction that fails a hard limit without it (`ARCH-FEASIBILITY-REPRO`). An optimization is optional, and `Config.Optimization` lists the five that a run applies (`ARCH-OPTIMIZATION-OPTIONAL`):

- `ARCH-OPT-ARRAY-REDUCTION`, for an `exists`, `Count`, or `First` over an array the row holds
- `ARCH-OPT-LIFT-READ-BINDERS`, for a nested reduction whose lift keeps enclosing binders it does not read
- `ARCH-OPT-EQUAL-CUTS`, for two cuts with equal SQL
- `ARCH-OPT-EQUAL-DEFINES`, for a define or cut equal to an earlier stored relation
- `ARCH-OPT-SHARED-FIELD`, for a field of a computed value that two readers share

`NoOptimizationsDifferentialSpec` runs the differential with the list empty, so each optimization is shown to change no answer (`CONF-GATE-NO-OPTIMIZATIONS`).

The relational lowering writes each construct one plain way, as a person writes SQL. A common table expression read several times is fine, and so are joins and `GROUP BY`.

## What the SQL Calls

The compiler's SQL calls no user-defined function and writes no lambda. Its one exception is the fold that takes the minimum or maximum of Dates or DateTimes, over the values in order, since each value's precision can differ (`EMIT-SQL-RELATIONAL`). Every other list operation is a join, an aggregate, a window, a generator, or a native array function. The one form that remains is a recursive common table expression, for an aggregate clause that is not a running sum. Its statement sets `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL`, so neither the recursion level nor the row limit stops a run (`EMIT-SQL-RELATIONAL`, `LANG-QUERY-AGGREGATE`). A FHIR `Age` stores its unit in the data, so the unit is a column rather than a compile-time constant. The lowering reads that unit per row, with `make_interval` over a `CASE` on the calendar units (`plan/TemporalForms.scala`).

The compiler does not evaluate per patient inside `mapPartitions`, and it does not use SQL-body functions for hard semantics, because Catalyst inlines them.

## Checks Between Passes

Verifier checkpoints run between passes when `verifiers.enabled` is `true`, which is the default (`CONF-VERIFIER`). `WellFormedLibrary` and `OnlyKernelNodes` run after Load, and `OnlyKernelNodes` runs in every build, so no unmodeled ELM node reaches Normalize. `DefineGraph.assertAcyclic` runs in Resolve. `WellTyped` and `ResolvedNames` run after Normalize. A failure stops the compile at the pass that caused it. Load keeps each expression's translator result type (the ELM `resultTypeSpecifier`, else its `resultTypeName`) beside its fields. A rebuild keeps that type, and a node that a pass builds has none. `TypeAgreementSpec` compares the IR's typer with the translator's type at every node of the corpus, after it reads a FHIR primitive as its value's type and a choice of equal members as that member. A position where either side is `Any`, or where the translator names a FHIR type outside the compiler's model, is not compared. Any other difference fails the test (`ARCH-TYPE-DIRECTED-LOWER`). A compile-time failure fails the whole measure. A CQL-defined run-time condition, such as `singleton from` over several elements, becomes a per-row null, as the CQL specification says, and it does not fail the batch.

## Environment and Purity

State flows down the tree as an immutable `Env` (`env/Env.scala`, `ARCH-ENV`), which holds the scope chain, the context, the parameter bindings, and the `Config` (`TECH-CONFIG`). The `Config` is resolved once from the request's overrides, so nothing reads mutable session state. The keys are in [configuration.md](configuration.md).

Lowering performs no Spark action, no I/O, and no shared mutation (`ARCH-PURITY`). Schema comes from types and the static FHIR R4 model, never from a running session (`ARCH-NO-RUNTIME-SCHEMA`). The compiler needs no `SparkSession`, so its output can be read and reviewed before it runs. The build enforces the boundary. `./gradlew checkNeutrality` fails if a Databricks artifact reaches `compiler/core`.

Hash-map order, the wall clock, and shuffle order never affect the output. Lists keep their order through `__ordinal`, so the same ELM, data, and compiler version give the same script (`TECH-DETERMINISM`).

## Known Trade-Offs

- **Wide Rows:** A patient with very many resources is one large row.
- **Struct Comparison:** Struct equality and ordering need canonical units and canonical code order (`EXEC-CANON-TYPE`).
- **Join Choice:** Choosing between a semi-join and a nested loop needs a cardinality signal, and the compiler has none.

## Extension Points

- **New data model:** a new retrieve binding and model binding (`ARCH-SEAMS`, [data-contract.md](data-contract.md)).
- **New terminology source:** a new value-set table. The compiler does not change.
- **New optimization:** a rule in a batch, plus a `Config.Optimization` entry and a test that shows it changes no answer.
- **New operator:** an IR node, its lowering, and a conformance test (`compiler/conformance/src/test/resources/cql/operators/`).

Spark SQL is the only lowering target (`ARCH-EXECUTE-NOT-TRANSPILE`).
