# Compiler Requirements

The compiler's requirements, including its client (`cql-databricks`). Requirements that span features, and the rule for where a requirement lives, are in [`docs/requirements.md`](../../docs/requirements.md). IDs are mnemonic and decoupled from document section numbers. The one-line statement here is the index entry. The source column names the topic doc that explains the requirement, relative to this folder. Cite IDs per `PROC-CITE-REQ`. When you add or change a requirement, update both its topic doc and this table.

## CORE: Non-Negotiable Product Invariants

| id | statement | source |
|----|-----------|--------|
| `CORE-FAITHFULNESS` | Faithfulness over speed. A fast wrong answer fails certification. | `../README.md` |
| `CORE-NO-SILENT-MISLOWER` | Unsupported constructs fail loudly at compile time, never a plausible-but-wrong plan. | `../README.md` |
| `CORE-DETERMINISM` | Same ELM + data + engine version ⇒ identical output. | `../README.md` |
| `CORE-ISOLATE-ANOMALY` | One patient's data anomaly never fails the batch (per-row results per spec). | `../README.md` |

## LANG: CQL Semantics the Engine Must Honor

| id | statement | source |
|----|-----------|--------|
| `LANG-3VL` | Every boolean-producing operator routes through three-valued logic. No bare Spark booleans. | `language-semantics.md` |
| `LANG-EQUIV` | `~` normalizes per type in ONE place. String normalizes case and whitespace per character. `distinct` and list `in` use EQUALITY, not equivalence. | `language-semantics.md` |
| `LANG-EQUIV-RESOURCE` | `=`, `!=`, `~` and `!~` of two FHIR resources of one type compare their ids, case and all. The data holds one resource of a type per id, so two resources are equal, and equivalent, when they are one resource. Equal of a null resource is null. Equivalence is true of two nulls and false of one. | `language-semantics.md` |
| `LANG-LIST` | CQL lists are ordered and allow duplicates. Default `Relation` encoding has an `__ordinal` column. | `language-semantics.md` |
| `LANG-LIST-NULL` | A retrieve yields an empty list, never a null one. Other list defines can be null, and `LANG-LIST-NULL-STATE` says which consumers observe the difference. | `language-semantics.md` |
| `LANG-LIST-NULL-STATE` | A list's null/empty/non-empty state is distinguished only for observing operators. Every other consumer conflates null and empty. | `language-semantics.md` |
| `LANG-AGGREGATE-FUNCTIONS` | The CQL aggregate functions (`Sum`, `Min`, `Max`, `Avg` and the rest) reduce a list per CQL: nulls ignored. Null for an empty or all-null list except `Count` (0), `AllTrue` (true) and `AnyTrue` (false). CQL ordering for `Min`/`Max`. Quantity units converted. | `language-semantics.md` |
| `LANG-INTERVAL` | Temporal comparisons are precision-aware, and interval operators follow the CQL Reference. An interval whose low and high are both null is null, and two intervals of points are equal when their starts and ends are equal. | `language-semantics.md` |
| `LANG-INTERVAL-UNCERTAINTY` | A duration, difference or age whose operands are at least as precise as its unit is one value. One whose operand is less precise is an uncertainty interval: a comparison or `in` with it is true or false only when every value agrees, else null, and a define that returns it gives null (`DEC-UNCERTAIN-INTEGER`). | `language-semantics.md` |
| `LANG-INTERVAL-PRECISION` | An interval relation or a point comparison naming a precision (`during day of`, `overlaps before day of`, `before day of`, `on or after day of`, `starts day of`) truncates both operands to it before comparing. | `language-semantics.md` |
| `LANG-DATETIME-COMPONENT` | `year from` and the other component extractors return one component of a date, time or date-time, null when less precise. | `language-semantics.md` |
| `LANG-DATETIME-OFFSET` | A date-time with no offset takes the run's evaluation offset. A comparison, an ordering, or a duration moves a date-time with its own offset to the evaluation offset first, when the value has hour precision or finer. | `language-semantics.md` |
| `LANG-EVALUATION-OFFSET` | A run's `evaluation.offset` is `+hh:mm` or `-hh:mm`, at most 14 hours, and `+00:00` by default. Any other form fails the compile. | `language-semantics.md` |
| `LANG-PARAM-INSTANT` | A parameter override binds at the precision its declared type calls for. | `language-semantics.md` |
| `LANG-PARAMETER` | CQL parameters bind to declared defaults or explicit overrides. The compiler inlines bound values as literals. An override may name any parameter of the linked library before it is pruned to the targets, and naming any other fails the compile. | `language-semantics.md` |
| `LANG-QUANTITY` | Quantities are `(value, unit)` structs. Arithmetic/comparison require UCUM conversion. A FHIR quantity's unit is its code, else its unit, with a UCUM duration code read as its calendar unit (`d` is `day`), as FHIRHelpers 4.0.1 `ToQuantity` reads it. | `language-semantics.md` |
| `LANG-INSTANCE` | ELM `Instance` types as their declared `classType` lowered to matching canonical structs. | `language-semantics.md` |
| `LANG-TERMINOLOGY` | Value-set membership is a broadcast/bloom semi-join over pre-expanded tables. Expansion is external. A Concept is held as the CodeableConcept struct FHIRHelpers' ToConcept keeps, so a conditional may give a Concept. | `language-semantics.md` |
| `LANG-VALUESET-VERSION` | A membership test reads one expansion of its value set, the pinned version or, for an unpinned value set, the only version it holds. A run fails when the relation lacks the pinned version, when an unpinned value set holds several versions, or when no relation holds the value set. | `language-semantics.md` |
| `LANG-CHOICE` | `Choice<…>` is a discriminated struct mirroring FHIR `value[x]`. First-class everywhere. | `language-semantics.md` |
| `LANG-CHOICE-MODEL` | A `value[x]` slot is tested or projected only on an element that is a choice of its own type, as the model says. The `low` and `high` of a choice value are those of its interval member, and null for a member with no bounds. | `language-semantics.md` |
| `LANG-CHOICE-RESOURCE` | A heterogeneous `Choice` may range over distinct FHIR resource bodies (union aligned into one Choice-tagged relation). | `language-semantics.md` |
| `LANG-CONTEXT` | Context maps to a grouping key. Context is extensible, not hardcoded. | `language-semantics.md` |
| `LANG-CONTEXT-DEFAULT` | Context resolves to the request's explicit context, else to the library's declared context, else to `Unfiltered`. | `language-semantics.md` |
| `LANG-RUNTIME-COND` | CQL runtime conditions become per-row results/flags per spec, never job failures. | `language-semantics.md` |
| `LANG-QUERY` | The query construct lowers to set-at-a-time ops over `Relation`-encoded lists with `__ordinal` preserved. A query whose one source is a single value that is null is null. | `language-semantics.md` |
| `LANG-QUERY-WHERE` | `where` routes through 3VL. A null predicate excludes the row. | `language-semantics.md` |
| `LANG-QUERY-DEFREF` | A query clause may reference a sibling per-subject scalar define via LEFT-JOIN keyed by `__subject_id`. | `language-semantics.md` |
| `LANG-QUERY-WITH` | `with` and `without` over a relation are semi-joins and anti-joins with a three-valued `such that`, and never row-level functions. | `language-semantics.md` |
| `LANG-REFERENCE-FOLLOW` | A retrieve of a context-less resource (a type outside the patient compartment, such as `Location` or `Medication`) correlates on reference equality alone: a `with`/`without`, or a query whose `where` tests the resource's id against a value, finds the resources by id, never by subject. Under the relational lowering any other read of such a retrieve fails the compile. | `language-semantics.md` |
| `LANG-REFERENCE-FOLLOW-VALUE` | A reference-follow used for its value lowers to a correlated LEFT OUTER JOIN projecting the followed resource per outer row. | `language-semantics.md` |
| `LANG-QUERY-RETURN` | `return`/`distinct` shape results. Distinct dedupes using EQUALITY semantics. | `language-semantics.md` |
| `LANG-QUERY-SORT` | `sort` authoritatively rewrites `__ordinal`. Sort keys honor CQL ordering semantics. `asc` and `ascending` are one direction, and `desc` and `descending` the other, whichever spelling the ELM uses. | `language-semantics.md` |
| `LANG-QUERY-AGGREGATE` | `aggregate` folds a query's one list source in `__ordinal` order from its starting value. A fold to one value that is not a running sum of numbers is a recursive common table expression with one step per row, and a fold that reads its list accumulator other than as `Last(R)` fails the compile. | `language-semantics.md` |
| `LANG-QUERY-MULTISOURCE` | Multiple sources form a relational combination keyed by `__subject_id`, and every alias enters scope. A query whose sources are all single values is one value. It is null when any source is null, and then its lets, `where` and `return` are not evaluated. With no `return`, its value is the tuple of its aliases. The relational lowering refuses a query that has both a list source and a single-value source. | `language-semantics.md` |
| `LANG-QUERY-LET` | A query `let` introduces named values in query-iteration scope, lowered by binding once via compute-once carrier or inlining. | `language-semantics.md` |
| `LANG-FUNCTION` | Non-recursive functions are inlined in Normalize. Each inlined body's binders take names unused in the calling define (`ARCH-RESOLVED-NAMES`), so a body never captures an alias its arguments read. A call resolves to the one function with its name and arity. When several share both, to the one whose declared operand types equal the call's ELM `signature`, and a call with no signature to choose by fails. Fluent dispatch is resolved upstream. | `language-semantics.md` |
| `LANG-FUNCTION-TERMINOLOGY` | Value-set/code/concept arguments substitute the resolved terminology handle through inlining. | `language-semantics.md` |
| `LANG-NO-IMPLICIT-INCLUDE` | The compiler translates a library exactly as written and accepts it when the reference translator does. No added includes. The reference translator is given the same library sources and no library from its classpath (`LANG-FHIRHELPERS-FROM-CONTENT`). | `language-semantics.md` |
| `LANG-FHIRHELPERS-FROM-CONTENT` | FHIRHelpers is content, not part of the compiler. `include FHIRHelpers version 'v'` resolves like any include: from the library sources the caller supplies (cells, the library folder, the environment's knowledge), by name and exact version. The compiler bundles no library and never consults a library source on its classpath (the cqframework `quick` jar's `FhirLibrarySourceProvider`). An include that no supplied source declares fails the translation, naming the library and version. | `language-semantics.md` |
| `LANG-RETRIEVE-PROFILE` | A profile-specific retrieve narrows to resources conforming to that profile, tested at the scan against `meta.profile`. | `language-semantics.md` |
| `LANG-STRING` | The CQL string operators follow the HL7 CQL Reference, String Operators, operator by operator, including its null rules: `&` treats a null operand as the empty string, and `+` on strings returns null when either operand is null. Indexes are zero-based. | `language-semantics.md` |

