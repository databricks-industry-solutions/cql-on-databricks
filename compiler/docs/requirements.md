# Compiler Requirements

The compiler's requirements, including its client (`cql-databricks`). Requirements that span features, and the rule for where a requirement lives, are in [`docs/requirements.md`](../../docs/requirements.md). IDs are mnemonic and decoupled from document section numbers. The one-line statement here is the index entry. The source column names the topic doc that explains the requirement, relative to this folder. Cite IDs per `PROC-CITE-REQ`. To add or change a requirement, update both its topic doc and this table.

## CORE: Non-Negotiable Product Invariants

| id | statement | source |
|----|-----------|--------|
| `CORE-FAITHFULNESS` | Faithfulness over speed. A fast wrong answer fails certification. | `../README.md` |
| `CORE-NO-SILENT-MISLOWER` | Unsupported constructs fail loudly at compile time, never a plausible-but-wrong plan. | `../README.md` |
| `CORE-DETERMINISM` | Same ELM + data + engine version ⇒ identical output. | `../README.md` |
| `CORE-ISOLATE-ANOMALY` | One patient's data anomaly never fails the batch (per-row results, as the specification defines them). | `../README.md` |

## LANG: CQL Semantics

| id | statement | source |
|----|-----------|--------|
| `LANG-3VL` | Every boolean-producing operator routes through three-valued logic. No bare Spark booleans. | `transforms.md` |
| `LANG-EQUIV` | `~` normalizes per type in one place. String normalizes case and whitespace per character. `distinct` and list `in` use equality, not equivalence. | `transforms.md` |
| `LANG-EQUIV-RESOURCE` | `=`, `!=`, `~`, and `!~` of two FHIR resources of one type compare their ids, case and all. The data holds one resource of a type per id, so two resources are equal, and equivalent, when they are one resource. Equal of a null resource is null. Equivalence is true of two nulls and false of one. | `transforms.md` |
| `LANG-LIST` | CQL lists are ordered and allow duplicates. Default `Relation` encoding has an `__ordinal` column. | `transforms.md` |
| `LANG-LIST-NULL` | A retrieve yields an empty list, never a null one. Other list defines can be null, and `LANG-LIST-NULL-STATE` says which consumers observe the difference. | `transforms.md` |
| `LANG-LIST-NULL-STATE` | A list's null/empty/non-empty state is distinguished only for observing operators. Every other consumer conflates null and empty. | `transforms.md` |
| `LANG-AGGREGATE-FUNCTIONS` | The CQL aggregate functions (`Sum`, `Min`, `Max`, `Avg`, and the rest) reduce a list per CQL: nulls ignored. Null for an empty or all-null list except `Count` (0), `AllTrue` (true), and `AnyTrue` (false). CQL ordering for `Min`/`Max`. Quantity units converted. | `transforms.md` |
| `LANG-INTERVAL` | Temporal comparisons are precision-aware, and interval operators follow the CQL Reference. An interval whose low and high are both null is null, and two intervals of points are equal when their starts and ends are equal. | `transforms.md` |
| `LANG-INTERVAL-UNCERTAINTY` | A duration, difference or age whose operands are at least as precise as its unit is one value. One whose operand is less precise is an uncertainty interval: a comparison or `in` with it is true or false only when every value agrees, else null, and a define that returns it gives null (`DEC-UNCERTAIN-INTEGER`). | `transforms.md` |
| `LANG-INTERVAL-PRECISION` | An interval relation or a point comparison naming a precision (`during day of`, `overlaps before day of`, `before day of`, `on or after day of`, `starts day of`) truncates both operands to it before comparing. | `transforms.md` |
| `LANG-DATETIME-COMPONENT` | `year from` and the other component extractors return one component of a date, time or date-time, null when less precise. | `transforms.md` |
| `LANG-DATETIME-OFFSET` | A date-time with no offset takes the run's evaluation offset. A comparison, an ordering, or a duration moves a date-time with its own offset to the evaluation offset first, when the value has hour precision or finer. | `transforms.md` |
| `LANG-EVALUATION-OFFSET` | A run's `evaluation.offset` is `+hh:mm` or `-hh:mm`, at most 14 hours, and `+00:00` by default. Any other form fails the compile. | `transforms.md` |
| `LANG-PARAM-INSTANT` | A parameter override binds at the precision its declared type calls for. | `transforms.md` |
| `LANG-PARAMETER` | CQL parameters bind to declared defaults or explicit overrides. The compiler inlines bound values as literals. An override may name any parameter of the linked library before it is pruned to the targets, and naming any other fails the compile. | `transforms.md` |
| `LANG-QUANTITY` | Quantities are `(value, unit)` structs. Arithmetic/comparison require UCUM conversion. A FHIR quantity's unit is its code, else its unit, with a UCUM duration code read as its calendar unit (`d` is `day`), as FHIRHelpers 4.0.1 `ToQuantity` reads it. | `transforms.md` |
| `LANG-INSTANCE` | ELM `Instance` types as their declared `classType` lowered to matching canonical structs. | `transforms.md` |
| `LANG-TERMINOLOGY` | Value-set membership is a broadcast/bloom semi-join over pre-expanded tables. Expansion is external. A Concept is held as the CodeableConcept struct FHIRHelpers' ToConcept keeps, so a conditional may give a Concept. | `transforms.md` |
| `LANG-VALUESET-VERSION` | A membership test reads one expansion of its value set, the pinned version or, for an unpinned value set, the only version it holds. A run fails when the relation lacks the pinned version, when an unpinned value set holds several versions, or when no relation holds the value set. | `transforms.md` |
| `LANG-CHOICE` | `Choice<…>` is a discriminated struct mirroring FHIR `value[x]`. First-class everywhere. | `transforms.md` |
| `LANG-CHOICE-MODEL` | A `value[x]` slot is tested or projected only on an element that is a choice of its own type, as the model says. The `low` and `high` of a choice value are those of its interval member, and null for a member with no bounds. | `transforms.md` |
| `LANG-CHOICE-RESOURCE` | A heterogeneous `Choice` may range over distinct FHIR resource bodies (union aligned into one Choice-tagged relation). | `transforms.md` |
| `LANG-CONTEXT` | Context maps to a grouping key. Context is extensible, not hardcoded. | `transforms.md` |
| `LANG-CONTEXT-DEFAULT` | Context resolves to the request's explicit context, else to the library's declared context, else to `Unfiltered`. | `transforms.md` |
| `LANG-RUNTIME-COND` | CQL runtime conditions become per-row results or flags, as the specification defines them, never job failures. | `transforms.md` |
| `LANG-QUERY` | The query construct lowers to set-at-a-time ops over `Relation`-encoded lists with `__ordinal` preserved. A query whose one source is a single value that is null is null. | `transforms.md` |
| `LANG-QUERY-WHERE` | `where` routes through 3VL. A null predicate excludes the row. | `transforms.md` |
| `LANG-QUERY-DEFREF` | A query clause may reference a sibling per-subject scalar define through a left join keyed by `__subject_id`. | `transforms.md` |
| `LANG-QUERY-WITH` | `with` and `without` over a relation are semi-joins and anti-joins with a three-valued `such that`, and never row-level functions. | `transforms.md` |
| `LANG-REFERENCE-FOLLOW` | A retrieve of a context-less resource (a type outside the patient compartment, such as `Location` or `Medication`) correlates on reference equality alone: a `with`/`without`, or a query whose `where` tests the resource's id against a value, finds the resources by id, never by subject. Any other read of such a retrieve fails the compile. | `transforms.md` |
| `LANG-QUERY-RETURN` | `return`/`distinct` shape results. Distinct dedupes using equality semantics. | `transforms.md` |
| `LANG-QUERY-SORT` | `sort` authoritatively rewrites `__ordinal`. Sort keys honor CQL ordering semantics. `asc` and `ascending` are one direction, and `desc` and `descending` the other, whichever spelling the ELM uses. | `transforms.md` |
| `LANG-QUERY-AGGREGATE` | `aggregate` folds a query's one list source in `__ordinal` order from its starting value. A fold to one value that is not a running sum of numbers is a recursive common table expression with one step per row, and a fold that reads its list accumulator other than as `Last(R)` fails the compile. | `transforms.md` |
| `LANG-QUERY-MULTISOURCE` | Multiple sources form a relational combination keyed by `__subject_id`, and every alias enters scope. A query whose sources are all single values is one value. It is null when any source is null, and then its lets, `where` and `return` are not evaluated. With no `return`, its value is the tuple of its aliases. The compiler refuses a query that has both a list source and a single-value source. | `transforms.md` |
| `LANG-QUERY-LET` | A query `let` introduces named values in query-iteration scope, lowered by binding it once or by inlining it. | `transforms.md` |
| `LANG-FUNCTION` | Non-recursive functions are inlined in Normalize. Each inlined body's binders take names unused in the calling define (`ARCH-RESOLVED-NAMES`), so a body never captures an alias its arguments read. A call resolves to the one function with its name and arity. When several share both, to the one whose declared operand types equal the call's ELM `signature`, and a call with no signature to choose by fails. Fluent dispatch is resolved upstream. | `transforms.md` |
| `LANG-FUNCTION-TERMINOLOGY` | Value-set/code/concept arguments substitute the resolved terminology handle through inlining. | `transforms.md` |
| `LANG-NO-IMPLICIT-INCLUDE` | The compiler translates a library exactly as written and accepts it when the reference translator does. No added includes. The reference translator is given the same library sources and no library from its classpath (`LANG-FHIRHELPERS-FROM-CONTENT`). | `transforms.md` |
| `LANG-FHIRHELPERS-FROM-CONTENT` | FHIRHelpers is content, not part of the compiler. `include FHIRHelpers version 'v'` resolves like any include: from the library sources the caller supplies (cells, the library folder, the environment's knowledge), by name and exact version. The compiler bundles no library and never consults a library source on its classpath (the cqframework `quick` jar's `FhirLibrarySourceProvider`). An include that no supplied source declares fails the translation, and the error includes the library and version. | `transforms.md` |
| `LANG-RETRIEVE-PROFILE` | A profile-specific retrieve narrows to resources conforming to that profile, tested at the scan against `meta.profile`. | `transforms.md` |
| `LANG-STRING` | The CQL string operators follow the HL7 CQL Reference, String Operators, operator by operator, including its null rules: `&` treats a null operand as the empty string, and `+` on strings returns null when either operand is null. Indexes are zero-based. | `transforms.md` |

