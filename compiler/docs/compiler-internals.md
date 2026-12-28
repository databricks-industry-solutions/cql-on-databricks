# Compiler Internals

The compiler takes CQL input and produces Spark SQL output. The output script has one statement per define, plus a statement for each [cut](#cuts) the planner makes inside a define. This page follows a define through the stages that produce its statement. [The CQL to SQL guide](cql-to-sql-guide.md) shows the SQL for one library, and [language-semantics.md](language-semantics.md) explains what each CQL construct means.

The compiler reuses the cqframework translator and its model of ELM (Expression Logical Model, the machine-readable form of CQL), so CQL is the input, and ELM is a build artifact that is never committed. What the compiler replaces is operator execution, which it writes as set-at-a-time SQL. It reads value-set expansions from a table and never expands a value set itself (`DATA-TERMINOLOGY-ADAPTER`). The Java CQF engine supplies the ground truth for the tests.

## Every Subject at Once

Each define is evaluated across every subject at once (`ARCH-SET-EVAL`). A subject is a row of the context resource, identified by its subject ID. Each retrieve reads the relation that the compile request binds to it: a table, a view, a volume folder, or a DataFrame ([Relations and the Retrieve Request](data-contract.md#relations-and-the-retrieve-request)). In the `Patient` context, the subject ID is the patient's ID, which comes from that relation as [The Contract](data-contract.md#the-contract) describes. `Population` and `Unfiltered` have no per-subject grouping, so the whole population is evaluated as one subject. A `Practitioner` context compiles, but the data contract gives a Practitioner row no subject ID, so the context doesn't group by practitioner. The compiler walks the define graph once and lowers each define over all subjects, never walking the ELM tree once per patient.

Each define keeps its natural grain (`ARCH-GRAIN`). A scalar is one value per subject. A list of resources is one row per element, keyed by subject ID and ordinal (the element's position in its subject's list), instead of one array per subject. A consumer at the same grain then filters and projects the rows rather than joining and exploding them. The data contract gives the physical columns for the subject ID, the ordinal, and each define's value under [Physical Values](data-contract.md#physical-values).

## The Stages

The pipeline runs five compiler stages, Load, Resolve, Normalize, Optimize, and Lower, in that order (`passes/Pipeline.scala`). Only Load (ELM to IR) and Lower (IR to SQL) change the representation. Resolve checks the IR, and Normalize and Optimize rewrite it. A rule names only the cases it rewrites, and each batch of rules runs to a fixpoint under an iteration cap (`rules.RuleExecutor`). Each node's type is an attribute computed on demand (`TypeEncoding.typeOf`), so a rewrite can't leave it stale (`ARCH-TYPE-ATTR`).

In the diagram, each box is a form the library takes, and each arrow is a transition, made by the stages that turn one form into the next.

```mermaid
flowchart LR
  ELM["ELM"] -->|Load| IR["IR"]
  IR -->|"Resolve, Normalize, Optimize"| NORMALIZED["Normalized IR"]
  NORMALIZED -->|Plan| PLAN["Logical plan"]
  PLAN -->|Emit| SQL["Spark SQL"]
```

The boxes are the forms:

- **ELM:** The Expression Logical Model, the machine-readable form of CQL that the HL7 CQL specification defines. The cqframework translator writes it as JSON, and it is the compiler's input.
- **IR:** The intermediate representation, the compiler's own tree of the library. It is a sealed ADT that mirrors the ELM node set (`ir/Ir.scala`), and each node keeps the type the translator gave it.
- **Normalized IR:** The IR after Resolve, Normalize, and Optimize. It means what the IR meant, with function calls inlined, parameters substituted, codes and concepts resolved, binders given unique names, and predicates pushed onto the retrieves they narrow.
- **Logical Plan:** Each define as values, relations, and reductions over subjects, with each IR node planned once (`ARCH-PLAN-DAG`). [relational-algebra.md](relational-algebra.md) explains the algebra it uses.
- **Spark SQL:** The script the caller runs, with its metadata. It has the base view, then one statement for each cut and each define, and each statement comes after the statements it reads.

The arrows are the transitions:

- **Load:** Lifts the ELM into the IR and keeps the translator's type on each expression.
- **Resolve:** A check first rejects any ELM node the IR doesn't model, in every build. Resolve then rejects reference cycles among defines and functions.
- **Normalize:** Rewrites the IR without changing its meaning. It inlines function calls, substitutes parameters, resolves codes and concepts, and gives each query binder a unique name. When verifiers are on, checks after Normalize confirm that every node is well typed and every binder name is unique.
- **Optimize:** Moves value-set, date, and Period predicates onto the retrieves they narrow, so a retrieve reads fewer rows. A pushed predicate keeps a superset of the rows, and the precise filter still runs later.
- **Plan:** The first half of Lower. It checks each path the CQL reads against the shape of the bound data, orders the defines so each follows the defines it reads, and plans each IR node once as a value, a relation, or a reduction. A construct the planner doesn't plan fails the compile.
- **Emit:** The second half of Lower. It writes the SQL from the finished plan: the base view, the cuts each define needs, and each define as a view or a stored relation, as the materialization policy chooses.

Two steps fall outside the diagram. Before Load, the cqframework `cql-to-elm` translator turns the CQL into ELM, in process (`TECH-ELM-INPUT`), and CQL with translation errors fails there. Between Load and Resolve, the compile service turns each measure observation that targets a function into a define of that name, then merges the library's dependencies into one library and drops what no target reads.

The table lists the rules in each stage.

| Stage | Requirement | What It Does |
|---|---|---|
| Load | `ARCH-TYPE-DIRECTED-LOWER` | Lifts ELM into the IR and keeps the translator's type on each expression |
| Service | `BUILD-CLIENT-OBSERVATION` | Turns each measure observation target that names a function into a define of that name (`MeasureObservation`) |
| Service | `CONF-MEASURE-LINK` | Flattens the dependency closure into one library and drops what no target reads (`LibraryLinker`) |
| Resolve | `LANG-FUNCTION` | Rejects reference cycles among defines and functions (`DefineGraph.assertAcyclic`) |
| Normalize | `LANG-QUERY-SORT` | Binds each bare sort-key identifier to its query's alias (`IdentifierRefResolver`) |
| Normalize | `ARCH-RESOLVED-NAMES` | Gives every query binder a name unique within its define (`BinderNames`) |
| Normalize | `LANG-FUNCTION` | Inlines each call with its arguments bound. An overload resolves by the ELM call's operand types (`FunctionInliner`) |
| Normalize | `LANG-PARAMETER` | Substitutes the caller's override or the default (`ParameterResolver`) |
| Normalize | `LANG-TERMINOLOGY` | Resolves codes and concepts to literals (`ConceptResolver`) |
| Normalize | `LANG-INTERVAL-PRECISION` | Turns a point `in` a container at a named precision into a unit interval test (`PrecisionInResolver`) |
| Normalize | `DATA-MODEL-SCHEMA` | Reads a model element that an extension backs, such as `Patient.race`, from the `value[x]` slot for its type (`ExtensionValueResolver`) |
| Normalize | `LANG-INTERVAL-UNCERTAINTY` | Gives each uncertain duration or age its low and high ends (`UncertaintyResolver`) |
| Normalize | `LANG-QUERY-LET` | Collapses a correlated query over one source into its body (`LetQueryInliner`) |
| Normalize | `LANG-QUERY` | Fuses a query whose source is a correlated filter query into one query (`CorrelatedSourceFusion`) |
| Normalize | `LANG-CHOICE` | Drops the choice cast on an argument that the function body tests or casts to a member (`ChoiceArgumentCast`) |
| Optimize | `ARCH-PUSHDOWN` | Moves value-set, date, and Period predicates onto the retrieve they narrow (`TerminologyPushdown`, `DateRangePushdown`, `PeriodRangePushdown`) |
| Lower | `CORE-DETERMINISM` | Orders the defines so each follows the defines it reads, with ties broken by name (`passes/Schedule.scala`) |
| Lower | `ARCH-PLAN-DAG` | Plans each IR node once, as values, relations, and reductions (`plan/Planner.scala`) |
| Lower | `LANG-TERMINOLOGY` | Writes `in ValueSet(...)` as a semi-join against the value-set table, and compares a System.Code field by field |
| Lower | `LANG-LIST` | Writes `in` and `contains` on a list as an `exists` over it |
| Lower | `LANG-QUERY` | Projects columns from a one-row source with no scan or join, and returns null for a query over a null value |
| Lower | `LANG-QUERY-AGGREGATE` | Writes a running sum as a sum. Any other fold to one value is a recursive common table expression, stored as a statement |
| Lower | `LANG-INTERVAL` | Compares dates and times at the precision both have, and gives null when they are equal there but differ in precision |
| Lower | `EVAL-COLLAPSE-ISLANDS` | Merges intervals as gaps and islands. `collapse` lowers Integer, Date, and DateTime intervals with no `per`, DateTime intervals `per 1` year, month, day, hour, minute, or second, and Date intervals `per 1 day`. `expand` lowers Integer intervals with no `per` or `per 1`, and Date intervals with no `per` or `per 1 day`. Every other `per` is refused |
| Lower | `LANG-QUANTITY` | Converts known units by the UCUM table, and scales a unit known per row by a map lookup |
| Lower | `LANG-DATETIME-COMPONENT` | Reads `year from` and similar components from the ISO text, and gives null when the text is shorter than the component |
| Lower | `EMIT-SQL-CORRELATED-JOIN` | Writes correlated relations as joins, with no correlated subquery and no lambda (`plan/PlanEmit.scala`) |
| Lower | `ARCH-COND-UNION` | Lowers a list-valued `if` or `case` as `UNION ALL` of filtered branches. A scalar one becomes `CASE` |
| Lower | `LANG-CHOICE-MODEL` | Tests and reads a FHIR choice element through its typed slot |
| Lower | `EXEC-CANON-TYPE` | Holds a Date or DateTime as `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` |
| Lower | `DATA-MATERIALIZE` | Picks which defines become stored barriers and which stay views (`SqlMaterialization`) |

A pushdown only has to keep a superset of the rows. The precise filters stay downstream, so a pushed predicate may keep rows that a later filter drops. The whole-measure differential runs the optimized path against the Java reference, which catches a pushdown that drops a row it should keep (`CONF-GATE-MEASURE`).

Two properties hold at every stage. A node that several paths reach is handled once (`ARCH-IR`), so the compile is linear in the graph even when the tree it stands for is exponentially larger. A construct the compiler cannot plan fails the compile and names its define (`CORE-NO-SILENT-MISLOWER`).

## A Define Through the Stages

Take a library with a function `Double(n)` that returns `n * 2`, a parameter `Threshold` with default `3`, and a define `Score` that equals `Double(2) + Threshold`. Load lifts `Score` into an `Add` node whose operands are a `FunctionRef` and a `ParameterRef`. Normalize inlines the call, so the first operand becomes `Multiply(2, 2)`. It then replaces the parameter reference with its default, so `Score` becomes `Add(Multiply(2, 2), 3)`. Lower sees only arithmetic. It writes `Score` as one column of one statement over the base view, one value per subject.

The inlining happens before parameter binding, so a parameter read inside an inlined body is bound too.

## Binder Names

Normalize gives every query binder a name unique within its define. A binder is a source alias, a `let`, a related source, or an `aggregate` accumulator (`ARCH-RESOLVED-NAMES`). A define's binders are named first, outermost first. A later binder that reuses a name, and each binder of an inlined function body, takes `<name>_<k>`, so a name identifies its binder everywhere in the define. Two equal queries in one scope, and the bodies of two calls of one function with equal arguments, take equal names, because each pair is one value. The `ResolvedNames` verifier checks the rule after Normalize. Each bare sort-key identifier is bound to its query's alias before any binder is named, so equal expressions read equal values.

## The Relational Lowering

The compiler has one lowering, the relational lowering. It lowers each define through a logical plan (`ARCH-PLAN-DAG`). [relational-algebra.md](relational-algebra.md) explains which algebra that plan uses and how it extends relational algebra.

The relational structure of a define, such as `FROM`, `JOIN`, `WHERE`, `GROUP BY`, and `EXISTS`, does the data access, and the CQL scalar semantics do the calculations: three-valued logic, precision-aware temporals, intervals, and quantities. Calculation results flow back into the relational operators, so pushdown still works over them.

The plan has three kinds of value. A scalar is one value per subject. A relation (`Rel`) is rows that each hold a subject ID, an ordinal, and a value, the form a list takes while the compiler computes over it. A reduction (`Reduce`), such as `exists`, `Count`, `First`, or `in`, turns a relation into a scalar. Each plan node is an immutable value, so two equal nodes are one node. A value that several statements read is written once.

`plan/PlanEmit.scala` writes the SQL from the finished plan. The base view comes first, and then each define is a view that holds its value. A statement computes its values over one input, either the base view or a relation's rows. It joins flat on the subject to each define value and each reduction that it reads. A reduction groups its relation by subject and joins the result back to the base view. A subject with no rows gets the reduction's empty answer.

A correlated relation, one that reads an enclosing query's row, is planned per row of that query. The enclosing row's ordinal and value travel as key columns, so the reduction becomes a join and a `GROUP BY`. No correlated subquery and no lambda appear in the SQL (`EMIT-SQL-CORRELATED-JOIN`).

### Cuts

A cut stores part of a define as a statement of its own, which the rest of the define reads by name (`ARCH-STMT-CUT`). The planner cuts where the plan changes key a second time, and never by size or node count. Each cut is named by the define that first reads it, its kind, and the hash of its SQL, and it holds the common table expressions it reads, so it stands alone. The planner makes five kinds, and each exists because a reproduction failed a hard limit without it:

- **Reduction Cuts:** A correlated reduction inside a frame that an enclosing row already keys. Without the cut, each nested reduction re-reads its enclosing input, and the analyzer depth grows with every level.
- **Input Cuts:** The frame input that a cut reads as a common table expression. Without the cut, the input is written in two statements and computed twice.
- **Let-Chain Cuts:** Two or more levels in a row that each read a column below more than once, under a `GROUP BY`, a `DISTINCT`, or a per-subject collect. A SQL warehouse that plans the aggregate over the inlined chain copies each level once per read, and its planning time grows with the depth (`CONF-GATE-WAREHOUSE-PLAN`).
- **Depth Cuts:** A frame whose next level would take its relation past 16 analyzer iterations. Spark analyzes N nested levels in about N + 3 iterations, and the bound is 25. The depth estimate weighs 1 per nested `SELECT`, 2 per `explode` or `posexplode`, and 3 per other generator (`CONF-GATE-GROWTH`).
- **Fold Cuts:** The input of an aggregate clause's recursive fold, with its rows numbered from 1 in order. Each step of the recursion reads it, so it is stored once.

A cut costs a stored statement, and the reader then scans stored rows rather than re-analyzing the query. Two details keep Spark from undoing a cut. A filter projects its predicate as a column and reads it back through a generator, so Spark does not push the filter down through the projections that make the values it reads. Inside one statement, a `return` over a `where` of the same binder is one frame, so a value that both read is one column. No optimizer hint or barrier stands in for a cut.

### Feasibility and Optimization

Every rule of the relational lowering exists for one of three reasons: it makes the answer match the CQL Reference, it keeps the plan inside a hard limit, or it makes the plan smaller or faster. The hard limits are the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement size a warehouse accepts, and a warehouse planning time that grows with depth. A rule for a hard limit enters the base lowering only with a reproduction that fails the limit without it (`ARCH-FEASIBILITY-REPRO`). A rule that only makes the plan smaller or faster is an optimization, and the plan is correct without it. `Config.Optimization` lists the five, and every run applies all of them (`ARCH-OPTIMIZATION-OPTIONAL`):

- **Array Reductions (`ARCH-OPT-ARRAY-REDUCTION`):** An `exists`, `Count`, `First`, `Last`, index, `singleton from`, or `in` of a plain value over an array the row holds becomes an array function, with no rows to unnest, group, and join back.
- **Read Binders Only (`ARCH-OPT-LIFT-READ-BINDERS`):** A nested reduction's lift keeps only the enclosing binders it reads or that decide its input's ordinals.
- **Equal Cuts (`ARCH-OPT-EQUAL-CUTS`):** Two cuts with equal SQL are one statement.
- **Equal Defines (`ARCH-OPT-EQUAL-DEFINES`):** A define or cut equal to an earlier stored relation reads that relation.
- **Shared Fields (`ARCH-OPT-SHARED-FIELD`):** A field of a computed value that two readers share is one column.

`NoOptimizationsDifferentialSpec` runs the differential with the list empty, which shows that no optimization changes an answer (`CONF-GATE-NO-OPTIMIZATIONS`).

Apart from those rules, the base lowering writes each construct one plain way, as a person would write it in SQL, with common table expressions, joins, and `GROUP BY`.

## What the SQL Calls

The compiler's SQL calls no user-defined function. It writes a lambda in two places only, each a fold over the values in list order: the minimum or maximum of Dates or DateTimes whose precision can differ, and `Product` (`EMIT-SQL-RELATIONAL`). Every other list operation is a join, an aggregate, a window, a generator, or a native array function, except an aggregate clause that is not a running sum, which is a recursive common table expression. Its statement sets `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL`, so neither the recursion level nor the row limit stops a run (`LANG-QUERY-AGGREGATE`). A FHIR `Age` stores its unit in the data, so the unit is a column rather than a compile-time constant. The lowering maps that unit to a calendar unit per row with a `CASE` (`plan/QuantityForms.scala`) and builds the duration with `make_interval` (`plan/TemporalForms.scala`).

## Checks Between Stages

The verifiers check each stage's output, so a bug surfaces at the stage that caused it (`CONF-VERIFIER`). `OnlyKernelNodes` runs after Load in every build, so no unmodeled ELM node reaches Normalize, and `DefineGraph.assertAcyclic` runs in Resolve. When `verifiers.enabled` is `true`, the default, `WellFormedLibrary` also runs after Load, and `WellTyped` and `ResolvedNames` run after Normalize. Lower fails with `UnsupportedNode` on any node it does not plan.

Load keeps each expression's translator result type (the ELM `resultTypeSpecifier`, else its `resultTypeName`) beside its fields. A rebuild keeps that type, and a node that a stage builds has none. `TypeAgreementSpec` compares the IR's typer with the translator's type at every node of the corpus, after it reads a FHIR primitive as its value's type and a choice of equal members as that member. A position where either side is `Any`, or where the translator names a FHIR type outside the compiler's model, is not compared. Any other difference fails the test (`ARCH-TYPE-DIRECTED-LOWER`).

## Environment and Purity

State flows down the tree as an immutable `Env` (`env/Env.scala`, `ARCH-ENV`), which holds the scope chain, the context, the parameter bindings, and the `Config` (`TECH-CONFIG`). The `Config` is resolved once from the request's overrides, so nothing reads mutable session state. The keys are in [configuration.md](configuration.md).

Lowering performs no Spark action, no I/O, and no shared mutation (`ARCH-PURITY`). Schema comes from types and the static FHIR R4 model, never from a running session (`ARCH-NO-RUNTIME-SCHEMA`). The compiler needs no `SparkSession`, so its output can be read and reviewed before it runs. The build enforces the boundary: `./gradlew checkNeutrality` fails if a Databricks artifact reaches `compiler/core`.

Hash-map order, the wall clock, and shuffle order never affect the output. Lists keep their order through their ordinals, so the same ELM, data, and compiler version give the same script (`TECH-DETERMINISM`).

## Known Trade-Offs

- **Struct Comparison:** Struct equality and ordering need canonical units and canonical code order (`EXEC-CANON-TYPE`).
- **Join Choice:** Choosing between a semi-join and a nested loop needs a cardinality signal, and the compiler has none.

## Extension Points

The compiler lowers only to Spark SQL (`ARCH-EXECUTE-NOT-TRANSPILE`). Within that target, four kinds of addition fit the design:

- **New Data Model:** A new retrieve binding and model binding (`ARCH-SEAMS`, [data-contract.md](data-contract.md)).
- **New Terminology Source:** A new value-set table. The compiler does not change.
- **New Optimization:** A `Config.Optimization` entry that the planner checks, and a test that shows it changes no answer (`CONF-GATE-NO-OPTIMIZATIONS`).
- **New Operator:** An IR node, its lowering, and a conformance test (`compiler/conformance/src/test/resources/cql/operators/`).