## ARCH: Engine and Compiler Architecture

| id | statement | source |
|----|-----------|--------|
| `ARCH-COMPILER` | Multi-pass compiler over a typed IR, not an interpreter. | `compiler-internals.md` |
| `ARCH-EXECUTE-NOT-TRANSPILE` | Engine compiles CQL to IR and emits Spark SQL as execution transport over opaque UDFs (not multi-dialect transpiler). | `compiler-internals.md` |
| `ARCH-SET-EVAL` | Each `ExpressionDef` is evaluated once across the whole subject set, keyed by `__subject_id`. | `compiler-internals.md` |
| `ARCH-GRAIN` | Every define has a grain: `Scalar` (one row/subject) or `Relation` (natural resource grain). | `compiler-internals.md` |
| `ARCH-LIST-NULL-SIDECAR` | A list define's nullity is a narrow per-subject companion `(__subject_id, __is_null)`, read lazily only by observing consumers. | `language-semantics.md` |
| `ARCH-RELATION-REDUCE` | Whole-list reductions realized at relation/subject grain, not by forcing an `Array` box. | `language-semantics.md` |
| `ARCH-SCAN-SHARE` | The array lowering builds each source retrieve and the per-subject context frame once and references them. The relational lowering builds the context frame once and writes a retrieve's scan in each statement that reads it. Sharing its scans is an optimization, built only with a measured need (`ARCH-OPTIMIZATION-OPTIONAL`). | `compiler-internals.md` |
| `ARCH-HOIST` | Logical CSE: a sub-expression reused across the plan is materialized once as a named column and referenced. | `compiler-internals.md` |
| `ARCH-SQL-CSE` | A define statement over 256 KB computes each repeated value once, bound in a one-element carrier inside the expression that reads it (a row value at the expression, a lambda's value at that lambda), until the statement is 256 KB or less. Never as a projected column. A value that can raise an error is bound only where one of its uses is evaluated whenever the expression is. | `compiler-internals.md` |
| `ARCH-TEMPORAL-CSE` | Precision-normalized temporal towers built off a date operand are projected once and referenced. | `compiler-internals.md` |
| `ARCH-CTE-DEF` | Define-once/reference-many at relation grain: every define lowers as a named CTE-def/temp view. | `compiler-internals.md` |
| `DATA-RETRIEVE-NO-BARRIER` | A retrieve mount is by DEFAULT a logical non-barrier shared view (independent of `materialize.mode`). | `compiler-internals.md` |
| `DATA-RETRIEVE-BARRIER-OPT` | OPTIONAL retrieve barriers via `materialize.retrieves = none|costly|all` (default `none`). A bare retrieve never materialized. Only the array lowering stores them. The relational lowering refuses any value but `none`, naming the setting. | `compiler-internals.md` |
| `DATA-RETRIEVE-SHARE-BARRIER` | A heavily-reused retrieve (consumer count ≥ 4) is promoted to `localCheckpoint` barrier. | `compiler-internals.md` |
| `ARCH-PROJECT-FUSE` | Fuse a `WithColumns` key into the consuming `Project` (single-use keys only). | `compiler-internals.md` |
| `ARCH-NO-RUNTIME-SCHEMA` | Lowering derives schemas analytically from the static model. Never blocks on a Spark `.schema` round-trip mid plan-build. | `compiler-internals.md` |
| `ARCH-RESOURCE-HANDLE` | A resource in list/union/Choice position is a demand-set handle (identity + referenced fields). Body rehydrated by late per-type join. | `data-contract.md` |
| `ARCH-RETRIEVE-PROJECT` | `passes.RetrieveDemand` finds, per resource type, the top-level fields the library navigates, or marks a whole resource as demanded when it escapes the analysis. A bound relation's `resource` is read as it is, so Catalyst prunes each scan to the paths the plan reads. | `data-contract.md` |
| `ARCH-PIPELINE` | Pass pipeline: Load → Resolve → Type/Encoding → Normalize → Optimize → Lower → Schedule. | `compiler-internals.md` |
| `ARCH-PLAN-DAG` | The relational lowering builds a logical plan of the normalized library, then writes SQL from the finished plan. Planning is a pure function of the library: it emits nothing, plans each IR node once, so a node read twice is one plan node, and plans no define it does not lower. Plan nodes are immutable values, so two equal nodes are one node. A define that names another define of rows has that define's rows, so its readers read them. | `compiler-internals.md` |
| `ARCH-STMT-CUT` | The relational lowering cuts a statement where the plan changes key a second time, and never by size or node count. Each cut is a stored statement named by its define, its kind, and the hash of its SQL, so equal cuts have equal SQL. | `compiler-internals.md` |
| `ARCH-FEASIBILITY-REPRO` | A rule enters the base lowering for feasibility only with a reproduction, a fixture or a growth family, that fails a hard limit without it. It is the simplest general rule that clears the limit with margin. The hard limits are the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement text a warehouse accepts and a warehouse planning time that grows with depth (`CONF-GATE-WAREHOUSE-PLAN`). | `compiler-internals.md` |
| `ARCH-OPTIMIZATION-OPTIONAL` | A relational lowering rule that only makes a plan smaller or faster is an optimization: an optional rewrite in the optimization list (`Config.optimizations`), with an ID, its measured need, its trigger, its gain and the condition under which it is dropped. The plan is correct without it. A run applies every one, and no configuration key turns one off. The base lowering writes each construct one plain way. | `compiler-internals.md` |
| `ARCH-OPT-ARRAY-REDUCTION` | Optimization: an `exists`, `Count` or `First` over an array a row holds is an array function of it, with no rows to unnest, group and join back. Without it the reduction reads the array's rows. | `compiler-internals.md` |
| `ARCH-OPT-LIFT-READ-BINDERS` | Optimization: a nested reduction's lift keeps only the enclosing binders it reads or that decide its input's ordinals, and keeps each row once. Without it the lift keeps every enclosing binder. | `compiler-internals.md` |
| `ARCH-OPT-EQUAL-CUTS` | Optimization: equal cuts in one library are one statement, read by every define that needs it. A cut's binder columns are named by their content in every run, so equal relations under other binder names are equal. Without it each cut is its own statement, named by its define, kind, hash and number. | `compiler-internals.md` |
| `ARCH-OPT-EQUAL-DEFINES` | Optimization: a define whose SQL equals an earlier define's reads that define, a cut whose SQL equals a stored define's reads that define, and a stored define whose SQL equals a cut's reads the cut. Without it each computes its own rows. | `compiler-internals.md` |
| `ARCH-OPT-SHARED-FIELD` | Optimization: a field of a computed value two readers share is one column, so the computation is written once. Without it each reader writes the field. | `compiler-internals.md` |
| `ARCH-RESOLVED-NAMES` | After Normalize, every query binder has a name unique within its define, so a name identifies its binder, and equal queries take equal names. | `compiler-internals.md` |
| `ARCH-SCHEDULE-ACYCLIC` | The Schedule pass follows only intra-library reference edges, the exact set `DefineGraph.assertAcyclic` checks. | `compiler-internals.md` |
| `ARCH-TYPE-ATTR` | Resolved types are a recomputable synthesized attribute over the `CqlType` lattice. A later stage adds typing rules for names only it knows (a query alias, a `let`, a boxed list) that apply at every node of the typed expression, and a query inside that expression that binds a name shadows them. | `compiler-internals.md` |
| `ARCH-TYPE-DIRECTED-LOWER` | Load keeps each expression's translator result type beside its fields, and `TypeAgreementSpec` fails when the IR's typer disagrees with that type at any node of the corpus. | `compiler-internals.md` |
| `ARCH-IR` | ADT + transform combinators + fixpoint rule batches. Reject GoF Visitor and Rete engines. | `compiler-internals.md` |
| `ARCH-ENV` | Immutable Environment threads inherited attributes down. | `compiler-internals.md` |
| `ARCH-PURITY` | Node lowering is pure `(node, Env) => lowered result`. No Spark actions mid-build. | `compiler-internals.md` |
| `ARCH-LOWERING-NAMING` | Realizers named by target (`ColumnLowering`/`FrameLowering`). Operator spanning both named by IR construct (`QueryLowering`). | `compiler-internals.md` |
| `ARCH-CONDITIONAL` | `if`/`case` lower to UNION ALL of filtered branches. CASE is an optimizer specialization. | `compiler-internals.md` |
| `ARCH-COND-UNION` | Relation-valued realization of conditional: push condition into each branch's `where` and UNION. | `compiler-internals.md` |
| `ARCH-PUSHDOWN` | Domain-specific retrieve-pushdown optimizer at the kernel level. | `compiler-internals.md` |
| `ARCH-ROBUSTNESS` | Robustness pillars: total coverage, small kernel, versioned semantics, verifiers, error model, determinism. | `compiler-internals.md` |
| `ARCH-HAZARDS` | Design against rule non-termination, Catalyst plan blowup, and pervasive 3VL threading. | `compiler-internals.md` |
| `ARCH-SEAMS` | Extensibility seams: data model, terminology source, optimization rule, operator, backend (Spark only). | `compiler-internals.md` |
| `ARCH-DATAMODEL-TRAIT` | Lift FHIR-specific singletons onto a `DataModel` trait. FHIR as implementation #1, serving binding layer and native using statements. | `data-contract.md` |

## EXEC: Execution Substrate, Spark SQL over Opaque UDFs

| id | statement | source |
|----|-----------|--------|
| `EXEC-SQL-BACKEND` | Execution substrate is engine-emitted Spark SQL script (one statement per define) referencing named opaque Scala UDFs. | `compiler-internals.md` |
| `EXEC-OPAQUE-UDF` | Emit opaque JVM UDF calls at lowering cut-points where relational expansion explodes or semantics are intractable. | `compiler-internals.md` |
| `EXEC-NATIVE-FIRST` | Lower to native Spark SQL wherever compact and relational. Emit UDF only where expansion explodes or semantics intractable. | `compiler-internals.md` |
| `EXEC-UDF-FIRST` | Under the array lowering, a repeated, pure-scalar CQL operator lowers to an opaque catalog UDF by default (one variant per return type). The relational lowering calls none (`EMIT-SQL-RELATIONAL`). | `compiler-internals.md` |
| `EXEC-UDF-COARSE` | A higher-order block combining primitives is admissible only when each primitive is independently offered, it materially beats composites, and is named/detected by pattern. | `compiler-internals.md` |
| `EXEC-MATERIALIZE-FILTER` | A define materializes iff it is a measure population or its body prunes rows anywhere (retrieve with scan filter or query with where/with/without). | `configuration.md` |
| `EMIT-SQL-LOWERING-KEY` | The `lowering` key picks the SQL lowering: `relational` (the default) or `arrays`. `Lowering.lower` is the one entry every caller uses. `relational` fails the compile on a construct it does not lower, naming it, and neither lowering falls back to the other. | `configuration.md` |
| `EMIT-SQL-CUT-RECIPE` | On the pipeline cut (`compilePipeline`, durable or not), each statement the relational lowering cuts (`ARCH-STMT-CUT`) is its own recipe of kind `cut`, named by its define's dataset name, its kind and its hash, and listed before the first define recipe that may read it. A reader's recipe reads it as a declared read and never folds it into its own query. A cut of a volatile define is not reusable. | `compiler-internals.md` |
| `EMIT-SQL-LAMBDA-CSE` | Under the array lowering, inside an array query's lambda, a duplication-prone operand that reads the lambda's variable is built once at that lambda, as a field of a one-element carrier array, and each use reads the field. One that reads only an enclosing lambda's variable is built at that lambda. | `compiler-internals.md` |
| `EMIT-SQL-ANALYZER-PASSES` | Columns computed over a filter's result are computed in one projection with the filter's predicate, and the filter reads the predicate's column, so Spark's analyzer resolves them together. Columns that can raise an error stay above the filter. | `compiler-internals.md` |
| `EMIT-SQL-LET-CARRIER` | Thread query `let`s through a chain of `transform`s over a one-element carrier array. Where/return/sort read a struct field instead of re-inlined subtree. | `compiler-internals.md` |
| `EMIT-SQL-CORRELATED-ARRAY` | A relation define or retrieve that a clause of a relation query reads in a value position (a query used as one value, correlated with the outer alias or not) becomes one array per subject, in its relation's order and empty when the subject has none, LEFT-joined onto the query's rows. The query over it lowers to higher-order functions whose lambdas read the outer alias as a column. A single-source `exists` in a `where` keeps its semi-join. | `compiler-internals.md` |
| `EMIT-SQL-CORRELATED-JOIN` | Under the relational lowering, a query or reduction that reads a row of an enclosing query is a relation keyed by the enclosing rows it depends on, each by its ordinal. It is joined to those rows on the subject, filtered, and grouped back to one value per enclosing row, which joins to the enclosing query on the subject and that row's ordinal. It is never a correlated subquery or a lambda. | `compiler-internals.md` |
| `EMIT-SQL-RELATIONAL` | The relational lowering calls no `cql_` user-defined function and writes no lambda or higher-order function, except the fold that takes the minimum or maximum of Dates or DateTimes over the values in order. | `compiler-internals.md` |
| `EMIT-SQL-NO-REGEX` | Under either lowering, the SQL that the compiler and the client write over data rows calls no regular expression function, except Spark's `split` for a CQL `Split` read as a list. The structure census checks this on every corpus entry (`CONF-GATE-STRUCTURE`). | `compiler-internals.md` |
| `EXEC-NATIVE-DISCRIMINATOR` | Choice/handle value exposes discriminator `__choice` and pushdown-relevant scalar fields as native columns. | `compiler-internals.md` |
| `EXEC-UDF-LIBRARY` | A versioned `runtime` JAR provides opaque UDFs as a fixed, pre-built catalog. Registered by name via UC or `spark.addArtifact`. | `compiler-internals.md` |
| `EXEC-UDF-CATALOG` | Closed catalog of typed UDFs, one variant per return type. Compile-time polymorphism, never runtime-dynamic. | `compiler-internals.md` |
| `EXEC-UDF-REGISTRY-CACHE` | Expensive per-UDF registries (UCUM, timezone data) built once per executor JVM as lazy singletons. | `compiler-internals.md` |
| `EXEC-CANON-TYPE` | Temporals/quantities/intervals normalized just above retrieve as structs of primitives (not a Spark UDT). A FHIR date or dateTime is typed from its text where it is read, and so is each element of a list of them (`Timing.event`). | `compiler-internals.md` |
| `EXEC-DEMAND-TYPING` | Above-retrieve normalization is demand-typed to only fields a measure computes on. | `compiler-internals.md` |
| `EXEC-PLAN-VISIBILITY` | SQL script is text: reviewable, auditable, no opaque proto and no depth cap. | `compiler-internals.md` |
| `EXEC-CQF-LEVERAGE` | CQF leveraged three ways: ELM front end, ground-truth oracle, evaluation lessons (parse-once types, per-JVM caches). | `compiler-internals.md` |
| `EXEC-SELFDIFF` | Opaque-UDF vs native lowering and normalized-type vs ISO-string lowering must produce identical results. Divergence is a bug. | `compiler-internals.md` |
| `EXEC-UC-UDF-BACKEND` | UC-governed `CREATE FUNCTION` over the same `runtime` catalog is a deployment backend alongside OSS `spark.udf.register`. | `compiler-internals.md` |
| `EXEC-UC-STRUCT-ARG` | The Unity Catalog handler binds a SQL `STRUCT` through a Scala case class whose schema matches it exactly, not through `Row`. | `compiler-internals.md` |
| `EXEC-UC-MANIFEST` | Engine publishes platform-neutral function manifest. Downstream host generates UC DDL and uploads fat jar. | `compiler-internals.md` |
| `EXEC-UC-NAME-RESOLVE` | Emitted SQL keeps bare `cql_*` names. Host places functions on SQL search path. Emit stays host-neutral. | `compiler-internals.md` |
| `EXEC-SQL-DECIMAL-STEP` | `Predecessor`, `Successor` and `HighBoundary` over `Decimal` apply CQL's 10^-8 step, and the boundary padding, in the 8th decimal place. Both operands are narrowed to `DECIMAL(28,8)` before the addition, so the sum keeps that digit. | `compiler-internals.md` |

## EVAL: SQL over Opaque UDF Execution Layers

| id | statement | source |
|----|-----------|--------|
| `EVAL-TWO-LAYER` | Every measure lowers into a data-access layer and a calc layer (scalar CQL semantics via catalog operators), woven into one plan. | `compiler-internals.md` |
| `EVAL-OP-GRANULARITY` | Calc layer is a fixed, versioned catalog of ELM-mirroring operators. Fine-grained composition is the proven default. | `compiler-internals.md` |
| `EVAL-NATIVE-MARSHAL` | Operators take/return native Spark types. Box only the genuinely-dynamic live arm of a sum type. | `compiler-internals.md` |
| `EVAL-3VL-VIA-SQL` | Logical, nullological, and primitive equality/comparison lower to native Spark expressions. | `compiler-internals.md` |
| `EVAL-OP-CATALOG` | Calc set is ~25 to 30 fixed-output operators, version-pinned to compiler and shipped via `addArtifact`. | `compiler-internals.md` |
| `EVAL-COMPOSITE-IN-PLAN` | Product/list composites assembled by native Spark constructors. Catalog UDF never returns bespoke composite. | `compiler-internals.md` |
| `EVAL-OPAQUE-VALUE-OPS` | Catalog UDF may accept bespoke composite as opaque `Row` for whole-value ops. Bespoke field access always plan op or inlined. | `compiler-internals.md` |
| `EVAL-UNION-DEFER` | Heterogeneous `union` pushes post-union operation into each arm and unions the homogeneous result. | `compiler-internals.md` |
| `EVAL-HOF-CONTROL` | Calc-forcing control flow lowers to Spark control-flow/HOF expressions whose leaves are native/catalog UDFs. | `compiler-internals.md` |
| `EVAL-RETRIEVE-RELATIONAL` | A `Retrieve` lowers to compiler-emitted relational subplan, never a runtime UDTF. | `compiler-internals.md` |
| `EVAL-VS-PUSHDOWN` | Value-set membership is retrieve-level broadcast semi-join by default. | `compiler-internals.md` |
| `EVAL-JOIN-PUSHDOWN` | `with`/`without` lower to SEMI/ANTI joins with 3VL `such that` on the `ON` clause. | `compiler-internals.md` |
| `EVAL-COLLAPSE-ISLANDS` | Under the relational lowering, `collapse` is gaps and islands over a window ordered by start. An interval starts an island when it starts after the successor of the latest end before it, or with `per 1 <unit>` after that end plus one unit, both points cut to the unit. An interval with an unknown (open null) bound stays as it is. Null intervals are dropped, and a null list gives null. | `compiler-internals.md` |
| `EVAL-STATUS-RELATIONAL` | QICore status/profile helpers inline to relational `status`-set predicates and profile filters. | `compiler-internals.md` |
| `EVAL-GLOBAL-PRELOAD` | Global state (value-sets, code systems, parameters) loaded once per executor JVM, version-pinned. | `compiler-internals.md` |
| `EVAL-OPS-CORE` | CQL semantics live once in `…runtime.eval.CqlOps` (~25 to 30 operator fns). | `compiler-internals.md` |

## DATA: Physical Data Model, Encoding, and I/O

| id | statement | source |
|----|-----------|--------|
| `DATA-RETRIEVER` | Data access is an adapter returning model-conformant, context-keyed frames. | `data-contract.md` |
| `DATA-CONTEXT-RESOURCE` | Subject-grouped context frame holds the context resource as a struct column. | `data-contract.md` |
| `DATA-TERMINOLOGY-ADAPTER` | Terminology enters through TerminologyProvider adapter as broadcastable, version-pinned tables. | `data-contract.md` |
| `DATA-VALUE-TAXONOMY` | Every lowered value lives in one physical representation. Planner inserts conversions at boundaries. | `data-contract.md` |
| `DATA-LIST-ENCODING` | Default `Relation` encoding. `Array` forced at specific boundaries. `__ordinal` mandatory end to end. | `data-contract.md` |
| `DATA-SUBJECT-KEY` | The engine reads each row's subject key as `__subject_id`, from the root `patient_id` when the relation returns one, and otherwise from FHIR's own fields on a patient-context type. A type with no patient context has a null subject key, and any `patient_id` its relation returns is not read. | `data-contract.md` |
| `DATA-VALUE-CARRIER` | A define's output column is `__val`: a scalar for a primitive, a struct for a tuple or resource, and an array for an array-encoded list. | `data-contract.md` |
| `EMIT-SQL-VALUE-COLUMN` | Every define result holds its payload in `__val`. Scalar is `(__subject_id, __val)`, relation is `(__subject_id, __ordinal, __val)`. | `data-contract.md` |
| `EMIT-SQL-OBJECT-PREFIX` | Emitted session object names may be namespaced by caller-supplied `objectPrefix` (prefixes materialized reads that are content-addressed). The client's `exec` on Spark sends a prefix of each run's own when the caller binds none, so a later run in the session never replaces the views or temporary tables an earlier frame reads. | `data-contract.md` |
| `EMIT-SQL-DROP-REL-PREFIX` | CQL define names are unique within a library so scalar and relation defines never collide when sanitized to the same object name. | `data-contract.md` |
| `DATA-SYSTEM-COLUMNS` | Reserve the `__*` namespace for the engine's own columns and fields. A data relation that returns one, at its root or at the top of `resource`, is refused (`BIND-CONTRACT`). | `data-contract.md` |
| `DATA-DEFINE-DF` | Every `ExpressionDef` produces a result whose schema is unmistakably its CQL type. | `data-contract.md` |
| `DATA-MATERIALIZE` | Selective materialization in production. Full materialization as debug/audit mode. All configurable. | `configuration.md` |
| `DATA-SKIP-UNFILTERED` | Skip materializing bare unfiltered-retrieve pass-through defines (default on). | `configuration.md` |
| `DATA-MATERIALIZE-STORAGE` | A barrier stores its rows so a reader never re-analyzes its query: `materialize.as = temp_table` (default, Databricks) is a session temporary table. `table` is a table in `materialize.schema`, dropped first, which any Spark runs and which fails without the schema. References read the stored name. | `configuration.md` |
| `DATA-MATERIALIZE-POLICY` | Materialization is a single cost-driven policy `materialize.mode = all|costly|none` (default `costly`). | `configuration.md` |
| `DATA-EXPORT` | The engine outputs results in the CQL-declared data model. Report compilation is downstream. A resource value has no lineage field: its identity is its type and its own `id`. The type is the define's declared type, or, in a list of mixed types, the type the engine's handle for each element holds beside its `__choice` tag. | `data-contract.md` |
| `DATA-SCHEMA-CONTRACT` | Lowering reads schema from `Encoding(typeOf(node))`, never a live frame. | `data-contract.md` |
| `DATA-MODEL-SEAM` | External data models resolve through one generic seam. FHIR R4 is first implementation. | `data-contract.md` |
| `DATA-MODEL-STATIC-STRUCT` | A resource is a typed struct, `resource`, never a `VARIANT` or a JSON string, so a query reads only the struct fields it navigates. A heterogeneous choice rides the flat struct carrier (`EMIT-SQL-FLAT-CHOICE`). | `data-contract.md` |
| `DATA-MODEL-SUBSET` | The compiler types CQL against a superset of FHIR R4, and each bound relation returns a subset of it, its shape, as the `resource` struct. The compile checks each shape when it reads the request, and a retrieved type with no shape fails the compile (`BIND-CONTRACT`). | `data-contract.md` |
| `DATA-MODEL-SCHEMA` | The stock shape, the subset of the superset (`DATA-MODEL-SUBSET`) the reshape and the deploy's population lander write and `/resource-schema` serves, is FHIR R4 JSON with fields left out, never moved or renamed, and no depth cap: primitives → scalars. `0..*` → array. `value[x]` → one typed slot per type. `extension` on resources only, one nested level, one slot per open value type. `modifierExtension` the nested shape on a resource, `url` only on a backbone. `contained` left out. | `data-contract.md` |
| `DATA-MODEL-CUTS` | In the stock shape (`DATA-MODEL-SCHEMA`) each type loop is cut at one committed edge, where the target type loses the field that closes the loop: `Identifier.assigner` (a Reference without `identifier`) and `Extension.extension`. Every other datatype has one stock shape. A loop not in the list fails building the stock shape, naming the edge. The cuts are not compile rules. | `data-contract.md` |
| `DATA-PATH-IN-SCHEMA` | Navigating to an element that FHIR R4 defines but the bound shape leaves out fails the compile, and the error names the path as not in this environment. | `data-contract.md` |
| `DATA-NO-EMPTY-STRUCT` | A complex type that keeps no fields is omitted, not emitted as field-less `STRUCT<>`. | `data-contract.md` |

## TYPE: FHIR Result Typing and Static Schema

| id | statement | source |
|----|-----------|--------|
| `TYPE-FHIR-MODEL` | FHIR result typing derives from static FHIR R4 element model. `typeOf` is precise at leaves, no `AnyType`. | `data-contract.md` |
| `TYPE-OFFLINE-COMPILE` | Typing + lowering perform zero Spark round-trips. Heterogeneous `Choice` members reconstructed from static model. | `data-contract.md` |
| `TYPE-VARIANT-SCHEMA-ON-READ` | `FhirSchema.rawResourceSchema` is the oracle for a resource's physical struct schema, and lowering reads that schema in place of a live frame (`DATA-SCHEMA-CONTRACT`). | `data-contract.md` |

## BUILD-FHIR: Build-Time Code Generation

| id | statement | source |
|----|-----------|--------|
| `BUILD-FHIR-CODEGEN` | FHIR model code-generated at build time from vendored FHIR R4 XSDs (deterministic + incremental). | `data-contract.md` |
| `BUILD-MODEL-EXTENSIONS` | Each supported CQL model's extension values (url and value type) are generated at build time from that model's model info, and an extension value is read from the `value[x]` slot for its type. | `data-contract.md` |
| `BUILD-MODEL-VALUE-TYPES` | A model type the model info bases on System.DateTime (QI-Core `NotDoneRecorded`), System.Concept (QI-Core `DoNotPerformReason`) or System.String (QI-Core `ServiceRequestStatus`) is generated at build time, and a value of it is a DateTime, a Concept or a String, as the data holds it. | `data-contract.md` |

## TECH: Technology Choices

| id | statement | source |
|----|-----------|--------|
| `TECH-SCALA` | Scala for engine core (Java fallback. Python only as user API). | `compiler-internals.md` |
| `TECH-TOOLCHAIN` | Toolchain pinned to DBR 18 floor: Spark 4.1.2, Scala 2.13.16, JDK 17, Gradle. | `../README.md` |
| `TECH-ELM-INPUT` | CQL is public API. Translates CQL→ELM in-process. ELM is internal seam, not contract. | `compiler-internals.md` |
| `TECH-REUSE` | Reuse CQL→ELM front end + tests. Reimplement runtime/operators. Integrate (don't build) expansion. | `compiler-internals.md` |
| `TECH-SEMANTIC-LIB` | Standalone, versioned semantic library from native Spark expressions. UDFs a costed escape hatch. | `compiler-internals.md` |
| `TECH-LOWERING-TARGET` | Lower to Spark SQL script (text) emitted by engine, run via `spark.sql`. | `compiler-internals.md` |
| `TECH-SPARK-MAP` | Defined mapping of engine needs to Spark mechanisms. | `compiler-internals.md` |
| `TECH-DETERMINISM` | No reliance on hashmap order, wall clock, or unstable shuffles. Record engine/version/config with output. | `compiler-internals.md` |
| `TECH-CONFIG` | Configuration is an immutable object supplied at environment level, frozen into `Env`. | `configuration.md` |
| `DEBUG-PLAN-DUMP` | Debug-only switch (`-Dcqldatabricks.dumpDir`) dumps lowered library's optimized artifacts per fixture. | `configuration.md` |
| `DEBUG-SQL-BARRIER` | Dump makes materialization barriers visible in assembled SQL and appends each barrier's defining subplan. | `compiler-internals.md` |

## CONF: Conformance and Testing

| id | statement | source |
|----|-----------|--------|
| `CONF-GATES` | Four required CI gates, all green to ship. | `conformance.md` |
| `CONF-GATE-OPERATOR` | Gate 1: per-operator conformance against `cqframework` suite + hand cases. | `conformance.md` |
| `CONF-GATE-PROPERTY` | Gate 2: property-based differential over nullable/interval/quantity/choice vs Java CQF engine. | `conformance.md` |
| `CONF-GATE-MEASURE` | Gate 3: whole-measure differential against Java CQF engine, patient-by-patient. The corpus measures are written for this repository, and the measurement period is passed to both engines as a run-time parameter, never patched into the CQL. | `conformance.md` |
| `CONF-MEASURE-LINK` | Multi-library eCQM flattened into one self-contained library before lowering. | `conformance.md` |
| `CONF-GATE-SCOREKEY` | Gate 4: whole-measure scorekey diff: engine per-patient population membership reduced to MeasureReport count must equal answer key. The answer key is hand-written per patient for the repository's own measures, not a published MeasureReport. | `conformance.md` |
| `CONF-GOLDEN-PLAN` | Golden snapshots surface optimizer/normalization changes as code-review diffs. | `conformance.md` |
| `CONF-REF-DEVIATION` | A divergence from Java CQF reference admissible only as DECLARED, JUSTIFIED deviation on the fixture, or for a measure in its `answer-key.json`. | `conformance.md` |
| `CONF-REF-EVERY-SUBJECT` | The reference evaluates every subject a run gives it. A subject it cannot evaluate fails the run, naming the subject and the error. Every caller of the reference applies this rule, the scale harnesses included. | `conformance.md` |
| `CONF-GATE-EMIT-INVARIANT` | Server-free, data-free type invariants on emitted SQL of every measure. | `conformance.md` |
| `CONF-PERF-TIME` | Perf gate on CPU-vs-wait timing model. | `conformance.md` |
| `CONF-PERF-BARRIER-DETAIL` | Extends perf-time to barrier granularity. | `conformance.md` |
| `CONF-GROUND-TRUTH` | Reference in-memory providers live in `:compiler:cqf`, the conformance oracle. | `conformance.md` |
| `CONF-TESTDATA` | Test data: synthetic FHIR + measure decks + targeted edge fixtures. Measure decks are written for this repository. | `conformance.md` |
| `CONF-REF-ANSWER-KEY` | Spark-free gate scoring Java CQF reference against each measure's hand-written `answer-key.json` (per patient, per population), the same key `CONF-GATE-SCOREKEY` reads. A mismatch fails rather than cancels. | `conformance.md` |
| `CONF-MEASURE-DISCOVERY` | The measure gates discover the corpus measures. None is listed in code. A measure is a directory `data/measures/<library>/` holding one `<Type>.ndjson` per resource type and an `answer-key.json` that names the library, its version, its measurement period and its populations (population define to population code), and may list the measure's declared deviations (`CONF-REF-DEVIATION`). The include closure comes from the translated ELM. Adding or removing a measure changes no spec. | `conformance.md` |
| `CONF-REF-PROFILE` | Reference retrieve provider honors a retrieve's PROFILE against `meta.profile`. | `conformance.md` |
| `CONF-RELATIONAL-RATCHET` | Under `lowering = relational`, the differential, operator, measure-score, included-reuse, and pipeline gates read `relational-ratchet.txt`, which lists the cases expected to fail. A listed case that passes fails the run, an unlisted case that fails fails the run, and a refused construct is a failure, not a skip. CI runs these gates under the default lowering and again under `arrays` until the arrays lowering is removed. | `conformance.md` |
| `CONF-VERIFIER` | Verifier passes assert post-conditions between compiler stages in test/debug builds. The check that no unmodeled ELM reaches Normalize runs after Load in every build. | `conformance.md` |
| `CONF-TEST-CONVENTIONS` | Conventions for writing tests. | `conformance.md` |
| `CONF-TEST-LAYERS` | Tests tiered by Spark dependency: L1 semantic / L2 plan-shape / L3 result-equivalence / L4 scale. | `conformance.md` |
| `CONF-CONNECT-PORT` | One build property sets the local Spark Connect server's port and the tests' default endpoint, so two checkouts or sessions on one machine run separate servers that never stop each other. | `conformance.md` |
| `CONF-PERF-STATEMENT-LIMIT` | A differential run fails, naming the statement, when one statement or one define read takes longer than a set limit at corpus size (default 10,000 ms): it is planning or running far more than its rows need. | `conformance.md` |
| `CONF-RUN-TIME-LIMIT` | No statement and no run of the conformance harness takes longer than five minutes. A limit hit fails the run with what ran and for how long, and it is never retried. The limit is never raised. | `conformance.md` |
| `CONF-GATE-STRUCTURE` | The structure census lowers every corpus fixture and measure without running it, and reports the size and shape of each entry. With `-Dcqldatabricks.structureGate=true`, an entry with a UDF call, or with a lambda or higher-order call that is not a fold, fails. | `conformance.md` |
| `CONF-GATE-GROWTH` | Generated CQL families of size N are lowered and run for N = 1, 2, 4, 8, 16, and 32. A family stops at the first N that reaches a limit, and with `-Dcqldatabricks.growthGate=true`, a family that stops fails. | `conformance.md` |
| `CONF-GATE-NO-OPTIMIZATIONS` | The relational differential runs a second time with the optimization list empty (`ARCH-OPTIMIZATION-OPTIONAL`), in `NoOptimizationsDifferentialSpec`. Every fixture gives the reference's answers and stays within every hard limit. | `conformance.md` |
| `CONF-GATE-WAREHOUSE-PLAN` | On a Databricks SQL warehouse, each statement the relational lowering emits for the let-chain fixture plans within one minute, and no statement runs past the five-minute limit (`CONF-RUN-TIME-LIMIT`). | `conformance.md` |
| `CONF-REFERENCE-SQL` | Hand-written reference SQL for chosen defines of the stress measure (`StressPatterns`), written from this repository's own CQL and the CQL, FHIR and QI-Core specifications only, matches the CQF reference for each subject and is the yardstick for the compiler's statements and bytes for each such define. Twice the reference's is the budget, reported and not asserted. `ReferenceSqlSpec` checks the answers and records each file's statements and bytes. | `conformance.md` |
| `CONF-RUN-CLEANUP` | A differential run removes every view and cached table it creates, whether it passes or fails, and the test JVM releases its Connect session when it exits. | `conformance.md` |
| `CONF-SPARK-CONNECT` | Tests and production drive Spark through Spark Connect client. | `conformance.md` |
| `CONF-SCALE-REMOTE` | Same Connect client targets always-on/serverless Databricks endpoint for warm loop and L4 scale. | `conformance.md` |
| `CONF-SCALE-FIXTURE-DATA` | The fixture scale harness runs each fixture over its own data, replicated with new ids. It keeps everything else the corpus gives the fixture: its terminology, its data views' shapes and root columns, and its declared deviations (`CONF-REF-DEVIATION`), each given to every replica of its subject. A fixture at scale differs from its differential run only in the number of patients. | `conformance.md` |

## BIND: Data Binding and the Adapter Layer

| id | statement | source |
|----|-----------|--------|
| `BIND-CONTRACT` | A data relation returns the `resource` struct, a subset of FHIR R4 for its type, and may also return the root columns `patient_id` (a string or an integer), `min_date`, and `max_date` (dates). The compiler refuses any other root column and any engine `__*` column. | `data-contract.md` |
| `BIND-PREFILTER` | A relation that returns `min_date` and `max_date` lets the engine prune rows on them before the exact date test. The two columns must cover every date in the record, and the retrieve's own date test decides each row. | `data-contract.md` |
| `BIND-RELATION` | A data resolver answers each call site with a relation that locates the rows and has no field mapping: a table, a volume folder, or a DataFrame. A DataFrame works on Spark only, and nothing is materialized. | `data-contract.md` |
| `BIND-RETRIEVE-REQUEST` | A resolver bound per site receives one `RetrieveRequest` for each retrieve call site. The relation it returns must hold every resource of `fhir_type` that matches the request, because a relation that misses one gives a wrong result with no error. | `data-contract.md` |
| `BIND-CALL-SITE` | The compiler reports each call site from `describe` and binds it from the compile request. It never calls a resolver, reads a catalog, or knows of environments, users, or results, and a site with no relation fails the compile, naming the site. | `data-contract.md` |
| `BIND-PUBLISHED-VIEW` | A run binds each role of its environment to that role's relations, by name. A data schema whose tables all keep the `data` role binds by rule in one compiler call, and any other binding translates the CQL twice. | `data-contract.md` |
| `BIND-DISCOVER-MEASURE-FACTS` | `Corpus.discover()` returns each measure's facts from its FHIR `Measure`, which are scoring, improvement notation, subject, basis, strata, libraries, and definitions. A code from another system, or a fact the Measure does not declare, is null. | `../client/src/cql_databricks/data_bindings/README.md` |
| `BIND-RESHAPE` | One reshape turns FHIR data into the `(patient_id, resource)` contract. The volume and DataFrame resolvers, the published views, and the deploy all use it, and no SQL text is taken from a caller. | `data-contract.md` |
| `BIND-SCHEMA-CHECK` | A source is checked against the model before it is bound or published. The check reports every problem at once, and a source with an ERROR finding is refused. | `data-contract.md` |
| `BIND-PUBLISH` | `publish_data_source` writes one view per type in a `data` schema, and it returns a plan with the SQL and every check finding. `run()` refuses the plan when any finding is an ERROR. | `data-contract.md` |
| `BIND-PUSHDOWN` | Engine computes each retrieve's statically known predicates and parameters as its `RetrieveRequest` (`BIND-RETRIEVE-REQUEST`), for a resolver to choose a relation by. A relation takes no arguments: the compiled plan applies the filters above it, and Catalyst pushes them into the scans under a view. | `data-contract.md` |
| `BIND-CAPABILITY` | Pushdown is optimization not correctness. A resolver honors as much of the request as it can and the engine re-applies every filter. | `data-contract.md` |
| `BIND-TERMINOLOGY` | Value sets enter through `TerminologyProvider.expand` as pre-expanded, version-pinned tables. | `data-contract.md` |
| `BIND-ESCAPE` | Hand-written JVM `DataProvider` remains a supported power-user escape hatch. | `data-contract.md` |
| `BIND-DESCRIBE-RETRIEVES` | Compiler computes scan contract: per scan the owning define, resource type, profile constraint, code property, filter, date filter. | `data-contract.md` |
| `BIND-CONCEPTMAP` | Local→standard terminology translation via FHIR `ConceptMap` table. | `data-contract.md` |
| `BIND-CONCEPTMAP-PREIMAGE` | Predicate pushdown through ConceptMap: join value-set's standard codes to map's target, take source codes as scan filter. | `data-contract.md` |
| `BIND-STD-SCOPE` | Standards reuse is scoped as follows. `ConceptMap` and `FHIRPath` are adopted, and `StructureMap` and SQL on FHIR `ViewDefinition` are deferred. | `data-contract.md` |

## PIPE: Pipeline Plan Compile Surface

| id | statement | source |
|----|-----------|--------|
| `PIPE-SQL-DAG-REUSE` | `/compile-pipeline` lowers the whole measure once, then cuts the DAG at each materialized define into one dataset recipe. A durable plan cuts at every define (`materialize.mode=all`) and never at a shared retrieve read (`materialize.retrieves=none`), whose selection counts call sites across the closure. | `compiler-service.md` |
| `PIPE-DURABLE-IDENTITY` | Each durable recipe has one fingerprint over its query, its parameters, its upstream fingerprints, the identities of the data and terminology resolvers its compile binds, and the shape of each retrieved type. The client adds the value-set digests, and a durable compile that retrieves data with no data identity fails. | `compiler-service.md` |
| `PIPE-READS-SORTED` | A recipe's `reads` (published siblings it reads) is emitted sorted, not in walk order. | `compiler-service.md` |
| `PIPE-EMIT-SQL` | `/compile-pipeline` returns complete, deploy-ready SQL for each recipe in its `sqlFile` field (`CREATE OR REFRESH MATERIALIZED VIEW`), so it runs with no runtime compile. | `compiler-service.md` |
| `PIPE-RUNTIME-COMPILE` | `cql()` compiles CQL to Spark SQL at run time. The compile service returns a SQL script for the library, and the client runs its statements in dependency order with `spark.sql` (`EMIT-SQL-EXECUTE`). No pipeline is deployed ahead of the run. | `compiler-service.md` |
| `PIPE-READ-DATASET` | A materialized retrieve read is published as its own dataset recipe, with no `reads`, named by its content: `read_<type>[_<filter>]_<hash8>`, the first 8 hex digits of a SHA-256 over the read's identity. It is ordered before the define recipes. | `compiler-service.md` |

## EMIT: Emit and Interchange Surface

| id | statement | source |
|----|-----------|--------|
| `EMIT-DUAL-BACKEND` | The compile pipeline lowers a measure into one shared dataset graph, and each deployment runs that graph in its own runner. | `compiler-service.md` |
| `MATERIALIZE-SINK` | Cost model decides what to materialize. Pluggable sink seam decides where. | `compiler-service.md` |
| `EMIT-SQL-EXECUTE` | The SQL run path: execute each compiled statement via `spark.sql` in dependency order. | `compiler-service.md` |
| `EMIT-SQL-ANSI-MODE` | The client runs compiled statements only on a session with ANSI mode on. It reads `spark.sql.ansi.enabled` before the first statement and refuses, naming the setting, when it is not `true`. | `../client/docs/calculation-architecture.md` |
| `EMIT-SQL-LITERAL` | A string the compiler or the client writes into SQL is one single-quoted literal holding the same characters: a backslash is written `\\` and a quote `\'`, since Spark reads backslash escapes and reads a doubled quote as two adjacent literals joined (`'it''s'` is `its`). This holds for a CQL string literal with any of its escapes, a code, a display, a parameter value, a tuple element name, a define name and a tag value. | `compiler-service.md` |
| `EMIT-INTERCHANGE` | What crosses a boundary is CQL+ELM package, never compiled artifact (bound to sender's catalog). | `compiler-service.md` |
| `EMIT-INSPECT` | A caller inspects a compile through `CqlQuery.elm()` and `CqlQuery.describe()`, and through the SQL that a compile returns, without a Spark session. | `compiler-service.md` |
| `EMIT-DATA-CONTRACT` | Emit target binds to FHIR-in-Delta layout + valueset-as-table convention. | `compiler-service.md` |
| `EMIT-SQL-TEMPORAL-UDF-OPAQUE` | Each repeated CQL temporal operator lowers to one opaque JVM catalog-UDF call. | `compiler-internals.md` |
| `EMIT-SQL-FLAT-CHOICE` | Heterogeneous-union alias's discriminated struct flattened to top-level demand-pruned slots. | `compiler-internals.md` |
| `EMIT-SQL-QUANTITY-UDF` | ELM `ConvertQuantity` with runtime source unit lowers to `cql_convert_quantity` UDF. | `compiler-internals.md` |
| `EMIT-SQL-MEMBERSHIP-EQUIJOIN` | Value-set membership on retrieve-scan path lowered as EQUI-join. | `data-contract.md` |
| `EMIT-UDF-QUALIFY` | Qualify every emitted `cql_*` UDF call as `<schema>.cql_fn(…)` when needed (not done by default. Opt-in per client). | `data-contract.md` |
| `EMIT-DESCRIBE-ENCODING` | `describe` publishes het-Choice carrier ENCODING and per-resource DEMAND. | `compiler-internals.md` |
| `EMIT-DESCRIBE-RETRIEVE-TYPES` | `describe` lists every resource type the library retrieves, sorted, including a retrieve that navigates no field and the context's own retrieve. Empty for data-free CQL. A caller binds exactly the data a run needs (`CLIENT-DATA-RESOLVER`). `describe` also lists every call site with its id and context (`BIND-CALL-SITE`). | `compiler-service.md` |
| `EMIT-ROOT-INDEPENDENT` | A define's emitted SQL, recipe name, and materialization are the same whichever library is the root, so a library that includes another reuses the included library's stored results. The pipeline compile names each define by its owning library and version. | `compiler-service.md` |
| `EMIT-SQL-RETRIEVE-DEMAND-BOUND` | Retrieve's scanned resource bounded by DEMAND, not resource width. | `compiler-internals.md` |

## BUILD: CQL Builder, Modules, Client, and Compile Service

| id | statement | source |
|----|-----------|--------|
| `BUILD-CLIENT-NAMESPACE` | `cql-databricks` ships `cql_databricks.compiler`, `cql_databricks.data_bindings`, `cql_databricks.resolvers` and `cql_databricks.result`. | `../../docs/architecture.md` |
| `CLIENT-PACKAGE-SPLIT` | `cql_databricks.compiler` is the client of the stateless compiler: building, compiling and running a query, binding it, and the notebook surface. Everything a run reads and writes through is `cql_databricks.resolvers`: the resolver interfaces and `Resolvers` (`CLIENT-RESOLVERS`), the shipped data, terminology and knowledge resolvers, the environments and `EnvironmentResolver` (`CLIENT-ENVIRONMENT-RESOLVER`), and the value-set digest (`CLIENT-RESOLVER-IDENTITY`). The Delta result resolver and store are `cql_databricks.result.store`. Resolver names are imported from `cql_databricks.resolvers` only. `cql_databricks.compiler` does not re-export them. | `../../docs/architecture.md` |
| `BUILD-CLIENT-SCOPES` | The client holds `compile`, `run` and `materialize` (`cql_databricks.result`). Its mode is fixed when constructed. The resolvers a compile binds are resolved at each compile (`CLIENT-RESOLVERS`). | `../../docs/architecture.md` |
| `BUILD-MODULES` | Gradle projects: `compiler/{core,service,server,runtime}`, conformance, `common`, cql-databricks Python. | `../README.md` |
| `BUILD-COMPILE-SERVICE` | Compiler-service logic + OSS host live in-repo. `/compile-sql`, `/compile-pipeline`, `/describe`. | `compiler-service.md` |
| `BUILD-COMPILE-LINK` | Compile endpoints accept the root and its dependency libraries in `knowledge` (`BIND-CALL-SITE`), each ELM or CQL, and flatten them via `LibraryLinker`. The caller resolves the include closure from the registry and sends it on each compile request. The linked library records each merged name's owning library and version (`Library.owners`). | `compiler-service.md` |
| `BUILD-CLIENT` | Python `cql-databricks` exposes `cql(library, target, boundaries)` + `load_library` + provider. | `compiler-service.md` |
| `BUILD-RESOLVE` | Client resolves every setting by one precedence: explicit arg → spark.cqldatabricks.* → CQL_DATABRICKS_* env → compiled-in default → fail. No setting is discovered: the data a run reads is chosen at compile time by its environment or the resolvers passed in (`CLIENT-ENVIRONMENT`). Serverless refuses to set a custom Spark conf key (`CONFIG_NOT_AVAILABLE`), so notebooks and Jobs pass settings as `connect()` keywords or env. A new setting gets a keyword and an env var, never a `spark.cqldatabricks.*` key. | `compiler-service.md` |
| `BUILD-TYPE-METADATA` | Define's declared result type is authoritative metadata, distinct from physical columns. | `compiler-service.md` |
| `BUILD-VERSION-PIN` | Deployed pipeline compiles against pinned compiler + terminology version. | `compiler-service.md` |
| `BUILD-CLIENT-SESSION` | Session holds endpoint/auth/resolvers/context/data-model and barrier storage (`materialize.as`, `materialize.schema`) resolved through BUILD-RESOLVE. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-SESSION-PARAMETERS` | Client session may set parameter values once, for every query. Service applies only those the library declares. | `compiler-service.md` |
| `BUILD-CLIENT-QUERY` | `cql(source)` returns lazy `CqlQuery` handle. `source` is raw CQL/ELM/resource path or bound `Library`. `exec` with one target sends it as `target`. Any other `exec` sends the defines it evaluates as `targets`. `/compile-sql` compiles exactly the `target` or `targets` and what they read, with or without dependency libraries. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-OBSERVATION` | `exec` of a measure observation function runs it as a define named after the function, which observes the population less its exclusions. A target that is any other function, or a stated population the library does not declare, is refused. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-POPULATIONS` | `exec()` with no targets defaults to measure population defines. | `../client/docs/calculation-architecture.md` |
| `BUILD-LIBRARY-PROVIDER` | Library source resolution is client-side seam. OSS ships `FileLibraryProvider` over search path. | `../client/docs/calculation-architecture.md` |
| `BUILD-RESOLVE-COMPILE` | One resolution for every caller: `cql_databricks.compiler.resolve`. | `compiler-service.md` |
| `BUILD-CLIENT-COMPAT` | Client↔service wire tolerates added and omitted optional fields in both directions. Python surface append-only. A compile result without the per-define shapes the client reads (`EMIT-SQL-VALUE-COLUMN`) is refused, naming the upgrade. | `compiler-service.md` |
| `BUILD-META` | Client returns first-class metadata: `describe(lib) → LibraryGraph`. | `compiler-service.md` |
| `BUILD-URL-KEBAB` | Every HTTP endpoint path lowercase kebab-case (no camelCase or underscores in path segments). | `compiler-service.md` |

## SVC: Compile Service, Notebooks, and Runtime Functions

| id | statement |
|----|-----------|
| `ACC-NAMESPACE-ALIGN` | Accelerator code under com.databricks.cql.platform with distinct product tokens. Engine rename to add com. Prefix is engine-led. |
| `SVC-API-HOST` | The Compiler Service provides a network endpoint hosting the engine's compile APIs via HTTP. |
| `SVC-BINDING-RUNTIME` | Data and terminology are bound at execution time in the client session, not at compile time. |
| `SVC-COMPILE-BATCH` | A durable preparation makes one compile-service request when its resolvers bind by rule, and two, `describe` and then the compile, with the same request, when one binds per site (`BIND-CALL-SITE`). It fetches nothing else from the compiler. Dependency ELM is retained and callers are identified explicitly. |
| `SVC-COMPILE-CACHE` | Process-local LRU cache for successful compilation responses, keyed by build, operation, and request content. |
| `SVC-COMPILE-ENDPOINT` | One HTTP endpoint for both interactive authoring compiles (translate, validate, plan, explain) and runtime compiles. |
| `SVC-COMPILER-IDENTITY` | Version identifier for the deployed compiler, published to signal when recomputation is needed after compiler updates. |
| `SVC-DISCOVERY-PLUGIN` | Databricks plugin that resolves the client's compiler discovery, using app naming convention and OAuth token exchange. |
| `SVC-EXCHANGE-RETRY` | The Databricks plugin's App token exchange retries `invalid_grant` with backoff for up to 3 minutes, logging one warning per retry with the error code only, then fails with the usual error. A workaround for an intermittent platform failure in Jobs. The generic exchange does not retry unless a plugin opts in. |
| `SVC-NOTEBOOK-CELL-LIBRARY` | A measure can be authored across notebook cells via a `%%cql` cell magic and mounted library directories. The declared cells belong to the Spark session (`CLIENT-SESSION-STATE`), not the Python process. A cell with a `library` header is its own library: a later cell `include`s it, and Python runs it with `cql(library="<Name>")`. A cell without one joins the session library (`SVC-NOTEBOOK-SESSION-SCOPE`). |
| `SVC-NOTEBOOK-CQL-MAGIC` | The `%%cql` cell magic declares its cell like a Python `def` and never runs it, and it takes no options. Running the cell compiles it first, so a CQL error fails in that cell and changes nothing. |
| `SVC-NOTEBOOK-LIBRARY-FOLDER` | A notebook mounts one or more directories of .cql files as its library source via `connect(library_path=...)`, each read as a folder location reads (`RUN-ADDRESS-LOCATION`). Library references resolve in one order, an overlay chain of knowledge resolvers (`CLIENT-RESOLVER-OVERLAY`): `%%cql` cells, then the mounted directories, then the environment's knowledge (`CLIENT-ENVIRONMENT`, `CLIENT-KNOWLEDGE-INCLUDES`). A library from the environment's knowledge resolves its includes there only. |
| `SVC-NOTEBOOK-RUNTIME-BIND` | Runtime bindings: discover UDF schema from the registry, rewrite serverless barriers, no `%scala` cell needed. |
| `SVC-NOTEBOOK-SESSION-SCOPE` | CQL with no `library` header joins one library per Spark session, and a later fragment sees the earlier defines unqualified. A fragment joins only when the whole library still compiles, and `reset(spark)` clears the session library. |
| `SVC-REF-PROVIDERS` | Supply reference-only DataProvider and TerminologyProvider to the compile service. |
| `SVC-RESOURCE-SCHEMA` | Compiler exposes POST /resource-schema to query the modeled structure of FHIR types. |
| `SVC-RUNTIME-UDF` | Deploy cql_* UC catalog and register on the runtime cluster as cluster-scoped libraries. |
| `SVC-RUNTIME-UDF-UC` | CQL operators register as UC Scala functions on serverless, SQL warehouses, and all compute types via manifest-derived DDL and dependencies staged in a runtime volume. The release contains the DDL as a template (`DEPLOY-RELEASE-ARTIFACTS`), which `scripts/deploy/register_uc_udfs.py` fills in and runs, so no deploy runs Gradle. |
| `SVC-SPLIT` | Authoring compile is Spark-free and interactive. Runtime compile is Spark-free and per-pipeline-update. |
| `SVC-STATELESS` | The Compiler Service is a pure function: no session, no user data, no state held between requests. |
| `SVC-ZERO-CONFIG-NOTEBOOK` | Open a notebook and run cql("...") with no configuration when a single deployment matches the default naming. |

## CLIENT: Client Sessions, Data Binding, and Knowledge

| id | statement |
|----|-----------|
| `CLIENT-ENVIRONMENT` | Every run is in exactly one environment, which is the set of Unity Catalog objects that the environment tags make members. An object belongs to at most one environment, and an environment that breaks a rule fails when a run resolves it, naming each rule. |
| `CLIENT-ENVIRONMENT-RESOLVER` | `EnvironmentResolver` finds environments, lists the rules that each breaks, and returns the default or a named environment with one resolver per role. Its result stores write the caller's own results to the draft schema and reuse the official ones. |
| `CLIENT-ENVIRONMENT-CACHE` | An App keeps the environments that each signed-in user can see for the life of its process, and it never hands one user's list to another. A list is found again after 300 seconds, when the user reloads the picker or the knowledge, and once when a name is missing. |
| `CLIENT-DISCOVERY-PARALLEL` | Discovery overlaps its lookups. `connect()` resolves the compiler App's endpoint while the environments are read in the background, and a failed discovery raises when a run first needs an environment, never at `connect()`. |
| `CLIENT-RESOLVERS` | Every dependency of a run reaches it through a resolver, with one interface per role: data, terminology, knowledge, and result. A run takes its `Resolvers` and no environment, and the interfaces live in the client core, which imports no platform SDK. |
| `CLIENT-DATA-RESOLVER` | Data reaches a run only through a `DataResolver`, which serves a schema by rule or answers each call site with a relation. A retrieved type that the resolver does not serve fails before the run, naming the type and the resolver. |
| `CLIENT-TERMINOLOGY-RESOLVER` | Value sets reach a run only through a `TerminologyResolver`, which reads pre-expanded, version-pinned `(valueset_id, version, system, code)` relations and never writes them. A value set that has only `compose` and no expansion fails, naming it. |
| `CLIENT-KNOWLEDGE-RESOLVER` | Libraries and measures reach a compile only through a `KnowledgeResolver`, which is consulted at compile time. A knowledge resolver only reads, and the include closure is resolved in one place in the client core. |
| `CLIENT-RESULT-RESOLVER` | Kept results are found through a `ResultResolver` and written through a `ResultStore`, and a resolver owns its whole lookup. A run never composes result layers itself, and a result is never written to a folder. |
| `CLIENT-SESSION-RESULTS` | `SessionResultStore(run)` keeps each computed result as a temporary table for the SQL session that `run` holds, so no other session finds it. Every statement runs on that session, never on a side connection. |
| `CLIENT-RESOLVER-READ-WRITE` | Reading and writing are separate interfaces. Code that reads takes a resolver (`DataResolver`, `TerminologyResolver`, `KnowledgeResolver`, `ResultResolver`). Writing is only on a result store (`ResultStore`), so writing through a read-only resolver is a type error, and `materialize` refuses a result resolver that is not a store before anything runs. One class may implement both. No resolver writes data, terminology or knowledge (`DEC-NO-CONTENT-PUBLISHING`): customers own their tables, and `BIND-PUBLISH` writes a view, never data. |
| `CLIENT-RESOLVER-OVERLAY` | `Overlay(dev, base)` composes two resolvers of one role. The first layer that has a type, value set, library, or result key serves it, and `base` is asked only for the keys that `dev` did not find. The overlay's `reusable` is false when any layer's is. |
| `CLIENT-RESOLVER-IDENTITY` | A kept result's fingerprint covers the identities of the data and terminology resolvers its compile binds, the shape of each retrieved type, and the codes of each value set it uses. An identity depends on what a resolver reads, never on who reads it, and a run with a non-reusable resolver is never kept or reused. |
| `CLIENT-KNOWLEDGE-INCLUDES` | `cql()` resolves a library's includes from the session's knowledge resolvers in the order of `SVC-NOTEBOOK-LIBRARY-FOLDER`: `%%cql` cells, then the mounted folders, then the environment's knowledge (`CLIENT-KNOWLEDGE-RESOLVER`). A library from the environment's knowledge resolves its includes there only. An include none of them holds fails, naming the library and version (`LANG-FHIRHELPERS-FROM-CONTENT`). |
| `CLIENT-INLINE-WAREHOUSE` | `run_inline` runs a CQL library on a SQL warehouse session and keeps nothing. It reads each define's kept result where one exists, creates a temporary view for each define not found, and drops every view and temporary table it created, including after a failed statement, but never a kept result. |
| `CLIENT-QUERY-REUSE` | `exec()` on Spark reads kept results in place of computing them when the client has a result resolver, the CQL declares a library, the data resolver is reusable, and the query is not a recompute. Nothing is written by a reuse. |
| `CLIENT-RESOURCE-SCHEMA` | The client exposes the compiler's FHIR model: `CqlClient.resource_schema(fhir_type=None)` returns each modeled type's `resource` struct as a PySpark `StructType` and DDL, and whether it is in the Patient compartment. It reads them from `/resource-schema` (`SVC-RESOURCE-SCHEMA`) once per client and never derives a schema itself. An unmodeled type raises, naming it. |
| `CLIENT-SESSION-RESET` | `reset(spark)` drops the temporary views the client registered for relations (`BIND-RELATION`) and the libraries `%%cql` cells declared, then the session record, and returns the session's resolvers to the environment's (`CLIENT-SESSION-RESOLVERS`). Safe to call twice. Define result views are left alone. |
| `CLIENT-SESSION-RESOLVERS` | `use_resolvers(data=, terminology=, knowledge=, results=)` sets the resolvers that a notebook's `cql()` calls and `%%cql` cells run through. Each role given replaces the environment's resolver for that role, and each role not given keeps the environment's. |
| `CLIENT-SESSION-STATE` | The `%%cql` cells are rows of one temp view, `__cqldatabricks_session`, in the Spark session, so they end with it. Reading with no Spark session finds nothing. Declaring a cell with none raises. The client writes no session conf. |
| `DATA-CHANGE-LOG` | A data source may declare a `change_data_log` relation of per-FHIR-type change timestamps. No compiler or client code reads it for result identity, which covers the resolvers and not the data (`CLIENT-RESOLVER-IDENTITY`). |
| `DATA-CHANGE-LOG-PERIODS` | A data source may declare a `change_log(parameters, changed_at)` relation to signal which evaluation periods changed. The compiler uses it to refresh only those periods. Without it, every open period refreshes every run. |
| `DATA-INSIGHT-EXTRACTION` | A curated declaration maps each (data model, resource type) pair to the elements worth surfacing, and an uncurated pair yields nothing. |
| `KNOWLEDGE-CORPUS-REFRESH` | Measure resources load on first access and stay cached. The corpus reloads only through the reload endpoint or on a restart. |
| `KNOWLEDGE-RESOLVE-API` | Measure/Library resolve through one resolver composing external content by reference, never by copy. The notebook client and the app resolve byte-identically from the environment's knowledge, feeding the returned closure ELM into the engine as `deps`. An include that pins a version resolves only to that version. Another version of the same name never stands in. A missing pin is reported unresolved. |
| `PERF-CLOSURE-TRANSLATE` | Include closure compilation passes each library only its own declared includes to the compiler, avoiding quadratic re-parsing of accumulated sources. |

## RUN: Durable Calculations and Results

| id | statement |
|----|-----------|
| `PIPE-BARRIER-HASH` | SQL hash per materialization barrier determines recompute scope. Compiler identity determines recompile scope. UDF identity provides third determinant covering runtime semantic changes. |
| `PIPE-CROSS-SCHEMA-QUALIFY` | When a pipeline's SQL references materialized views owned by different libraries, the BFF fully qualifies those references with `{catalog}.{schema}.{view}` before uploading, handling both `sql_file` (pipeline) and `query` (SQL warehouse). |
| `PIPE-RESULT-DERIVATIONS` | The client (`cql_databricks.result`) computes derived fields from base results (e.g., numerator flag, result type) during calculation rather than storing them separately. |
| `RUN-ADDRESS-LOCATION` | A library's address is `(location, name, version)`. The location is an environment's knowledge (`store:<catalog>.<schema>`), a folder (`folder:<path>`), or none, which means the run's own environment's knowledge. A calculation request records its location, so a reopen resolves from the same place. |
| `RUN-CLIENT-ASYNC-CHECKPOINTS` | Bound background tag work. Invalidate synchronously, respect completion ordering, drain on exit and propagate errors. |
| `RUN-CLIENT-CATALOG-CHECKPOINTS` | Store compact per-table UC success tags with computation-start time and fingerprint. Bulk discovery and synchronous invalidation. |
| `RUN-CLIENT-COMPLETION` | Publish reuse evidence only after successful physical write. Reject partial results, separate execution state from discovery. A reused result is not pinned to the generations of the results it read. Freshness is the data source's (`DEC-RESULT-IDENTITY`). |
| `RUN-CLIENT-DURABLE` | Durable materialization is explicit and caller-authorized. Ordinary notebook execution retains its released behavior. |
| `RUN-CLIENT-TARGET-CLOSURE` | `materialize`, `resolve_results`, `request_key` and `prepare_calculation` compile the durable pipeline for the defines their targets read, not the whole library, so a define no target reads, refused or not, fails no target. A target named with an included library compiles the whole library. Each recipe and fingerprint is the one the whole library gives (`EMIT-ROOT-INDEPENDENT`). A refusal names the define it came from. |
| `RUN-CLIENT-LIFECYCLE` | Automatic successful-computation-age expiry replaces manual archive. Private and published storage have separate lifecycles. |
| `RUN-CLIENT-MEASURE-SCORE` | The client scores a measure with `cql_databricks.result.insights.score`, so the Specification Explorer, the agent, and a notebook report one score. Population defines are counted as written, and only the score applies the HL7 CQF Measures population cascade. A continuous-variable measure with no declared observation is reported unsupported, never approximated. |
| `RUN-CLIENT-OPTIMISTIC` | Trust completion metadata and owner-serialized writes. Actual SQL errors propagate instead of defensive verification. |
| `RUN-CLIENT-PARALLEL-DEFINES` | A run decides every define first, then computes each define as soon as the defines it reads have finished, with up to 4 statements in flight by default. The first failure cancels every statement still running, and each cancelled define is reported with the decision `cancelled`. |
| `RUN-CLIENT-PUBLISHED` | The environment's `results` is official by construction, so whoever the implementer grants write access to decides what it holds. Whoever writes it must read the data unfiltered, since the client does not check for row filters or column masks. |
| `RUN-CLIENT-REFRESH` | Refresh a calculation in the same Delta table, retain only current completion, preserve pinned versions within retention. A calculation is not owner-scoped: its identity leaves out the owner (`RUN-CLIENT-RESULT-IDENTITY`). |
| `RUN-CLIENT-REFRESH-RESUME` | Explicit recompute saves one UTC computed-since cutoff. Retries reuse matching defines completed since it. |
| `RUN-CLIENT-REQUEST-REOPEN` | Reconstruct the request, batch compile, discover UC completion tags. Current-table reads use caller grants. |
| `RUN-CLIENT-RESULT-IDENTITY` | A result's identity, and the fingerprint digits in its table name, is one hash of the identity format version, the define's emitted SQL, the parameter values it uses, the identities of the defines it reads, the identities of the data and terminology resolvers bound, the shapes of the types retrieved, and the codes of the value sets used. The destination, the user, the compiler version, and the names are not part of it. |
| `RUN-CLIENT-RESUME` | Extend calculations in the same session and resolve authorized results in new sessions without depending on Python objects or caches. |
| `RUN-CLIENT-REUSE` | Completion metadata and matching inputs govern reuse. Skip if computed and recompute are the only modes. |
| `RUN-CLIENT-SESSION-REUSE` | A SQL warehouse session is held like a Spark session, and its holder keeps it open across statements, runs, and measures, so the runtime functions' sandbox starts once per session. A second concurrent run by the same user shares it, and a held connection idle over 60 seconds is checked before its next statement. |
| `RUN-CLIENT-TABLE-NAMES` | Result tables are named `<library>_<define>_<first 16 fingerprint hex digits>_<first 8 hex digits of the SHA-256 of the writer's principal name>` (`RUN-CLIENT-RESULT-OWNERSHIP`): lowercase, digits and single underscores only. |
| `RUN-CLIENT-WAREHOUSE-CONNECTOR` | Every SQL statement the repository sends to a SQL warehouse goes through `WarehouseSession` (`databricks-sql-connector`), and nothing calls the Statement Execution API. Rows come back typed, as Spark's do, and a statement still running after 30 minutes fails (`STATEMENT_TIMEOUT`). |
| `RUN-NOTHING-TO-DO` | A run is skipped only when no barrier SQL changed and every result table exists and is current. |
| `RUN-READ-BARRIER` | A filtered retrieve becomes a materialized barrier with its own table, task and content-addressed name. |
| `RUN-RECOMPUTE-OVERRIDE` | Setting `recompute: true` on a run request forces full evaluation of the entire closure regardless of cache state. On the local engine, `cql()` with `recompute=True` reads no kept result (`CLIENT-QUERY-REUSE`). |
| `RUN-SCHEMA-NAME` | Result table names encode library and data source. Multiple evaluations can write into one schema under distinct result tables addressed by evaluation ID. |