## ARCH: Engine and Compiler Architecture

| id | statement | source |
|----|-----------|--------|
| `ARCH-COMPILER` | Multi-stage compiler over a typed IR, not an interpreter. | `design.md` |
| `ARCH-EXECUTE-NOT-TRANSPILE` | Engine compiles CQL to IR and emits Spark SQL as execution transport (not a multi-dialect transpiler). | `design.md` |
| `ARCH-SET-EVAL` | Each `ExpressionDef` is evaluated once across the whole subject set, keyed by `__subject_id`. | `design.md` |
| `ARCH-GRAIN` | Every define has a grain: `Scalar` (one row/subject) or `Relation` (natural resource grain). | `design.md` |
| `ARCH-LIST-NULL-SIDECAR` | A list define's nullity is a narrow per-subject companion `(__subject_id, __is_null)`, read lazily only by observing consumers. | `transforms.md` |
| `ARCH-RELATION-REDUCE` | Whole-list reductions realized at relation/subject grain, not by forcing an `Array` box. | `transforms.md` |
| `ARCH-SCAN-SHARE` | The lowering builds the per-subject context frame once and writes a retrieve's scan in each statement that reads it. Sharing its scans is an optimization, built only with a measured need (`ARCH-OPTIMIZATION-OPTIONAL`). | `design.md` |
| `ARCH-HOIST` | Logical CSE: a sub-expression reused across the plan is materialized once as a named column and referenced. | `design.md` |
| `ARCH-CTE-DEF` | Define-once/reference-many at relation grain: every define lowers as a named CTE-def/temp view. | `design.md` |
| `DATA-RETRIEVE-NO-BARRIER` | A retrieve mount is a logical non-barrier view, whatever `materialize.mode` is. | `design.md` |
| `DATA-RETRIEVE-SHARE-BARRIER` | A heavily-reused retrieve (consumer count ≥ 4) is promoted to `localCheckpoint` barrier. | `design.md` |
| `ARCH-NO-RUNTIME-SCHEMA` | Lowering derives schemas analytically from the static model. Never blocks on a Spark `.schema` round-trip mid plan-build. | `design.md` |
| `ARCH-RESOURCE-HANDLE` | A resource in list/union/Choice position is a demand-set handle (identity + referenced fields). Body rehydrated by late per-type join. | `design.md` |
| `ARCH-RETRIEVE-PROJECT` | `passes.RetrieveDemand` finds, per resource type, the top-level fields the library navigates, or marks a whole resource as demanded when it escapes the analysis. A bound relation's `resource` is read as it is, so Catalyst prunes each scan to the paths the plan reads. | `design.md` |
| `ARCH-PIPELINE` | Stage pipeline: Load → Resolve → Normalize → Optimize → Lower. Types are an attribute, not a stage (`ARCH-TYPE-ATTR`), and Lower orders the defines (Schedule) before it plans them. | `design.md` |
| `ARCH-PLAN-DAG` | The lowering builds a logical plan of the normalized library, then writes SQL from the finished plan. Planning is a pure function of the library: it emits nothing, plans each IR node once, so a node read twice is one plan node, and plans no define it does not lower. Plan nodes are immutable values, so two equal nodes are one node. A define that names another define of rows has that define's rows, so its readers read them. | `design.md` |
| `ARCH-STMT-CUT` | The lowering cuts a statement where the plan changes key a second time, and never by size or node count. Each cut is a stored statement named by its define, its kind, and the hash of its SQL, so equal cuts have equal SQL. | `design.md` |
| `ARCH-FEASIBILITY-REPRO` | A rule enters the base lowering for feasibility only with a reproduction, a fixture or a growth family, that fails a hard limit without it. It is the simplest general rule that clears the limit with margin. The hard limits are the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement text a warehouse accepts and a warehouse planning time that grows with depth (`CONF-GATE-WAREHOUSE-PLAN`). | `design.md` |
| `ARCH-OPTIMIZATION-OPTIONAL` | A relational lowering rule that only makes a plan smaller or faster is an optimization: an optional rewrite in the optimization list (`Config.optimizations`), with an ID, its measured need, its trigger, its gain, and the condition under which it is dropped. The plan is correct without it. A run applies every one, and no configuration key turns one off. The base lowering writes each construct one plain way. | `design.md` |
| `ARCH-OPT-ARRAY-REDUCTION` | Optimization: an `exists`, `Count` or `First` over an array a row holds is an array function of it, with no rows to unnest, group and join back. Without it the reduction reads the array's rows. | `design.md` |
| `ARCH-OPT-LIFT-READ-BINDERS` | Optimization: a nested reduction's lift keeps only the enclosing binders it reads or that decide its input's ordinals, and keeps each row once. Without it the lift keeps every enclosing binder. | `design.md` |
| `ARCH-OPT-EQUAL-CUTS` | Optimization: equal cuts in one library are one statement, read by every define that needs it. A cut's binder columns are named by their content in every run, so equal relations under other binder names are equal. Without it each cut is its own statement, named by its define, kind, hash, and number. | `design.md` |
| `ARCH-OPT-EQUAL-DEFINES` | Optimization: a define whose SQL equals an earlier define's reads that define, a cut whose SQL equals a stored define's reads that define, and a stored define whose SQL equals a cut's reads the cut. Without it each computes its own rows. | `design.md` |
| `ARCH-OPT-SHARED-FIELD` | Optimization: a field of a computed value two readers share is one column, so the computation is written once. Without it each reader writes the field. | `design.md` |
| `ARCH-RESOLVED-NAMES` | After Normalize, every query binder has a name unique within its define, so a name identifies its binder, and equal queries take equal names. | `design.md` |
| `ARCH-SCHEDULE-ACYCLIC` | Schedule, the step of Lower that orders the defines, follows only intra-library reference edges, the exact set `DefineGraph.assertAcyclic` checks. | `design.md` |
| `ARCH-TYPE-ATTR` | Resolved types are a recomputable synthesized attribute over the `CqlType` lattice. A later stage adds typing rules for names only it knows (a query alias, a `let`, a boxed list) that apply at every node of the typed expression, and a query inside that expression that binds a name shadows them. | `design.md` |
| `ARCH-TYPE-DIRECTED-LOWER` | Load keeps each expression's translator result type beside its fields, and `TypeAgreementSpec` fails when the IR's typer disagrees with that type at any node of the corpus. | `design.md` |
| `ARCH-IR` | ADT + transform combinators + fixpoint rule batches. Reject GoF Visitor and Rete engines. | `design.md` |
| `ARCH-ENV` | Immutable Environment threads inherited attributes down. | `design.md` |
| `ARCH-PURITY` | Node lowering is pure `(node, Env) => lowered result`. No Spark actions mid-build. | `design.md` |
| `ARCH-CONDITIONAL` | `if`/`case` lower to UNION ALL of filtered branches. CASE is an optimizer specialization. | `design.md` |
| `ARCH-COND-UNION` | Relation-valued realization of conditional: push condition into each branch's `where` and UNION. | `transforms.md` |
| `ARCH-PUSHDOWN` | Domain-specific retrieve-pushdown optimizer at the kernel level. | `design.md` |
| `ARCH-ROBUSTNESS` | Robustness pillars: total coverage, small kernel, versioned semantics, verifiers, error model, determinism. | `design.md` |
| `ARCH-HAZARDS` | Design against rule non-termination, Catalyst plan blowup, and pervasive 3VL threading. | `design.md` |
| `ARCH-SEAMS` | The compiler extends at five points: a data model, a terminology source, an optimization rule, an operator, and a backend (Spark only). | `design.md` |
| `ARCH-DATAMODEL-TRAIT` | Lift FHIR-specific singletons onto a `DataModel` trait. FHIR as implementation #1, serving binding layer and native using statements. | `design.md` |

