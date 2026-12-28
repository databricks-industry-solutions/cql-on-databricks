# Design

The compiler turns CQL input into a Spark SQL output that evaluates every define for every subject at once. This guide walks through that process: how the library, the data, and the terminology reach the compiler, what the compiler does with each, and how the plan it builds becomes SQL. The compiler reuses the cqframework translator and its ELM (Expression Logical Model, the machine-readable form of CQL), so CQL is the input, and ELM is a build artifact (never committed). What the compiler implements is operator execution, using a superset of [relational algebra](#a-superset-of-relational-algebra), which it writes as set-at-a-time SQL.

## Design Principles

### Reference Conformance

Every result must match the CQL Reference, and the Java CQF engine is the oracle. The conformance suite runs each fixture and measure through both the compiler and the CQF engine and compares their answers ([Conformance Tests](conformance.md)). A difference is allowed only when it is declared with a reason, by the fixture or by the measure's answer key (`CONF-REF-DEVIATION`).

### What, Not How

The compiler treats the ELM as a logical definition of each define, and it may implement that definition however it chooses, as long as every result matches the reference ([Reference Conformance](#reference-conformance)). It turns the ELM into a typed IR and compiles that, and it never interprets the ELM tree (`ARCH-COMPILER`). It reuses the cqframework translator to parse and type the CQL, and it implements every operator itself (`TECH-REUSE`, `TECH-ELM-INPUT`).

The compiler uses that freedom to evaluate each define across every subject at once (`ARCH-SET-EVAL`). A subject is a row of the context resource, and in the `Patient` context its ID is the patient's ID. A context is a grouping key. `context Patient` becomes a join on `__subject_id` in every query the compiler writes, and `Unfiltered` and `Population` use the same lowering with one subject, `'*'` ([Contexts](transforms.md#contexts)). A conditional is also computed for every subject in one pass ([Scalar If and Case](transforms.md#scalar-if-and-case)).

### Any Storage, One Model

The compiler is deliberately unopinionated about how an implementer stores data in the lake. A retrieve can read a Delta table, a view over data kept in another model, a volume folder of FHIR files, or a DataFrame (`BIND-RELATION`). What the compiler requires is the shape where the data enters the engine. The library's `using`, such as `using FHIR version '4.0.1'`, fixes what every path in the CQL means, so each row's `resource` struct must follow that model ([Implementer-Owned Data Shapes](../../docs/decisions/data-shapes.md)). The data owner writes the mapping to that shape as SQL, in a view, a pipeline, or a Job, and the compiler adds no mapping language of its own. A view may fill any subset of the model, and the compile checks each path against what the view returns (`DATA-MODEL-SUBSET`, [Data Contract](../../docs/data-contract.md)).

### One Table per Define

The CQL translator gives every define a result type, its ELM `resultTypeSpecifier`, and the compiler keeps it on the define (`ARCH-TYPE-DIRECTED-LOWER`). Each define's result is stored as one table or view of that type (`ARCH-CTE-DEF`, `DATA-DEFINE-DF`). Every such table or view has the same columns: the subject in `__subject_id` and the value in `__val` (`EMIT-SQL-VALUE-COLUMN`). A list of resources, such as `[Encounter]` or a query over it, adds `__ordinal` for its order. The result type decides the rest, at the define's natural grain (`ARCH-GRAIN`). A Boolean population is one row per patient, and a tuple or a resource is a struct in `__val`. A list of encounters is one row per encounter, not one array per patient, so a consumer at the same grain filters rows instead of exploding an array. The shape is therefore known from the CQL before anyone opens the table ([What a Result Looks Like](#what-a-result-looks-like)).

### Fault Isolation

One SQL query computes a define for every patient, so an error raised for one patient would fail the run for all of them. A CQL runtime condition becomes a result on that patient's row instead ([Runtime Conditions](transforms.md#runtime-conditions), `LANG-RUNTIME-COND`). Division by zero gives null, as CQL defines it. Where the reference engine raises an error, for a `singleton from` over several elements or a `Message` with severity `Error`, the compiler returns null with a flag and declares it as a deviation from the reference ([Relational Lowering](../../docs/decisions/relational-lowering.md)). A construct the compiler can't plan is the opposite case: it fails the whole compile instead of giving a wrong answer, with its define in the error (`CORE-NO-SILENT-MISLOWER`).

### Feasibility and Optimization

Every rule of the lowering (the translation from the IR to SQL) exists for one of three reasons: it makes the answer match the CQL Reference, it keeps the plan inside a hard limit, or it makes the plan smaller or faster. The hard limits are the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement size a warehouse accepts, and a warehouse planning time that grows with depth. A rule for a hard limit enters the base lowering only with a reproduction that fails the limit without it (`ARCH-FEASIBILITY-REPRO`). A rule that only makes the plan smaller or faster is an optimization. The plan is correct without it, and a test shows that it changes no answer (`ARCH-OPTIMIZATION-OPTIONAL`, [Optimizations](#optimizations)). Apart from those rules, the base lowering writes each construct one plain way, as a person would write it in SQL, with common table expressions, joins, and `GROUP BY`.

### Purity and Determinism

State flows down the tree as an immutable `Env` (`env/Env.scala`, `ARCH-ENV`), which holds the scope chain, the context, the parameter bindings, and the `Config` (`TECH-CONFIG`). The `Config` is resolved once from the request's overrides ([Keys](service.md#keys)), so nothing reads mutable session state.

Lowering performs no Spark action, no I/O, and no shared mutation (`ARCH-PURITY`). Schema comes from types and the static FHIR R4 model, never from a running session (`ARCH-NO-RUNTIME-SCHEMA`). The compiler needs no `SparkSession`. The build enforces the boundary: `./gradlew checkNeutrality` fails if a Databricks artifact reaches `compiler/core`.

Hash-map order, the wall clock, and shuffle order never affect the output. Lists keep their order through their ordinals, so the same ELM, data, and compiler version give the same script (`TECH-DETERMINISM`).

The script is plain text that a person can read and review before it runs (`EXEC-PLAN-VISIBILITY`), and `describe()` returns the graph of defines with nothing about Spark in it. The text isn't a contract, though. The public surface is the API, `describe()`, and the results, and the emitted SQL can change between versions ([Compatibility](../../CONTRIBUTING.md#compatibility)).

### A Superset of Relational Algebra

Spark optimizes a query by rearranging its relational operators: it reorders joins, pushes filters down to the scans, and runs the work in parallel. It can't look inside a user-defined function, so the compiler writes each define in relational algebra and calls no user-defined function ([Relational Lowering](../../docs/decisions/relational-lowering.md)).

Relational algebra alone can't compute CQL. Its relations are unordered sets, it can't count, it has no null, its values are flat, and it can't repeat a step as many times as the data needs. The compiler's logical plan (`plan/Plan.scala`, `ARCH-PLAN-DAG`) adds each of these, using only native Spark SQL features:

- **Order and Duplicates:** A CQL list is ordered and keeps duplicates (`LANG-LIST`), but Spark keeps no row order across a shuffle. A relation in the plan is therefore a bag of rows, each with an `__ordinal` that orders one subject's rows (`DATA-LIST-ENCODING`). Window functions such as `row_number` and `lag` read that order.
- **Counting and Empty Groups:** Grouping computes `Count`, `exists`, `First`, and the aggregate functions. Grouping drops a subject that has no rows, but `Count` must answer 0 for it (the count bug). To keep that subject, each reduction joins back to the base view (one row per subject) with a left outer join and fills in the empty answer with `coalesce`.
- **Three-Valued Logic:** CQL places its unknowns differently from SQL. `null in { null }` is true, and `@2012 < @2012-05-01` is null (`LANG-3VL`). The lowering writes these rules itself, with null-safe equality (`<=>`) and each date's precision held as data.
- **Nested Values:** A FHIR resource is a tree. The plan keeps it as one struct and unnests an array only where a computation iterates. A value-set test reads the codings in place, like a semi-join, and needs no table per repeating element.
- **Iteration:** A CQL `aggregate` clause is a left fold: each step reads the running value and the next element in order, and a step can be any expression. The algebra has no such loop, so a fold lowers to a recursive common table expression (`LANG-QUERY-AGGREGATE`).

Other operators fit the algebra but cost too much in it. In the algebra, `Max` is an anti-join on `<` (the value with no larger value beside it), `First` is the row with no smaller ordinal, and merging intervals compares each interval with every earlier one. Each of these grows with the square of a subject's rows. Spark's `max`, `min_by`, and window functions read the rows once, and the lowering uses them instead. `collapse` runs as gaps and islands in one ordered pass (`EVAL-COLLAPSE-ISLANDS`).

The algebra describes how rows flow, not what a scalar function computes. What `timestampadd` gives at the end of a month, or how a UCUM factor scales milligrams to grams, is decided inside the function, and a wrong rule there changes a result without an error. [CQL to SQL Transforms](transforms.md) gives each operator's meaning, and the differential against the reference engine checks it ([Conformance Tests](conformance.md)).

## Out of Scope

The compiler does none of this work:

- **Resolving Inputs:** The client asks a resolver for each input. The compiler never calls a resolver and never reads the catalog ([Input and Output](#input-and-output)).
- **Expanding Value Sets:** Expansion happens outside the compiler, which only reads the expansions ([Terminology](#terminology)).
- **Supplying Libraries:** The compiler bundles no FHIRHelpers and never adds a `using`, `include`, or `library` header ([Knowledge](#knowledge)).
- **Running the SQL:** The client runs the script on a SQL warehouse or on Spark ([Running the Script](#running-the-script)).
- **Other Targets:** The compiler lowers only to Spark SQL (`ARCH-EXECUTE-NOT-TRANSPILE`).
- **Reports:** Building a `MeasureReport` or a QRDA file from the results is outside the compiler ([What a Result Looks Like](#what-a-result-looks-like)).

## Input and Output

A CQL evaluation reads three kinds of input, the same three that the CQF engine reads through its library, data, and terminology providers:

- **Knowledge:** The library and every library it includes, as CQL or ELM.
- **Data:** A relation for each retrieve, such as `[Condition: "Diabetes"]`, that returns resources of the retrieved type.
- **Terminology:** Relations of expanded value sets, which membership tests such as `[Condition: "Diabetes"]` read.

The client asks a resolver for each input (`CLIENT-RESOLVERS`) and sends the answers to the compiler in one compile request. A fourth resolver role, result, chooses where a run keeps its results, and only the client uses it (see [Durable Calculations](../client/docs/calculation-architecture.md)). The compiler never calls a resolver, never reads the catalog, and never holds a `SparkSession` (`ARCH-PURITY`, `BIND-CALL-SITE`), so a compile is a function of its request. A run in an environment sends one request, with a rule for data and terminology:

```json
{"data": {"rule": {"schema": "acme.data", "identity": "acme.data"},
          "shapes": {"observation": "struct<patient_id:string,resource:struct<id:string,status:string,code:struct<…>,…>>"}},
 "terminology": {"rule": [{"table": "acme.knowledge.valueset", "identity": "acme.knowledge"}]},
 "knowledge": ["<dependency ELM>", {"cql": "…", "name": "Helpers", "version": "1.0.0"}]}
```

Knowledge, data, and terminology each have a field of their own in the request. The client resolves all three before the compile, so the compiler sees only what the request holds: each library as CQL or ELM, each resource as a `resource` struct, and each value set as rows of codes. See [Compiler Service](service.md) for the HTTP endpoints that take the request.

### Knowledge

The request's `knowledge` field holds the root library's include closure, each library as ELM or as CQL source with its name and version. The client may resolve the closure per include, but one name and version is one library in a compile, so two different answers for it fail. Before Load, the cqframework `cql-to-elm` translator turns any CQL into ELM, in process (`TECH-ELM-INPUT`), and CQL with translation errors fails there.

The compiler translates a library as written. It accepts a library when `cql-to-elm` does, and it never adds a `using`, `include`, or `library` header (`LANG-NO-IMPLICIT-INCLUDE`). A model is named, never inferred (CQL Developer's Guide), so `[Encounter]` with no `using` is not a retrieve. A library with no header is legal. It can use a model, but it can't use FHIRHelpers.

FHIRHelpers is content, not part of the compiler. HL7 publishes it as a FHIR `Library`, and a published measure package ships its own copy, so the compiler bundles none. The CQL specification leaves supplying a referenced library to the implementation environment (Developer's Guide, Libraries, `LANG-FHIRHELPERS-FROM-CONTENT`):

- **Resolution:** `include FHIRHelpers version 'v'` resolves from the library sources that the caller supplies, which are cells, the library folder, or tagged knowledge. It resolves by name and exact version. The client includes FHIRHelpers in the include closure, as it does any other library.
- **Missing Sources:** An include that no supplied source declares fails the translation, with the library and version in the error. `translate/SuppliedLibrarySourceProvider.scala` fails it before the cqframework loader can fall through to the providers on the classpath. The `org.cqframework:quick` jar registers one such provider, which serves FHIRHelpers 1.0.2 to 4.0.1 from the jar.
- **Lowering:** The compiler lowers each `FHIRHelpers.<function>` call directly, by name. It doesn't read the library's function bodies, and `LibraryLinker` never merges FHIRHelpers. A closure of only FHIRHelpers is not linked.

Between Load and Resolve, the compile service turns each measure observation that targets a function into a define of that name (`BUILD-CLIENT-OBSERVATION`). It then merges the library's dependencies into one library and drops what no target reads (`CONF-MEASURE-LINK`), so the later stages see one library.

### Data

Take this define:

```cql
define "Visits In Period": [Encounter] E where E.period during "Measurement Period"
```

Neither the library nor the compiler says where the encounters come from. Each retrieve is a call site, and the compile request binds each site to a relation: a table, a view, a volume folder, or a DataFrame (`DATA-RETRIEVER`, `BIND-CALL-SITE`). Each row holds a `resource` struct, as [The Contract](../../docs/data-contract.md#the-contract) describes.

Most runs bind every site with one rule. The rule in the request above, `"schema": "acme.data"`, binds the Encounter retrieve to `acme.data.encounter`. To bind one site differently, a resolver calls `describe`, which lists every call site with its ID, then sends that site's relation in a `sites` map that overrides the rule. Such a run translates the CQL twice, because its sites are known only after `describe`. The compiler writes each relation's name into its SQL, and a site with no relation fails the compile. Each answer includes the resolver's `identity`, which a kept result's fingerprint covers (`CLIENT-RESOLVER-IDENTITY`).

A relation may hold any subset of FHIR R4, and the compiler reads no catalog, so the request gives the shape of each bound relation: the columns of its `resource` struct (`DATA-MODEL-SUBSET`). The compiler checks every path the CQL reads against the shape of the relation it starts from. If `acme.data.encounter` leaves out `period`, then `E.period during "Measurement Period"` fails the compile with the path in the error, instead of failing when the SQL runs (`DATA-PATH-IN-SCHEMA`). The shape also limits which `value[x]` slots lowering reads, so the SQL never reads a field the relation doesn't return.

Types come from FHIR R4, never from a shape or Spark (`ARCH-NO-RUNTIME-SCHEMA`). The build generates a FHIR R4 model from the specification's XSDs (`BUILD-FHIR-CODEGEN`), and the compiler types each navigation from it, so `Patient.birthDate` is a `Date` though the relation stores it as an ISO string (`TYPE-FHIR-MODEL`). Typing and lowering reach the model through one interface, so the compiler can take another data model, such as QDM, without changing them (`DATA-MODEL-SEAM`).

Resources stay typed structs, never `VARIANT` or JSON strings (`DATA-MODEL-STATIC-STRUCT`). The SQL passes each `resource` through unchanged, so Catalyst's nested-column pruning reads only the fields the plan navigates (`ARCH-RETRIEVE-PROJECT`).

See [Resolvers and Relations](../../docs/data-contract.md#resolvers-and-relations) for the fields of a site's request and the relations a resolver can return.

### Terminology

Expanded value sets are relations of `(valueset_id, version, system, code)` rows, where `version` is FHIR `ValueSet.version` (`DATA-TERMINOLOGY-ADAPTER`). Expansion happens outside the compiler, which reads the expansions and never expands a value set. A terminology rule or site entry is a list of such relations, in precedence order.

A membership test reads its set from the first relation that holds it, filtered to the one version it needs (`LANG-VALUESET-VERSION`, [Value-Set Filter](transforms.md#value-set-filter)). It then lowers to a semi-join against that set, so an overlay of a development terminology over a published one replaces a value set rather than merging it (`CLIENT-RESOLVER-OVERLAY`). A membership test with no terminology fails the compile rather than emit a wrong plan (`CORE-NO-SILENT-MISLOWER`).

`[Condition: "Diabetes"]` collects the expansion of the `"Diabetes"` value set once and keeps a Condition when one of its codings is in it:

```sql
... CROSS JOIN (SELECT ... collect_list(named_struct('system', system, 'code', code)) AS __codes ...) AS __vsc
WHERE arrays_overlap(arrays_zip(__resource.code.coding.system, __resource.code.coding.code), __vsc.__codes)
```

The step that collects the expansion fails the run when the value set is in no bound relation, or when it holds several versions and the library pins none. [Value-Set Filter](transforms.md#value-set-filter) shows the whole statement.

### Output

What comes out is a script and its metadata. The script has a [base view](transforms.md#contexts) (one row per subject), one statement per define, and a statement for each [cut](#cuts) the planner makes inside a define, and each statement comes after the statements it reads. The client runs it on a SQL warehouse or on Spark ([Running the Script](#running-the-script)).

## Stages

The pipeline runs five compiler stages, Load, Resolve, Normalize, Optimize, and Lower, in that order (`passes/Pipeline.scala`). Only Load (ELM to IR) and Lower (IR to SQL) change the representation. Resolve checks the IR, and Normalize and Optimize rewrite it. A rule names only the cases it rewrites, and each batch of rules runs to a fixpoint under an iteration cap (`rules.RuleExecutor`). Each node's type is an attribute computed on demand (`TypeEncoding.typeOf`), so a rewrite can't leave it stale (`ARCH-TYPE-ATTR`).

The verifiers check each stage's output, so a bug surfaces at the stage that caused it (`CONF-VERIFIER`). `OnlyKernelNodes` and the cycle check always run, and the others run when `verifiers.enabled` is `true`, the default.

A node that several paths reach is handled once (`ARCH-IR`), so the compile is linear in the graph even when the tree it stands for is exponentially larger.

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
- **Logical Plan:** Each define as values, relations, and reductions over subjects, with each IR node planned once (`ARCH-PLAN-DAG`). [Plan](#plan) describes it.
- **Spark SQL:** The script the caller runs, with its metadata. It has the base view, then one statement for each cut and each define, and each statement comes after the statements it reads.

Each subsection below covers one stage.

### Load

Load lifts the ELM into the IR and keeps the translator's type on each expression (`ARCH-TYPE-DIRECTED-LOWER`). `OnlyKernelNodes` runs after Load in every build, so no unmodeled ELM node reaches Normalize. When verifiers are on, `WellFormedLibrary` also runs after Load.

Two steps fall outside the diagram. Before Load, the cqframework `cql-to-elm` translator turns the CQL into ELM, in process. Between Load and Resolve, the compile service turns each measure observation that targets a function into a define of that name (`MeasureObservation`), then merges the library's dependencies into one library and drops what no target reads (`LibraryLinker`, [Knowledge](#knowledge)).

Load keeps each expression's translator result type (the ELM `resultTypeSpecifier`, else its `resultTypeName`) beside its fields. A rebuild keeps that type, and a node that a stage builds has none. `TypeAgreementSpec` compares the IR's typer with the translator's type at every node of the corpus, after it reads a FHIR primitive as its value's type and a choice of equal members as that member. A position where either side is `Any`, or where the translator gives a FHIR type outside the compiler's model, is not compared. Any other difference fails the test (`ARCH-TYPE-DIRECTED-LOWER`).

### Resolve

Resolve checks the IR and doesn't rewrite it. It rejects reference cycles among defines and functions (`DefineGraph.assertAcyclic`, `LANG-FUNCTION`).

### Normalize

Normalize rewrites the IR without changing its meaning. It inlines function calls, substitutes parameters, resolves codes and concepts, and gives each query binder a unique name. Its rules are these:

| Requirement | What It Does |
|---|---|
| `LANG-QUERY-SORT` | Binds each bare sort-key identifier to its query's alias (`IdentifierRefResolver`) |
| `ARCH-RESOLVED-NAMES` | Gives every query binder a name unique within its define (`BinderNames`) |
| `LANG-FUNCTION` | Inlines each call with its arguments bound. An overload resolves by the ELM call's operand types (`FunctionInliner`) |
| `LANG-PARAMETER` | Substitutes the caller's override or the default (`ParameterResolver`) |
| `LANG-TERMINOLOGY` | Resolves codes and concepts to literals (`ConceptResolver`) |
| `LANG-INTERVAL-PRECISION` | Turns a point `in` a container at a named precision into a unit interval test (`PrecisionInResolver`) |
| `DATA-MODEL-SCHEMA` | Reads a model element that an extension backs, such as `Patient.race`, from the `value[x]` slot for its type (`ExtensionValueResolver`) |
| `LANG-INTERVAL-UNCERTAINTY` | Gives each uncertain duration or age its low and high ends (`UncertaintyResolver`) |
| `LANG-QUERY-LET` | Collapses a correlated query over one source into its body (`LetQueryInliner`) |
| `LANG-QUERY` | Fuses a query whose source is a correlated filter query into one query (`CorrelatedSourceFusion`) |
| `LANG-CHOICE` | Drops the choice cast on an argument that the function body tests or casts to a member (`ChoiceArgumentCast`) |

The inlining happens before parameter binding, so a parameter read inside an inlined body is bound too. CQL doesn't allow recursive functions, and bounded recursion uses `aggregate` (CQL Developer's Guide, `LANG-FUNCTION`). The ELM already resolves each `FunctionRef` to one `FunctionDef`, and the call graph is acyclic, so inlining ends.

A binder is a source alias, a `let`, a related source, or an `aggregate` accumulator, and its name is unique within its define (`ARCH-RESOLVED-NAMES`). A define's binders are named first, outermost first. A later binder that reuses a name, and each binder of an inlined function body, takes `<name>_<k>`, so a name identifies its binder everywhere in the define. A body that binds `E` and is called with the caller's `E` therefore reads the caller's row, as CQL scoping requires. Two equal queries in one scope, and the bodies of two calls of one function with equal arguments, take equal names, because each pair is one value. Each bare sort-key identifier is bound to its query's alias before any binder is named, so equal expressions read equal values.

When verifiers are on, `WellTyped` and `ResolvedNames` run after Normalize and confirm that every node is well typed and every binder name is unique.

### Optimize

Optimize moves value-set, date, and Period predicates onto the retrieves they narrow, so a retrieve reads fewer rows (`TerminologyPushdown`, `DateRangePushdown`, `PeriodRangePushdown`, `ARCH-PUSHDOWN`).

A pushdown only has to keep a superset of the rows. The precise filters stay downstream, so a pushed predicate may keep rows that a later filter drops. The whole-measure differential runs the optimized path against the Java reference, which catches a pushdown that drops a row it should keep (`CONF-GATE-MEASURE`).

### Plan

Plan is the first half of Lower. It checks each path the CQL reads against the shape of the bound data ([Data](#data)), orders the defines so each follows the defines it reads, with ties broken by name (`passes/Schedule.scala`, `CORE-DETERMINISM`), and plans each IR node once as a value, a relation, or a reduction (`plan/Planner.scala`). A construct the planner doesn't plan fails the compile with `UnsupportedNode`.

The compiler has one lowering, the relational lowering. It lowers each define through a logical plan (`ARCH-PLAN-DAG`). A CQL define reads as a program for one patient: take this patient's encounters, keep the ones in the measurement period, and count them. The plan runs that program for every patient at once, so it restates each CQL operator in the algebra that a SQL engine plans and runs. The relational structure of a define, such as `FROM`, `JOIN`, `WHERE`, `GROUP BY`, and `EXISTS`, does the data access, and the CQL scalar semantics do the calculations: three-valued logic, precision-aware temporals, intervals, and quantities. Calculation results flow back into the relational operators, so pushdown still works over them.

The plan has three kinds of value. A scalar is one value per subject. A relation (`Rel`) is rows that each hold a subject ID, an ordinal, and a value, the form a list takes while the compiler computes over it. A reduction (`Reduce`), such as `exists`, `Count`, `First`, or `in`, turns a relation into a scalar. Each plan node is an immutable value, so two equal nodes are one node, and a value that several statements read is written once. A query binds an alias to each element of its source. In the plan, `where` becomes a filter, `return` becomes a map, and several sources become a product.

#### How Values Are Held

The compiler never collapses cardinality early. CQL collapses cardinality where the CQL says to, with `where` or `singleton from`. Each value lives in one physical form, and lowering picks the form and inserts conversions at operator boundaries (`DATA-VALUE-TAXONOMY`):

| Form | Shape | Notes |
|---|---|---|
| Literal or parameter | A literal | Not keyed by subject, such as the measurement period or a threshold |
| Context scalar | One value per subject, in a column keyed by `__subject_id` | |
| List, relation-encoded | One row per element, with `__ordinal` | The default encoding. The compiler stores a list of resources this way |
| List, array-encoded | An array column | Only at forced boundaries |
| Tuple | A struct column | |
| Choice | Typed slots per type | Mirrors FHIR `value[x]`. See [Choice Types](transforms.md#choice-types) |

A relation-encoded list is rows keyed by `__subject_id` and `__ordinal`. An array-encoded list is one array in one row. `posexplode` converts an array to a relation, and a sorted `collect_list` converts it back ([Nest and Unnest](transforms.md#nest-and-unnest)). Filters, projections, set operations, and aggregates are native on a relation, so it is the default encoding (`DATA-LIST-ENCODING`). A list is array-encoded when it is a struct field, when lists nest, when an operator takes the whole list as one argument (a positional `Indexer`, for example), or when it is a list literal such as `{ 1, 2, 3 }`. `__ordinal` is required, because CQL lists are ordered and Spark keeps no row order across a shuffle.

The planner takes each node's type from the CQL translator, and each operator takes its SQL form from its operand types:

| CQL | SQL |
|---|---|
| Boolean | `BOOLEAN`. `and`, `or`, and `not` are three-valued, as in CQL |
| Integer, Long | `INT`, `BIGINT` |
| Decimal | `DECIMAL(28,8)`. Division rounds to 8 places, and a zero divisor gives null |
| String | `STRING` |
| Quantity | `STRUCT<value DECIMAL(28,8), unit STRING>` |
| Code | `STRUCT<system, version, code, display, userSelected>` |
| Interval | A struct of its bounds |
| Date, DateTime | `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (`EXEC-CANON-TYPE`) |
| FHIR resource | The resource struct, as the bound relation holds it |

#### Lifting a Per-Patient Program

The step from one patient to all of them adds a key. A CQL list for one patient becomes a relation of `(__subject_id, __ordinal, __val)` rows for every patient, and an aggregate for one patient becomes a grouping by `__subject_id` (`ARCH-GRAIN`). Every plan node keeps the key, so no row of one patient meets a row of another unless the CQL relates them.

A nested query adds one more key. Take a define that keeps each visit that an Observation references:

```cql
define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id
```

The `with` runs once per visit `E` for one patient, so it is a dependent join (the inner relation depends on the outer row). The lowering removes the dependence by adding each visit's ordinal and value as key columns (`__k_E`, `__v_E`). The Observations join to the visits on `__subject_id`, the `such that` filters the pairs, and the `exists` groups by `(__subject_id, __k_E)`, which gives one answer per visit (`EMIT-SQL-CORRELATED-JOIN`). Each level of nesting in the CQL adds one key column, and the SQL has no correlated subquery and no lambda. The technique is loop lifting, which relational compilers for XQuery use for that language's ordered, nested loops. [Correlation](transforms.md#correlation) shows the SQL.

#### Cuts

A cut stores part of a define as a statement of its own, which the rest of the define reads by name (`ARCH-STMT-CUT`). The planner cuts where the plan changes key a second time, and never by size or node count. Each cut is named by the define that first reads it, its kind, and the hash of its SQL, and it holds the common table expressions it reads, so it stands alone. The planner makes five kinds, and each exists because a reproduction failed a hard limit without it:

- **Reduction Cuts:** A correlated reduction inside a frame that an enclosing row already keys. Without the cut, each nested reduction re-reads its enclosing input, and the analyzer depth grows with every level.
- **Input Cuts:** The frame input that a cut reads as a common table expression. Without the cut, the input is written in two statements and computed twice.
- **Let-Chain Cuts:** Two or more levels in a row that each read a column below more than once, under a `GROUP BY`, a `DISTINCT`, or a per-subject collect. A SQL warehouse that plans the aggregate over the inlined chain copies each level once per read, and its planning time grows with the depth (`CONF-GATE-WAREHOUSE-PLAN`).
- **Depth Cuts:** A frame whose next level would take its relation past 16 analyzer iterations. Spark analyzes N nested levels in about N + 3 iterations, and the bound is 25. The depth estimate weighs 1 per nested `SELECT`, 2 per `explode` or `posexplode`, and 3 per other generator (`CONF-GATE-GROWTH`).
- **Fold Cuts:** The input of an aggregate clause's recursive fold, with its rows numbered from 1 in order. Each step of the recursion reads it, so it is stored once.

A cut costs a stored statement, and the reader then scans stored rows rather than re-analyzing the query. Two details keep Spark from undoing a cut. A filter projects its predicate as a column and reads it back through a generator, so Spark does not push the filter down through the projections that make the values it reads ([Where](transforms.md#where)). Inside one statement, a `return` over a `where` of the same binder is one frame, so a value that both read is one column. No optimizer hint or barrier stands in for a cut.

#### Optimizations

`Config.Optimization` lists five optimizations, and every run applies all of them (`ARCH-OPTIMIZATION-OPTIONAL`):

- **Array Reductions (`ARCH-OPT-ARRAY-REDUCTION`):** An `exists`, `Count`, `First`, `Last`, index, `singleton from`, or `in` of a plain value over an array the row holds becomes an array function, with no rows to unnest, group, and join back.
- **Read Binders Only (`ARCH-OPT-LIFT-READ-BINDERS`):** A nested reduction's lift keeps only the enclosing binders it reads or that decide its input's ordinals.
- **Equal Cuts (`ARCH-OPT-EQUAL-CUTS`):** Two cuts with equal SQL are one statement.
- **Equal Defines (`ARCH-OPT-EQUAL-DEFINES`):** A define or cut equal to an earlier stored relation reads that relation.
- **Shared Fields (`ARCH-OPT-SHARED-FIELD`):** A field of a computed value that two readers share is one column.

`NoOptimizationsDifferentialSpec` runs the differential with the list empty, which shows that no optimization changes an answer (`CONF-GATE-NO-OPTIMIZATIONS`).

### Emit

Emit is the second half of Lower. `plan/PlanEmit.scala` writes the SQL from the finished plan. The base view comes first, and then each define is a statement that holds its value. A statement computes its values over one input, either the base view or a relation's rows. It joins flat on the subject to each define value and each reduction that it reads. A reduction groups its relation by subject and joins the result back to the base view, so a subject with no rows gets the reduction's empty answer ([Reductions](transforms.md#reductions)). [CQL to SQL Transforms](transforms.md) shows the SQL for each construct.

#### What the SQL Calls

The compiler's SQL calls no user-defined function. Each construct needs a SQL form that the engine plans as relational operators, not as a call it can't see into, so the lowering relies on these Spark SQL features:

- **Nested Types as Columns:** `STRUCT`, `ARRAY`, and `MAP` are ordinary column types. A resource stays one struct from the bound view to the define that reads it, and Catalyst prunes nested columns, so a define that reads `code.coding` scans only those leaves and not the whole resource ([data-shapes.md](../../docs/decisions/data-shapes.md)).
- **Generators with Positions:** `LATERAL VIEW posexplode` unnests an array with each element's position, which becomes the new `__ordinal`. A filter also projects its predicate as a column and reads it through `LATERAL VIEW explode(array(__pred))`. Spark keeps a filter on a generated column above its generator, so the predicate reads its columns by name instead of taking a copy of their expressions at each projection beneath it.
- **Arg-Min and Arg-Max:** `min_by(__val, __ordinal)` is `First`, and `max_by(__val, __ordinal)` is `Last`, each in one `GROUP BY` with no self-join. `Distinct` keeps the first of equal values the same way.
- **Struct Ordering:** Spark compares and orders structs field by field, so a struct whose first field is a sort key orders by that key. `collect_list` doesn't guarantee an order, so the lowering collects a list that nests back into an array as `named_struct('o', __ordinal, 'v', __val)` and sorts it with `sort_array`. `collapse` keeps the latest end as `max(named_struct('at', <instant>, 'v', <end>))`, which picks by instant and keeps the end's own precision.
- **Window Functions:** `row_number`, `lag`, and running `max` and `sum` number the rows after a sort, a union, or a product, and they solve `collapse`.
- **Recursive Common Table Expressions:** An aggregate clause that is not a running sum is `WITH RECURSIVE` with `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL`, so the recursion runs as many levels, and returns as many rows, as the longest list needs (`LANG-QUERY-AGGREGATE`).
- **Lambdas in Two Places:** The SQL writes a lambda only for a fold over the values in list order: the minimum or maximum of Dates or DateTimes whose precision can differ, and `Product` (`EMIT-SQL-RELATIONAL`). Every other list operation is a join, an aggregate, a window, a generator, a native array function, or a recursive common table expression.
- **Wall-Clock Timestamps:** A CQL Date or DateTime is `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>` (`EXEC-CANON-TYPE`). `TIMESTAMP_NTZ` holds a wall-clock time that the session time zone never shifts, so the value's own offset (`off`) and precision (`p`) sit beside it as data.
- **Per-Row Units:** A FHIR `Age` stores its unit in the data, so the unit is a column rather than a compile-time constant. The lowering maps that unit to a calendar unit per row with a `CASE` (`plan/QuantityForms.scala`) and builds the duration with `make_interval` (`plan/TemporalForms.scala`).
- **ANSI Mode and the `try_` Functions:** Under ANSI mode, an overflow or a failed cast raises an error instead of returning a wrong value (`EMIT-SQL-ANSI-MODE`). `try_cast` and `try_element_at` give null where CQL defines a per-row null (`LANG-RUNTIME-COND`), and `raise_error` fails the run where CQL requires a failure, such as a value set with several versions and none pinned (`LANG-VALUESET-VERSION`). Together they let the lowering pick, operator by operator, between a null for one patient and a failed run.
- **No Regular Expressions:** The SQL that the compiler and the client write over data rows calls no regular expression function, with one exception: a CQL `Split` read as a list is Spark's `split` at the quoted separator, because Spark SQL has no other function that splits a string into an array. `Last` of a `Split` at a separator that cannot overlap itself is the text after its last occurrence. Date and date-time text is cut from its offset with fixed-position string functions. The offset is the last characters of the text, `Z`, `+hh:mm`, or `-hh:mm`, so text with a line terminator after its offset has no offset. The structure census asserts the rule on every corpus entry (`EMIT-SQL-NO-REGEX`, `CONF-GATE-STRUCTURE`).
- **Session Temporary Tables:** Spark inlines a common table expression at each read, so when a statement reads one several times, Spark analyzes and computes it again at each read. `CREATE OR REPLACE TEMPORARY TABLE` stores the rows once for the session, and each reader reads the stored rows without analyzing their query again. The lowering writes stored defines and cuts this way (`ARCH-STMT-CUT`, `DATA-MATERIALIZE-STORAGE`).

#### Defines as Views or Tables

Every `ExpressionDef` lowers to a SQL relation, such as a view, a temporary table, or a table, that holds its result (`DATA-DEFINE-DF`). The materialize policy chooses between them (`SqlMaterialization`, `DATA-MATERIALIZE`, `DATA-MATERIALIZE-POLICY`). Under the default `costly`, the populations and the defines that prune rows are stored, as barriers that cut the Catalyst plan on deep graphs. Storage is a session temporary table by default (`DATA-MATERIALIZE-STORAGE`). The `materialize.mode`, `materialize.as`, and `materialize.schema` keys set the policy and the storage ([Keys](service.md#keys)). A define that reads another joins to its relation on the subject. `emit.object_prefix` starts each object name with a prefix, so two libraries with a define of the same name do not overwrite each other in one session (`EMIT-SQL-OBJECT-PREFIX`). The compiler's default is no prefix, and the client's `exec()` on Spark sends a prefix of each run's own.

`Count("Visits In Period")` reads the visits and counts them per subject. The planner keeps the list of visits as rows and does not box it into an array. A list define of resources is published as its rows, and a Date or DateTime is published as CQL text, which a reader converts back to its type.

A `temp_table` barrier is created with `CREATE OR REPLACE TEMPORARY TABLE`. A `table` barrier runs `DROP TABLE IF EXISTS` first and then `CREATE TABLE`, so a run that creates `table` barriers replaces them. Outside the pipeline compile, every reference to a `table` barrier reads `<schema>.<name>`.

#### Barrier Reasons

A define is stored as a barrier when the materialize decision chooses to store it, and the decision keeps one reason. The result reports the reason for each define (`SqlMaterialization.Decision`).

| Reason | Set When |
|---|---|
| `population` | The define is a measure population. |
| `valueset` | A retrieve filters by a code or value set. |
| `date` | A retrieve has a folded date range or a Period scan window. |
| `profile` | A retrieve has a profile constraint (`LANG-RETRIEVE-PROFILE`). |
| `filter` | A query has a `where`, `with`, or `without`. |
| `passthru` | A bare unfiltered retrieve. It stays a view under `costly`. |
| `pushdown` | A query reads a sibling define that is already staged. It stays a view. |
| `scalar` | A scalar or reduction over one subject. It stays a view. |
| `base` | The base view, which stays a view. |
| `mode-all` | `materialize.mode = all` stores the define. |
| `mode-none` | `materialize.mode = none` makes the define a view. |

Under `costly`, a define is a barrier when any of the first five reasons applies, and a view otherwise.

#### What a Result Looks Like

Every define's output column is `__val` (`EMIT-SQL-VALUE-COLUMN`, `DATA-VALUE-CARRIER`). It is a scalar for a primitive, a struct for a tuple or resource, and an array for an array-encoded list. The define's name is the object's name, not a column's. A consumer reads `SELECT __val FROM <object>` for any define. The row shape travels as metadata (`ARCH-NO-RUNTIME-SCHEMA`):

| Row Shape | Schema | Rows |
|---|---|---|
| `scalar` | `(__subject_id, __val)` | One per subject |
| `relation` | `(__subject_id, __ordinal, __val)` | One per element, in `__ordinal` order |

A list define whose rows come from a retrieve, such as `[Encounter]` or a query over it, has the `relation` shape. A list literal has the `scalar` shape, with the whole list as an array in `__val`.

A reader of a result reads through a read projection (`SqlValueRead`). Each define shape publishes it as `valueRead`, a SQL expression over `__val`. A define stores a date-time as its text in the evaluation offset, and the projection appends that offset, as a literal, to each millisecond-precision date-time that the value's type reaches: the value itself, an interval's bounds, a list's elements, and a tuple's elements. A coarser date-time keeps no offset, as the reference renders it, and a date-time inside a Choice value reads with no offset. The reader gets an offset-bearing value (`LANG-DATETIME-OFFSET`, `LANG-EVALUATION-OFFSET`). The client's `exec()` frames and the conformance harness read through this projection (`DateTimeOffsetReturned` checks it). A value with no date-time is read as `__val` itself.

The double-underscore namespace `__*` is reserved (`spark/SystemColumns.scala`). The bound relations may not use it ([The Contract](../../docs/data-contract.md#the-contract)). The reserved columns are:

| Column | Purpose |
|---|---|
| `__subject_id` | The subject's identifier, the grouping and join key |
| `__ordinal` | Element order in a relation-encoded list |
| `__val` | The one payload column of every define |
| `__resource` | The resource struct a retrieve returns, the view's `resource` passed through |
| `__resource_id`, `__resource_type` | A resource's identity in the engine's handle for an element of a mixed list. A resource itself has neither |
| `__choice` | The choice discriminator |

The compiler produces two kinds of output for each run (`DATA-EXPORT`). The first is each define's result as a relation of its CQL type: population membership, resources, or scalars. The second is the identity of the source resources behind each result, which is each resource's type and its own `id`. A resource value has no lineage field. Its type is the define's declared type. In a list of mixed types, the handle for each element holds the type as `__resource_type`, beside the `__choice` tag. Building a `MeasureReport` or a QRDA file from these outputs is outside the compiler.

### Running the Script

The client's `exec()` runs the statements in order on the caller's Spark session, after it checks that ANSI mode is on ([Session Requirements](service.md#session-requirements)), and then reads each target define from its object. A durable run (`materialize()`) on a SQL warehouse runs each stored statement once the statements it reads are done, with up to 4 in flight by default (`RUN-CLIENT-PARALLEL-DEFINES`). A run of a notebook's session library also makes each define it ran a temporary view named after the define, so a `%sql` cell can read it by name (`SVC-NOTEBOOK-SESSION-SCOPE`).

## Extension Points

The compiler takes four kinds of addition:

- **New Data Model:** A new retrieve binding and model binding behind the model interface (`ARCH-SEAMS`, [Data](#data)).
- **New Terminology Source:** A new value-set table. The compiler does not change.
- **New Optimization:** A `Config.Optimization` entry that the planner checks, and a test that shows it changes no answer (`CONF-GATE-NO-OPTIMIZATIONS`).
- **New Operator:** An IR node, its lowering, and a conformance test (`compiler/conformance/src/test/resources/cql/operators/`).