## EXEC: Execution Substrate, Spark SQL

| id | statement | source |
|----|-----------|--------|
| `EXEC-SQL-BACKEND` | Execution substrate is the engine-emitted Spark SQL script (one statement per define and per cut), which calls no user-defined function (`EMIT-SQL-RELATIONAL`). | `design.md` |
| `EXEC-MATERIALIZE-FILTER` | A define materializes iff it is a measure population or its body prunes rows anywhere (retrieve with scan filter or query with where/with/without). | `design.md` |
| `EMIT-SQL-CUT-RECIPE` | On the pipeline cut (`compilePipeline`, durable or not), each statement the lowering cuts (`ARCH-STMT-CUT`) is its own recipe of kind `cut`, named by its define's dataset name, its kind and its hash, and listed before the first define recipe that may read it. A reader's recipe reads it as a declared read and never folds it into its own query. A cut of a volatile define is not reusable. | `design.md` |
| `EMIT-SQL-CORRELATED-JOIN` | A query or reduction that reads a row of an enclosing query is a relation keyed by the enclosing rows it depends on, each by its ordinal. It is joined to those rows on the subject, filtered, and grouped back to one value per enclosing row, which joins to the enclosing query on the subject and that row's ordinal. It is never a correlated subquery or a lambda. | `design.md` |
| `EMIT-SQL-RELATIONAL` | The lowering calls no user-defined function and writes no lambda or higher-order function, except two folds over the values in order: the minimum or maximum of Dates or DateTimes, and Product. | `design.md` |
| `EMIT-SQL-NO-REGEX` | Under either lowering, the SQL that the compiler and the client write over data rows calls no regular expression function, except Spark's `split` for a CQL `Split` read as a list. The structure census checks this on every corpus entry (`CONF-GATE-STRUCTURE`). | `design.md` |
| `EXEC-CANON-TYPE` | Temporals/quantities/intervals normalized just above retrieve as structs of primitives (not a Spark UDT). A FHIR date or dateTime is typed from its text where it is read, and so is each element of a list of them (`Timing.event`). | `design.md` |
| `EXEC-DEMAND-TYPING` | Above-retrieve normalization is demand-typed to only fields a measure computes on. | `design.md` |
| `EXEC-PLAN-VISIBILITY` | SQL script is text: reviewable, auditable, no opaque proto, and no depth cap. | `design.md` |
| `EXEC-CQF-LEVERAGE` | CQF leveraged three ways: ELM front end, ground-truth oracle, evaluation lessons (parse-once types, per-JVM caches). | `design.md` |
| `EXEC-SQL-DECIMAL-STEP` | `Predecessor`, `Successor` and `HighBoundary` over `Decimal` apply CQL's 10^-8 step, and the boundary padding, in the 8th decimal place. Both operands are narrowed to `DECIMAL(28,8)` before the addition, so the sum keeps that digit. | `design.md` |

## EVAL: SQL Execution Layers

| id | statement | source |
|----|-----------|--------|
| `EVAL-3VL-VIA-SQL` | Logical, nullological, and primitive equality/comparison lower to native Spark expressions. | `design.md` |
| `EVAL-UNION-DEFER` | Heterogeneous `union` pushes post-union operation into each arm and unions the homogeneous result. | `design.md` |
| `EVAL-RETRIEVE-RELATIONAL` | A `Retrieve` lowers to compiler-emitted relational subplan, never a runtime UDTF. | `design.md` |
| `EVAL-VS-PUSHDOWN` | Value-set membership is retrieve-level broadcast semi-join by default. | `design.md` |
| `EVAL-JOIN-PUSHDOWN` | `with`/`without` lower to SEMI/ANTI joins with 3VL `such that` on the `ON` clause. | `design.md` |
| `EVAL-COLLAPSE-ISLANDS` | `collapse` is gaps and islands over a window ordered by start. An interval starts an island when it starts after the successor of the latest end before it, or with `per 1 <unit>` after that end plus one unit, both points cut to the unit. An interval with an unknown (open null) bound stays as it is. Null intervals are dropped, and a null list gives null. | `transforms.md` |
| `EVAL-STATUS-RELATIONAL` | QICore status/profile helpers inline to relational `status`-set predicates and profile filters. | `design.md` |

## DATA: Physical Data Model, Encoding, and I/O

| id | statement | source |
|----|-----------|--------|
| `DATA-RETRIEVER` | Data access is an adapter returning model-conformant, context-keyed frames. | `design.md` |
| `DATA-CONTEXT-RESOURCE` | Subject-grouped context frame holds the context resource as a struct column. | `design.md` |
| `DATA-TERMINOLOGY-ADAPTER` | Terminology enters through TerminologyProvider adapter as broadcastable, version-pinned tables. | `../../docs/data-contract.md` |
| `DATA-VALUE-TAXONOMY` | Every lowered value lives in one physical representation. Planner inserts conversions at boundaries. | `design.md` |
| `DATA-LIST-ENCODING` | Default `Relation` encoding. `Array` forced at specific boundaries. `__ordinal` mandatory end to end. | `design.md` |
| `DATA-SUBJECT-KEY` | The engine reads each row's subject key as `__subject_id`, from the root `patient_id` when the relation returns one, and otherwise from FHIR's own fields on a patient-context type. A type with no patient context has a null subject key, and any `patient_id` its relation returns is not read. | `../../docs/data-contract.md` |
| `DATA-VALUE-CARRIER` | A define's output column is `__val`: a scalar for a primitive, a struct for a tuple or resource, and an array for an array-encoded list. | `design.md` |
| `EMIT-SQL-VALUE-COLUMN` | Every define result holds its payload in `__val`. Scalar is `(__subject_id, __val)`, relation is `(__subject_id, __ordinal, __val)`. | `design.md` |
| `EMIT-SQL-OBJECT-PREFIX` | Emitted session object names may be namespaced by caller-supplied `objectPrefix` (prefixes materialized reads that are content-addressed). The client's `exec` on Spark sends a prefix of each run's own when the caller binds none, so a later run in the session never replaces the views or temporary tables an earlier frame reads. | `design.md` |
| `EMIT-SQL-DROP-REL-PREFIX` | CQL define names are unique within a library so scalar and relation defines never collide when sanitized to the same object name. | `design.md` |
| `DATA-SYSTEM-COLUMNS` | Reserve the `__*` namespace for the engine's own columns and fields. A data relation that returns one, at its root or at the top of `resource`, is refused (`BIND-CONTRACT`). | `../../docs/data-contract.md` |
| `DATA-DEFINE-DF` | Every `ExpressionDef` produces a result whose schema is unmistakably its CQL type. | `design.md` |
| `DATA-MATERIALIZE` | Selective materialization in production. Full materialization as debug/audit mode. All configurable. | `service.md` |
| `DATA-SKIP-UNFILTERED` | Skip materializing bare unfiltered-retrieve pass-through defines (default on). | `service.md` |
| `DATA-MATERIALIZE-STORAGE` | A barrier stores its rows so a reader never re-analyzes its query: `materialize.as = temp_table` (default, Databricks) is a session temporary table. `table` is a table in `materialize.schema`, dropped first, which any Spark runs and which fails without the schema. References read the stored name. | `design.md` |
| `DATA-MATERIALIZE-POLICY` | Materialization is a single cost-driven policy `materialize.mode = all|costly|none` (default `costly`). | `design.md` |
| `DATA-EXPORT` | The engine outputs results in the CQL-declared data model. Report compilation is downstream. A resource value has no lineage field: its identity is its type and its own `id`. The type is the define's declared type, or, in a list of mixed types, the type the engine's handle for each element holds beside its `__choice` tag. | `design.md` |
| `DATA-SCHEMA-CONTRACT` | Lowering reads schema from `Encoding(typeOf(node))`, never a live frame. | `../../docs/data-contract.md` |
| `DATA-MODEL-SEAM` | External data models resolve through one generic interface. FHIR R4 is the first implementation. | `design.md` |
| `DATA-MODEL-STATIC-STRUCT` | A resource is a typed struct, `resource`, never a `VARIANT` or a JSON string, so a query reads only the struct fields it navigates. A heterogeneous choice rides the flat struct carrier (`EMIT-SQL-FLAT-CHOICE`). | `design.md` |
| `DATA-MODEL-SUBSET` | The compiler types CQL against a superset of FHIR R4, and each bound relation returns a subset of it, its shape, as the `resource` struct. The compile checks the shape of each modeled type when it reads the request, and leaves out a shape whose name isn't a modeled type, so a data schema can hold other tables. A retrieved type with no shape fails the compile (`BIND-CONTRACT`). | `../../docs/data-contract.md` |
| `DATA-MODEL-SCHEMA` | The stock shape, the subset of the superset (`DATA-MODEL-SUBSET`) the reshape and the deploy's population lander write and `/resource-schema` serves, is FHIR R4 JSON with fields left out, never moved or renamed, and no depth cap: primitives → scalars. `0..*` → array. `value[x]` → one typed slot per type. `extension` on resources only, one nested level, one slot per open value type. `modifierExtension` the nested shape on a resource, `url` only on a backbone. `contained` left out. | `../../docs/data-contract.md` |
| `DATA-MODEL-CUTS` | In the stock shape (`DATA-MODEL-SCHEMA`) each type loop is cut at one committed edge, where the target type loses the field that closes the loop: `Identifier.assigner` (a Reference without `identifier`) and `Extension.extension`. Every other datatype has one stock shape. A loop not in the list fails building the stock shape, and the error includes the edge. The cuts are not compile rules. | `../../docs/data-contract.md` |
| `DATA-PATH-IN-SCHEMA` | Navigating to an element that FHIR R4 defines but the bound shape leaves out fails the compile, and the error reports the path as not in this environment. | `../../docs/data-contract.md` |
| `DATA-NO-EMPTY-STRUCT` | A complex type that keeps no fields is omitted, not emitted as field-less `STRUCT<>`. | `design.md` |

## TYPE: FHIR Result Typing and Static Schema

| id | statement | source |
|----|-----------|--------|
| `TYPE-FHIR-MODEL` | FHIR result typing derives from static FHIR R4 element model. `typeOf` is precise at leaves, no `AnyType`. | `design.md` |
| `TYPE-OFFLINE-COMPILE` | Typing + lowering perform zero Spark round-trips. Heterogeneous `Choice` members reconstructed from static model. | `design.md` |
| `TYPE-VARIANT-SCHEMA-ON-READ` | `FhirSchema.rawResourceSchema` is the oracle for a resource's physical struct schema, and lowering reads that schema in place of a live frame (`DATA-SCHEMA-CONTRACT`). | `design.md` |

## BUILD-FHIR: Build-Time Code Generation

| id | statement | source |
|----|-----------|--------|
| `BUILD-FHIR-CODEGEN` | FHIR model code-generated at build time from vendored FHIR R4 XSDs (deterministic + incremental). | `design.md` |
| `BUILD-MODEL-EXTENSIONS` | Each supported CQL model's extension values (url and value type) are generated at build time from that model's model info, and an extension value is read from the `value[x]` slot for its type. | `design.md` |
| `BUILD-MODEL-VALUE-TYPES` | A model type the model info bases on System.DateTime (QI-Core `NotDoneRecorded`), System.Concept (QI-Core `DoNotPerformReason`) or System.String (QI-Core `ServiceRequestStatus`) is generated at build time, and a value of it is a DateTime, a Concept or a String, as the data holds it. | `design.md` |

## TECH: Technology Choices

| id | statement | source |
|----|-----------|--------|
| `TECH-SCALA` | Scala for engine core (Java fallback. Python only as user API). | `design.md` |
| `TECH-TOOLCHAIN` | Toolchain pinned to DBR 18 floor: Spark 4.1.2, Scala 2.13.16, JDK 17, Gradle. | `../README.md` |
| `TECH-ELM-INPUT` | CQL is the public API. The compiler translates CQL to ELM in process. ELM is an internal interface, not a contract. | `design.md` |
| `TECH-REUSE` | Reuse CQL→ELM front end + tests. Reimplement runtime/operators. Integrate (don't build) expansion. | `design.md` |
| `TECH-SEMANTIC-LIB` | Standalone, versioned semantic library from native Spark expressions. | `design.md` |
| `TECH-LOWERING-TARGET` | Lower to Spark SQL script (text) emitted by engine, run via `spark.sql`. | `design.md` |
| `TECH-SPARK-MAP` | Defined mapping of engine needs to Spark mechanisms. | `design.md` |
| `TECH-DETERMINISM` | No reliance on hashmap order, wall clock, or unstable shuffles. Record engine/version/config with output. | `design.md` |
| `TECH-CONFIG` | Configuration is an immutable object supplied at environment level, frozen into `Env`. | `service.md` |
| `DEBUG-PLAN-DUMP` | Debug-only switch (`-Dcqldatabricks.dumpDir`) dumps lowered library's optimized artifacts per fixture. | `conformance.md` |
| `DEBUG-SQL-BARRIER` | Dump makes materialization barriers visible in assembled SQL and appends each barrier's defining subplan. | `design.md` |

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
| `CONF-REF-DEVIATION` | A divergence from Java CQF reference admissible only as a declared, justified deviation on the fixture, or for a measure in its `answer-key.json`. | `conformance.md` |
| `CONF-REF-EVERY-SUBJECT` | The reference evaluates every subject a run gives it. A subject it cannot evaluate fails the run, and the error includes the subject and the reference's own error. Every caller of the reference applies this rule, the scale harnesses included. | `conformance.md` |
| `CONF-GATE-EMIT-INVARIANT` | Server-free, data-free type invariants on emitted SQL of every measure. | `conformance.md` |
| `CONF-PERF-TIME` | Perf gate on CPU-vs-wait timing model. | `conformance.md` |
| `CONF-PERF-BARRIER-DETAIL` | Extends perf-time to barrier granularity. | `conformance.md` |
| `CONF-GROUND-TRUTH` | Reference in-memory providers live in `:compiler:cqf`, the conformance oracle. | `conformance.md` |
| `CONF-TESTDATA` | Test data: synthetic FHIR + measure decks + targeted edge fixtures. Measure decks are written for this repository. | `conformance.md` |
| `CONF-REF-ANSWER-KEY` | Spark-free gate scoring Java CQF reference against each measure's hand-written `answer-key.json` (per patient, per population), the same key `CONF-GATE-SCOREKEY` reads. A mismatch fails rather than cancels. | `conformance.md` |
| `CONF-MEASURE-DISCOVERY` | The measure gates discover the corpus measures. None is listed in code. A measure is a directory `data/measures/<library>/` holding one `<Type>.ndjson` per resource type and an `answer-key.json` that names the library, its version, its measurement period, and its populations (population define to population code), and may list the measure's declared deviations (`CONF-REF-DEVIATION`). The include closure comes from the translated ELM. Adding or removing a measure changes no test suite. | `conformance.md` |
| `CONF-REF-PROFILE` | Reference retrieve provider honors a retrieve's profile against `meta.profile`. | `conformance.md` |
| `CONF-VERIFIER` | Verifier checks assert post-conditions between compiler stages in test/debug builds. The check that no unmodeled ELM reaches Normalize runs after Load in every build. | `conformance.md` |
| `CONF-TEST-CONVENTIONS` | Conventions for writing tests. | `conformance.md` |
| `CONF-TEST-LAYERS` | Tests tiered by Spark dependency: L1 semantic / L2 plan-shape / L3 result-equivalence / L4 scale. | `conformance.md` |
| `CONF-CONNECT-PORT` | One build property sets the local Spark Connect server's port and the tests' default endpoint, so two checkouts or sessions on one machine run separate servers that never stop each other. | `conformance.md` |
| `CONF-PERF-STATEMENT-LIMIT` | A differential run fails, with the statement in the error, when one statement or one define read takes longer than a set limit at corpus size (default 10,000 ms): it is planning or running far more than its rows need. | `conformance.md` |
| `CONF-RUN-TIME-LIMIT` | No statement and no run of the conformance harness takes longer than 5 minutes. A limit hit fails the run with what ran and for how long, and it is never retried. The limit is never raised. | `conformance.md` |
| `CONF-GATE-STRUCTURE` | The structure census lowers every corpus fixture and measure without running it, and reports the size and shape of each entry. With `-Dcqldatabricks.structureGate=true`, an entry with a UDF call, or with a lambda or higher-order call that is not a fold, fails. | `conformance.md` |
| `CONF-GATE-GROWTH` | Generated CQL families of size N are lowered and run for N = 1, 2, 4, 8, 16, and 32. A family stops at the first N that reaches a limit, and with `-Dcqldatabricks.growthGate=true`, a family that stops fails. | `conformance.md` |
| `CONF-GATE-NO-OPTIMIZATIONS` | The relational differential runs a second time with the optimization list empty (`ARCH-OPTIMIZATION-OPTIONAL`), in `NoOptimizationsDifferentialSpec`. Every fixture gives the reference's answers and stays within every hard limit. | `conformance.md` |
| `CONF-GATE-WAREHOUSE-PLAN` | On a Databricks SQL warehouse, each statement the lowering emits for the let-chain fixture plans within 1 minute, and no statement runs past the 5-minute limit (`CONF-RUN-TIME-LIMIT`). | `conformance.md` |
| `CONF-REFERENCE-SQL` | Hand-written reference SQL for chosen defines of the stress measure (`StressPatterns`), written from this repository's own CQL and the CQL, FHIR and QI-Core specifications only, matches the CQF reference for each subject and is the yardstick for the compiler's statements and bytes for each such define. Twice the reference's is the budget, reported and not asserted. `ReferenceSqlSpec` checks the answers and records each file's statements and bytes. | `conformance.md` |
| `CONF-RUN-CLEANUP` | A differential run removes every view and cached table it creates, whether it passes or fails, and the test JVM releases its Connect session when it exits. | `conformance.md` |
| `CONF-SPARK-CONNECT` | Tests and production drive Spark through Spark Connect client. | `conformance.md` |
| `CONF-SCALE-REMOTE` | Same Connect client targets always-on/serverless Databricks endpoint for warm loop and L4 scale. | `conformance.md` |
| `CONF-SCALE-FIXTURE-DATA` | The fixture scale harness runs each fixture over its own data, replicated with new ids. It keeps everything else the corpus gives the fixture: its terminology, its data views' shapes and root columns, and its declared deviations (`CONF-REF-DEVIATION`), each given to every replica of its subject. A fixture at scale differs from its differential run only in the number of patients. | `conformance.md` |

## BIND: Data Binding and the Adapter Layer

| id | statement | source |
|----|-----------|--------|
| `BIND-CONTRACT` | A data relation returns the `resource` struct, a subset of FHIR R4 for its type, and may also return the root columns `patient_id` (a string or an integer), `min_date`, and `max_date` (dates). The compiler refuses any other root column and any engine `__*` column. | `../../docs/data-contract.md` |
| `BIND-PREFILTER` | A relation that returns `min_date` and `max_date` lets the engine prune rows on them before the exact date test. The two columns must cover every date in the record, and the retrieve's own date test decides each row. | `../../docs/data-contract.md` |
| `BIND-RELATION` | A data resolver answers each call site with a relation that locates the rows and has no field mapping: a table, a volume folder, or a DataFrame. A DataFrame works on Spark only, and nothing is materialized. | `../../docs/data-contract.md` |
| `BIND-RETRIEVE-REQUEST` | A resolver bound per site receives one `RetrieveRequest` for each retrieve call site. The relation it returns must hold every resource of `fhir_type` that matches the request, because a relation that misses one gives a wrong result with no error. | `../../docs/data-contract.md` |
| `BIND-CALL-SITE` | The compiler reports each call site from `describe` and binds it from the compile request. It never calls a resolver, reads a catalog, or knows of environments, users, or results, and a site with no relation fails the compile, and the error includes the site. | `../../docs/data-contract.md` |
| `BIND-PUBLISHED-VIEW` | A run binds each role of its environment to that role's relations, by name. A data schema whose tables all keep the `data` role binds by rule in one compiler call, and any other binding translates the CQL twice. | `../../docs/data-contract.md` |
| `BIND-DISCOVER-MEASURE-FACTS` | `Corpus.discover()` returns each measure's facts from its FHIR `Measure`, which are scoring, improvement notation, subject, basis, strata, libraries, and definitions. A code from another system, or a fact the Measure does not declare, is null. | `../client/src/cql_databricks/data_bindings/README.md` |
| `BIND-RESHAPE` | One reshape turns FHIR data into the `(patient_id, resource)` contract. The volume and DataFrame resolvers, the published views, and the deploy all use it, and no SQL text is taken from a caller. | `../../docs/data-contract.md` |
| `BIND-SCHEMA-CHECK` | A source is checked against the model before it is bound or published. The check reports every problem at once, and a source with an ERROR finding is refused. | `../../docs/data-contract.md` |
| `BIND-PUBLISH` | `publish_data_source` writes one view per type in a `data` schema, and it returns a plan with the SQL and every check finding. `run()` refuses the plan when any finding is an ERROR. | `../../docs/data-contract.md` |
| `BIND-PUSHDOWN` | Engine computes each retrieve's statically known predicates and parameters as its `RetrieveRequest` (`BIND-RETRIEVE-REQUEST`), for a resolver to choose a relation by. A relation takes no arguments: the compiled plan applies the filters above it, and Catalyst pushes them into the scans under a view. | `../../docs/data-contract.md` |
| `BIND-CAPABILITY` | Pushdown is optimization not correctness. A resolver honors as much of the request as it can and the engine re-applies every filter. | `../../docs/data-contract.md` |
| `BIND-TERMINOLOGY` | Value sets enter through `TerminologyProvider.expand` as pre-expanded, version-pinned tables. | `design.md` |
| `BIND-ESCAPE` | Hand-written JVM `DataProvider` remains a supported power-user escape hatch. | `design.md` |
| `BIND-DESCRIBE-RETRIEVES` | Compiler computes scan contract: per scan the owning define, resource type, profile constraint, code property, filter, date filter. | `design.md` |
| `BIND-CONCEPTMAP` | Local→standard terminology translation via FHIR `ConceptMap` table. | `design.md` |
| `BIND-CONCEPTMAP-PREIMAGE` | Predicate pushdown through ConceptMap: join value-set's standard codes to map's target, take source codes as scan filter. | `design.md` |
| `BIND-STD-SCOPE` | Standards reuse is scoped as follows. `ConceptMap` and `FHIRPath` are adopted, and `StructureMap` and SQL on FHIR `ViewDefinition` are deferred. | `../../docs/data-contract.md` |

## PIPE: Pipeline Plan Compile Surface

| id | statement | source |
|----|-----------|--------|
| `PIPE-SQL-DAG-REUSE` | `/compile-pipeline` lowers the whole measure once, then cuts the DAG at each materialized define into one dataset recipe. A durable plan cuts at every define (`materialize.mode=all`) and never at a shared retrieve read (`materialize.retrieves=none`), whose selection counts call sites across the closure. | `service.md` |
| `PIPE-DURABLE-IDENTITY` | Each durable recipe has one fingerprint over its query, its parameters, its upstream fingerprints, the identities of the data and terminology resolvers its compile binds, and the shape of each retrieved type. The client adds the value-set digests, and a durable compile that retrieves data with no data identity fails. | `service.md` |
| `PIPE-READS-SORTED` | A recipe's `reads` (published siblings it reads) is emitted sorted, not in walk order. | `service.md` |
| `PIPE-EMIT-SQL` | `/compile-pipeline` returns complete, deploy-ready SQL for each recipe in its `sqlFile` field (`CREATE OR REFRESH MATERIALIZED VIEW`), so it runs with no runtime compile. | `service.md` |
| `PIPE-RUNTIME-COMPILE` | `cql()` compiles CQL to Spark SQL at run time. The compile service returns a SQL script for the library, and the client runs its statements in dependency order with `spark.sql` (`EMIT-SQL-EXECUTE`). No pipeline is deployed ahead of the run. | `service.md` |

## EMIT: Emit and Interchange Surface

| id | statement | source |
|----|-----------|--------|
| `EMIT-DUAL-BACKEND` | The compile pipeline lowers a measure into one shared dataset graph, and each deployment runs that graph in its own runner. | `service.md` |
| `MATERIALIZE-SINK` | A cost model decides what to materialize. A pluggable sink decides where. | `service.md` |
| `EMIT-SQL-EXECUTE` | The SQL run path: execute each compiled statement via `spark.sql` in dependency order. | `service.md` |
| `EMIT-SQL-ANSI-MODE` | The client runs compiled statements only on a session with ANSI mode on. It reads `spark.sql.ansi.enabled` before the first statement and refuses, with the setting in the error, when it is not `true`. | `../client/docs/calculation-architecture.md` |
| `EMIT-SQL-LITERAL` | A string the compiler or the client writes into SQL is one single-quoted literal holding the same characters: a backslash is written `\\` and a quote `\'`, since Spark reads backslash escapes and reads a doubled quote as two adjacent literals joined (`'it''s'` is `its`). This holds for a CQL string literal with any of its escapes, a code, a display, a parameter value, a tuple element name, a define name, and a tag value. | `service.md` |
| `EMIT-INTERCHANGE` | What crosses a boundary is CQL+ELM package, never compiled artifact (bound to sender's catalog). | `service.md` |
| `EMIT-INSPECT` | A caller inspects a compile through `CqlQuery.elm()` and `CqlQuery.describe()`, and through the SQL that a compile returns, without a Spark session. | `service.md` |
| `EMIT-DATA-CONTRACT` | Emit target binds to FHIR-in-Delta layout + valueset-as-table convention. | `service.md` |
| `EMIT-SQL-FLAT-CHOICE` | Heterogeneous-union alias's discriminated struct flattened to top-level demand-pruned slots. | `design.md` |
| `EMIT-DESCRIBE-ENCODING` | `describe` publishes the heterogeneous-choice encoding and the demand for each resource. | `design.md` |
| `EMIT-DESCRIBE-RETRIEVE-TYPES` | `describe` lists every resource type the library retrieves, sorted, including a retrieve that navigates no field and the context's own retrieve. Empty for data-free CQL. A caller binds exactly the data a run needs (`CLIENT-DATA-RESOLVER`). `describe` also lists every call site with its id and context (`BIND-CALL-SITE`). | `service.md` |
| `EMIT-ROOT-INDEPENDENT` | A define's emitted SQL, recipe name, and materialization are the same whichever library is the root, so a library that includes another reuses the included library's stored results. The pipeline compile names each define by its owning library and version. | `service.md` |
| `EMIT-SQL-RETRIEVE-DEMAND-BOUND` | A retrieve's scanned resource is bounded by its demand, not by the resource's width. | `design.md` |

## BUILD: CQL Builder, Modules, Client, and Compile Service

| id | statement | source |
|----|-----------|--------|
| `BUILD-CLIENT-NAMESPACE` | `cql-databricks` ships `cql_databricks.compiler`, `cql_databricks.data_bindings`, `cql_databricks.resolvers`, and `cql_databricks.result`. | `../../docs/architecture.md` |
| `CLIENT-PACKAGE-SPLIT` | `cql_databricks.compiler` is the client of the stateless compiler: building, compiling, and running a query, binding it, and the notebook surface. Everything a run reads and writes through is `cql_databricks.resolvers`: the resolver interfaces and `Resolvers` (`CLIENT-RESOLVERS`), the shipped data, terminology, and knowledge resolvers, the environments and `EnvironmentResolver` (`CLIENT-ENVIRONMENT-RESOLVER`), and the value-set digest (`CLIENT-RESOLVER-IDENTITY`). The Delta result resolver and store are `cql_databricks.result.store`. Resolver names are imported from `cql_databricks.resolvers` only. `cql_databricks.compiler` does not re-export them. | `../../docs/architecture.md` |
| `BUILD-CLIENT-SCOPES` | The client holds `compile`, `run` and `materialize` (`cql_databricks.result`). Its mode is fixed when constructed. The resolvers a compile binds are resolved at each compile (`CLIENT-RESOLVERS`). | `../../docs/architecture.md` |
| `BUILD-MODULES` | Gradle projects: `compiler/{core,service,server}`, conformance, `common`, cql-databricks Python. | `../README.md` |
| `BUILD-COMPILE-SERVICE` | Compiler-service logic + OSS host live in-repo. `/compile-sql`, `/compile-pipeline`, `/describe`. | `service.md` |
| `BUILD-COMPILE-LINK` | Compile endpoints accept the root and its dependency libraries in `knowledge` (`BIND-CALL-SITE`), each ELM or CQL, and flatten them via `LibraryLinker`. The caller resolves the include closure from the registry and sends it on each compile request. The linked library records each merged name's owning library and version (`Library.owners`). | `service.md` |
| `BUILD-CLIENT` | Python `cql-databricks` exposes `cql(library, target, boundaries)` + `load_library` + provider. | `service.md` |
| `BUILD-RESOLVE` | Client resolves every setting by one precedence: explicit arg → spark.cqldatabricks.* → CQL_DATABRICKS_* env → compiled-in default → fail. No setting is discovered: the data a run reads is chosen at compile time by its environment or the resolvers passed in (`CLIENT-ENVIRONMENT`). Serverless refuses to set a custom Spark conf key (`CONFIG_NOT_AVAILABLE`), so notebooks and Jobs pass settings as `connect()` keywords or env. A new setting gets a keyword and an env var, never a `spark.cqldatabricks.*` key. | `service.md` |
| `BUILD-TYPE-METADATA` | Define's declared result type is authoritative metadata, distinct from physical columns. | `service.md` |
| `BUILD-VERSION-PIN` | Deployed pipeline compiles against pinned compiler + terminology version. | `service.md` |
| `BUILD-CLIENT-SESSION` | Session holds endpoint/auth/resolvers/context/data-model and barrier storage (`materialize.as`, `materialize.schema`) resolved through `BUILD-RESOLVE`. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-SESSION-PARAMETERS` | Client session may set parameter values once, for every query. Service applies only those the library declares. | `service.md` |
| `BUILD-CLIENT-QUERY` | `cql(source)` returns lazy `CqlQuery` handle. `source` is raw CQL/ELM/resource path or bound `Library`. `exec` with one target sends it as `target`. Any other `exec` sends the defines it evaluates as `targets`. `/compile-sql` compiles exactly the `target` or `targets` and what they read, with or without dependency libraries. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-OBSERVATION` | `exec` of a measure observation function runs it as a define named after the function, which observes the population less its exclusions. A target that is any other function, or a stated population the library does not declare, is refused. | `../client/docs/calculation-architecture.md` |
| `BUILD-CLIENT-POPULATIONS` | `exec()` with no targets defaults to measure population defines. | `../client/docs/calculation-architecture.md` |
| `BUILD-LIBRARY-PROVIDER` | The client resolves library sources. The open-source build ships `FileLibraryProvider` over a search path. | `../client/docs/calculation-architecture.md` |
| `BUILD-RESOLVE-COMPILE` | One resolution for every caller: `cql_databricks.compiler.resolve`. | `service.md` |
| `BUILD-CLIENT-COMPAT` | Client↔service wire tolerates added and omitted optional fields in both directions. Python surface append-only. A compile result without the per-define shapes the client reads (`EMIT-SQL-VALUE-COLUMN`) is refused, and the error gives the upgrade. | `service.md` |
| `BUILD-META` | Client returns first-class metadata: `describe(lib) → LibraryGraph`. | `service.md` |
| `BUILD-URL-KEBAB` | Every HTTP endpoint path lowercase kebab-case (no camelCase or underscores in path segments). | `service.md` |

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
| `SVC-NOTEBOOK-RUNTIME-BIND` | A notebook runs the compiled script as it is, on serverless compute or a cluster: it needs no cluster library and no `%scala` cell, and its barriers are temporary tables (`DATA-MATERIALIZE-STORAGE`). |
| `SVC-NOTEBOOK-SESSION-SCOPE` | CQL with no `library` header joins one library per Spark session, and a later fragment sees the earlier defines unqualified. A fragment joins only when the whole library still compiles, and `reset(spark)` clears the session library. |
| `SVC-REF-PROVIDERS` | Supply reference-only DataProvider and TerminologyProvider to the compile service. |
| `SVC-RESOURCE-SCHEMA` | Compiler exposes POST /resource-schema to query the modeled structure of FHIR types. |
| `SVC-SPLIT` | Authoring compile is Spark-free and interactive. Runtime compile is Spark-free and per-pipeline-update. |
| `SVC-STATELESS` | The Compiler Service is a pure function: no session, no user data, no state held between requests. |
| `SVC-ZERO-CONFIG-NOTEBOOK` | Open a notebook and run cql("...") with no configuration when a single deployment matches the default naming. |

## CLIENT: Client Sessions, Data Binding, and Knowledge

| id | statement |
|----|-----------|
| `CLIENT-ENVIRONMENT` | Every run is in exactly one environment, which is the set of Unity Catalog objects that the environment tags make members. An object belongs to at most one environment, and an environment that breaks a rule fails when a run resolves it, and the error lists each rule it breaks. |
| `CLIENT-ENVIRONMENT-RESOLVER` | `EnvironmentResolver` finds environments, lists the rules that each breaks, and returns the default or a named environment with one resolver per role. Its result stores write the caller's own results to the draft schema and reuse the official ones. |
| `CLIENT-ENVIRONMENT-CACHE` | An App keeps the environments that each signed-in user can see for the life of its process, and it never hands one user's list to another. A list is found again after 300 seconds, when the user reloads the picker or the knowledge, and once when a name is missing. A call that arrives while that user's list is being found waits for that lookup's list, or its error, and doesn't start another. |
| `CLIENT-DISCOVERY-PARALLEL` | Discovery overlaps its lookups. `connect()` resolves the compiler App's endpoint while the environments are read in the background, and a failed discovery raises when a run first needs an environment, never at `connect()`. |
| `CLIENT-RESOLVERS` | Every dependency of a run reaches it through a resolver, with one interface per role: data, terminology, knowledge, and result. A run takes its `Resolvers` and no environment, and the interfaces live in the client core, which imports no platform SDK. |
| `CLIENT-DATA-RESOLVER` | Data reaches a run only through a `DataResolver`, which serves a schema by rule or answers each call site with a relation. A retrieved type that the resolver does not serve fails before the run, and the error includes the type and the resolver. |
| `CLIENT-TERMINOLOGY-RESOLVER` | Value sets reach a run only through a `TerminologyResolver`, which reads pre-expanded, version-pinned `(valueset_id, version, system, code)` relations and never writes them. A value set that has only `compose` and no expansion fails, and the error includes the value set. |
| `CLIENT-KNOWLEDGE-RESOLVER` | Libraries and measures reach a compile only through a `KnowledgeResolver`, which is consulted at compile time. A knowledge resolver only reads, and the include closure is resolved in one place in the client core. |
| `CLIENT-RESULT-RESOLVER` | Kept results are found through a `ResultResolver` and written through a `ResultStore`, and a resolver owns its whole lookup. A run never composes result layers itself, and a result is never written to a folder. |
| `CLIENT-SESSION-RESULTS` | `SessionResultStore(run)` keeps each computed result as a temporary table for the SQL session that `run` holds, so no other session finds it. Every statement runs on that session, never on a side connection. |
| `CLIENT-RESOLVER-READ-WRITE` | Reading and writing are separate interfaces. Code that reads takes a resolver (`DataResolver`, `TerminologyResolver`, `KnowledgeResolver`, `ResultResolver`). Writing is only on a result store (`ResultStore`), so writing through a read-only resolver is a type error, and `materialize` refuses a result resolver that is not a store before anything runs. One class may implement both. No resolver writes data, terminology or knowledge (`DEC-NO-CONTENT-PUBLISHING`): customers own their tables, and `BIND-PUBLISH` writes a view, never data. |
| `CLIENT-RESOLVER-OVERLAY` | `Overlay(dev, base)` composes two resolvers of one role. The first layer that has a type, value set, library, or result key serves it, and `base` is asked only for the keys that `dev` did not find. The overlay's `reusable` is false when any layer's is. |
| `CLIENT-RESOLVER-IDENTITY` | A kept result's fingerprint covers the identities of the data and terminology resolvers its compile binds, the shape of each retrieved type, and the codes of each value set it uses. An identity depends on what a resolver reads, never on who reads it, and a run with a non-reusable resolver is never kept or reused. |
| `CLIENT-KNOWLEDGE-INCLUDES` | `cql()` resolves a library's includes from the session's knowledge resolvers in the order of `SVC-NOTEBOOK-LIBRARY-FOLDER`: `%%cql` cells, then the mounted folders, then the environment's knowledge (`CLIENT-KNOWLEDGE-RESOLVER`). A library from the environment's knowledge resolves its includes there only. An include none of them holds fails, and the error includes the library and version (`LANG-FHIRHELPERS-FROM-CONTENT`). |
| `CLIENT-INLINE-WAREHOUSE` | `run_inline` runs a CQL library on a SQL warehouse session and keeps nothing. It reads each define's kept result where one exists, creates a temporary view for each define not found, and drops every view and temporary table it created, including after a failed statement, but never a kept result. |
| `CLIENT-QUERY-REUSE` | `exec()` on Spark reads kept results in place of computing them when the client has a result resolver, the CQL declares a library, the data resolver is reusable, and the query is not a recompute. Nothing is written by a reuse. |
| `CLIENT-RESOURCE-SCHEMA` | The client exposes the compiler's FHIR model: `CqlClient.resource_schema(fhir_type=None)` returns each modeled type's `resource` struct as a PySpark `StructType` and DDL, and whether it is in the Patient compartment. It reads them from `/resource-schema` (`SVC-RESOURCE-SCHEMA`) once per client and never derives a schema itself. An unmodeled type raises an error that includes the type. |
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
| `PIPE-BARRIER-HASH` | SQL hash per materialization barrier determines recompute scope. Compiler identity determines recompile scope and covers semantic changes the SQL text does not show. |
| `PIPE-CROSS-SCHEMA-QUALIFY` | When a pipeline's SQL references materialized views owned by different libraries, the BFF fully qualifies those references with `{catalog}.{schema}.{view}` before uploading, handling both `sql_file` (pipeline) and `query` (SQL warehouse). |
| `PIPE-RESULT-DERIVATIONS` | The client (`cql_databricks.result`) computes derived fields from base results (e.g., numerator flag, result type) during calculation rather than storing them separately. |
| `RUN-ADDRESS-LOCATION` | A library's address is `(location, name, version)`. The location is an environment's knowledge (`store:<catalog>.<schema>`), a folder (`folder:<path>`), or none, which means the run's own environment's knowledge. A calculation request records its location, so a reopen resolves from the same place. |
| `RUN-CLIENT-ASYNC-CHECKPOINTS` | Bound background tag work. Invalidate synchronously, respect completion ordering, drain on exit, and propagate errors. |
| `RUN-CLIENT-CATALOG-CHECKPOINTS` | Store compact per-table UC success tags with computation-start time and fingerprint. Bulk discovery and synchronous invalidation. |
| `RUN-CLIENT-COMPLETION` | Publish reuse evidence only after successful physical write. Reject partial results, separate execution state from discovery. A reused result is not pinned to the generations of the results it read. Freshness is the data source's (`DEC-RESULT-IDENTITY`). |
| `RUN-CLIENT-DURABLE` | Durable materialization is explicit and caller-authorized. Ordinary notebook execution retains its released behavior. |
| `RUN-CLIENT-TARGET-CLOSURE` | `materialize`, `resolve_results`, `request_key`, and `prepare_calculation` compile the durable pipeline for the defines their targets read, not the whole library, so a define no target reads, refused or not, fails no target. A target named with an included library compiles the whole library. Each recipe and fingerprint is the one the whole library gives (`EMIT-ROOT-INDEPENDENT`). A refusal includes the define it came from. |
| `RUN-CLIENT-LIFECYCLE` | Automatic successful-computation-age expiry replaces manual archive. Private and published storage have separate lifecycles. |
| `RUN-CLIENT-MEASURE-SCORE` | The client scores a measure with `cql_databricks.result.insights.score`, so the Explorer, the agent, and a notebook report one score. Population defines are counted as written, and only the score applies the HL7 CQF Measures population cascade. A continuous-variable measure with no declared observation is reported unsupported, never approximated. |
| `RUN-CLIENT-OPTIMISTIC` | Trust completion metadata and owner-serialized writes. Actual SQL errors propagate instead of defensive verification. |
| `RUN-CLIENT-PARALLEL-DEFINES` | A run decides every define first, then computes each define as soon as the defines it reads have finished, with up to 4 statements in flight by default. The first failure cancels every statement still running, and each cancelled define is reported with the decision `cancelled`. |
| `RUN-CLIENT-STOP` | A run takes an optional stop. Once it is set, the run cancels every statement still running within about 5 s, reports each with the decision `cancelled`, starts nothing more, and raises `RunStopped`. Every result it finished before the stop stays complete, so the next run reuses it. |
| `RUN-CLIENT-PUBLISHED` | The environment's `results` holds official results because its role is `official`, so whoever the implementer grants write access to decides what it holds. Whoever writes it must read the data unfiltered, since the client does not check for row filters or column masks. |
| `RUN-CLIENT-REFRESH` | Refresh a calculation in the same Delta table, retain only current completion, preserve pinned versions within retention. A calculation is not owner-scoped: its identity leaves out the owner (`RUN-CLIENT-RESULT-IDENTITY`). |
| `RUN-CLIENT-REFRESH-RESUME` | Explicit recompute saves one UTC computed-since cutoff. Retries reuse matching defines completed since it. |
| `RUN-CLIENT-REQUEST-REOPEN` | Reconstruct the request, batch compile, discover UC completion tags. Current-table reads use caller grants. An App's reads of one selection by one user on one warehouse and environment that arrive while its reopen runs wait for that reopen, or its error, instead of reopening it again. |
| `RUN-CLIENT-RESULT-IDENTITY` | A result's identity, and the fingerprint digits in its table name, is one hash of the identity format version, the define's emitted SQL, the parameter values it uses, the identities of the defines it reads, the identities of the data and terminology resolvers bound, the shapes of the types retrieved, and the codes of the value sets used. The destination, the user, the compiler version, and the names are not part of it. |
| `RUN-CLIENT-RESUME` | Extend calculations in the same session and resolve authorized results in new sessions without depending on Python objects or caches. |
| `RUN-CLIENT-REUSE` | Completion metadata and matching inputs govern reuse. Skip if computed and recompute are the only modes. |
| `RUN-CLIENT-SESSION-REUSE` | A SQL warehouse session is held like a Spark session, and its holder keeps it open across statements, runs, and measures, so the runtime functions' sandbox starts once per session. A second concurrent run by the same user shares it, and a held connection idle over 60 seconds is checked before its next statement. A read that is not part of a run runs on the session's side connections, as the same identity, with at most 4 borrowed at once. Its statements that need no answer from each other run side by side on one side connection, up to 4 at a time, and the first failure cancels the rest and fails the read. A side connection whose statement failed is closed, not reused. |
| `RUN-CLIENT-TABLE-NAMES` | Result tables are named `<library>_<define>_<first 16 fingerprint hex digits>_<first 8 hex digits of the SHA-256 of the writer's principal name>` (`RUN-CLIENT-RESULT-OWNERSHIP`): lowercase, digits and single underscores only. |
| `RUN-CLIENT-WAREHOUSE-CONNECTOR` | Every SQL statement the repository sends to a SQL warehouse goes through `WarehouseSession` (`databricks-sql-connector`), and nothing calls the Statement Execution API. Rows come back typed, as Spark's do, and a statement still running after 30 minutes fails (`STATEMENT_TIMEOUT`). |
| `RUN-NOTHING-TO-DO` | A run is skipped only when no barrier SQL changed and every result table exists and is current. |
| `RUN-RECOMPUTE-OVERRIDE` | Setting `recompute: true` on a run request forces full evaluation of the entire closure regardless of cache state. On the local engine, `cql()` with `recompute=True` reads no kept result (`CLIENT-QUERY-REUSE`). |
| `RUN-SCHEMA-NAME` | Result table names encode library and data source. Multiple evaluations can write into one schema under distinct result tables addressed by evaluation ID. |

