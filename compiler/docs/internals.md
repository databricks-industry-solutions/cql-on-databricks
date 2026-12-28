# Compiler Internals

The compiler turns CQL input into a Spark SQL output that evaluates every define for every subject at once. This guide walks through that process: how the library, the data, and the terminology reach the compiler, what the compiler does with each, and how the plan it builds becomes SQL. The compiler reuses the cqframework translator and its ELM (Expression Logical Model, the machine-readable form of CQL), so CQL is the input, and ELM is a build artifact (never committed). What the compiler implements is operator execution, using a superset of [relational algebra](#a-superset-of-relational-algebra), which it writes as set-at-a-time SQL. In addition, the Java CQF engine provides the ground truth for all conformance tests ([conformance.md](conformance.md)).

## The Example

We'll use the following CQL as an example throughout this guide.

```cql
library GuideWalkthrough version '1.0.0'
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Diabetes": 'http://example.org/vs/diabetes'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2023-01-01T00:00:00, @2024-01-01T00:00:00)

context Patient

define "Diabetes Conditions": [Condition: "Diabetes"]
define "Has Diabetes": exists "Diabetes Conditions"
define "Visits In Period": [Encounter] E where E.period during "Measurement Period"
define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O such that O.encounter.reference = 'Encounter/' + E.id
define "Visit Count": Count("Visits In Period")
```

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

The data model is FHIR R4 (the only implemented data model today). Typing and lowering reach the model through one interface, so the compiler can take another model, such as QDM, without changing them ([The Model behind the Types](#the-model-behind-the-types)). Each retrieve reads the relation that the compile request binds to it: a table, a view, a volume folder, or a DataFrame. The relation returns a `resource` struct, as [The Contract](../../docs/data-contract.md#the-contract) describes, and the compiled SQL reads each of its rows as `(__subject_id, __resource)`: the context key and the resource struct. The binding absorbs the differences between sources, and the resource stays a struct.

#### Call Sites and Binding

Each retrieve in a compiled library is a call site, and it reads the relation that the request binds to that site (`DATA-RETRIEVER`). The compiler knows nothing of environments, users, or results. It reports its call sites and binds them from the request (`BIND-CALL-SITE`). `describe` returns every call site: each retrieve with its request, and each value-set reference. Each one records the library it is written in and its define. A site's id is its kind, an underscore, and 12 hex digits of a hash of its kind, library, version, define, and request, so two retrieves with the same request in one define are one site. The fields of the request, and the relations a resolver can return, are in [Resolvers and Relations](../../docs/data-contract.md#resolvers-and-relations).

Each role has a `rule`, a `sites` map, or both. For each site, the compiler uses the map's entry when there is one, and the rule otherwise. In the request above, the data rule binds a retrieve of `Observation` to `acme.data.observation`. A resolver that binds per site calls `describe` first, then sends its answers by site id:

```json
{
  "data": {
    "rule": {"schema": "acme.data", "identity": "acme.data"},
    "sites": {"retrieve_3f2a9c01b7de": {"table": "hist.data.condition_archive", "identity": "hist.data"}}
  }
}
```

`describe` lowers over placeholder relations that no SQL runs, so it needs no binding. A run whose resolvers all bind by rule makes one compiler call. A run bound per site translates the CQL twice, once in `describe` and once in the compile, because the per-site relations are known only after `describe` (`BIND-CALL-SITE`, `BIND-PUBLISHED-VIEW`).

The compiler embeds each relation in the SQL it emits, so the SQL records which relation each site used, and the client never patches that SQL. `identity` is the identity of the resolver that answered, and a kept result's fingerprint covers it (`CLIENT-RESOLVER-IDENTITY`). A request fails in three cases:

- **Unbound Site:** A site with no relation fails the compile. A request that binds no data compiles only CQL that retrieves nothing.
- **Two Answers for One Library:** Two different answers for one library name and version fail, as [Knowledge](#knowledge) describes.
- **Retired Keys:** A request that includes `sources`, `dataSource`, or `libraries` is refused.

#### Shapes

The `shapes` entry holds the columns of each bound type's relations (`DATA-MODEL-SUBSET`). The compiler reads no catalog, so the client supplies the shapes:

- **Environment Views:** Every column of an environment's views comes from one `information_schema` query, run once per client session (about 1.5 s warm on a SQL warehouse).
- **Tables Bound per Site:** Each table's columns come from its catalog's `information_schema` at each bind.
- **DataFrames on the Contract:** Each DataFrame's own columns.
- **Reshaped Volumes and DataFrames:** The stock shape that the reshape produces.

A bind reads each shape from `information_schema` and never from `DESCRIBE TABLE`, which cuts a struct of many fields short. Two relations of one type with different shapes fail before the compile. `sema.ResourceShape` checks each shape when the request is read and reports every problem at once, and a retrieved type with no shape fails the compile.

The shape decides two things. It decides which paths compile (`DATA-PATH-IN-SCHEMA`), as the [data contract](../../docs/data-contract.md#the-stock-shape) describes. A navigation is checked where it starts, so the check sees the shape where the navigation ends. A start that does not trace to a retrieve, and a compile that binds no data, are checked against FHIR R4 alone. The shape also decides which `value[x]` slots lowering reads (`sema.ViewSlots`). A slot the shape leaves out holds no value on any row, so `value is null`, type tests, casts, and choice reads test only the slots the shape holds. A nested type's slots are those its values have anywhere in the request's shapes. The SQL reads no field that the relation does not return.

#### The Base View and the Scan

Every script starts with the base view, one row per subject. Here the subject is a patient. The inner select reads the bound relation's `resource` as `__resource`, and the base view exposes it as the column `Patient`, so a define can read `Patient.birthDate`:

```sql
CREATE OR REPLACE TEMP VIEW __frame_base AS
SELECT __subject_id, __resource AS Patient
FROM (SELECT CAST(resource.id AS STRING) AS __subject_id, resource AS __resource
      FROM acme.data.patient)
```

`__subject_id` is the subject key, and every relation the script makes has it as a column. The bound relation returns only `resource` and the optional root columns, never a `__*` column (`DATA-SYSTEM-COLUMNS`), so the script computes `__subject_id` itself, by the rules in [The Subject Key](../../docs/data-contract.md#the-subject-key). Here it comes from `resource.id`, because `acme.data.patient` has no `patient_id` column.

A define that gives one value per subject starts from this view and left-joins what it reads. A subject with no data still has a row, and it gets the define's empty answer.

A retrieve becomes a scan of its call site's relation. The scan keys each resource by its subject and numbers the resources of a subject by id, so each list has an order that the data decides:

```sql
SELECT __subject_id,
       row_number() OVER (PARTITION BY __subject_id ORDER BY CAST(__resource.id AS STRING) ASC) AS __ordinal,
       __resource AS __val
FROM (SELECT substring_index(resource.subject.reference, '/', -1) AS __subject_id, resource AS __resource
      FROM __site_retrieve_75d0615a4cbb) AS __m
```

The harness binds each site to a view named `__site_retrieve_<hash>`. In the product, the caller binds it. `__resource` is the view's `resource`, passed through and never rebuilt.

#### The Model behind the Types

The compiler checks and types CQL against a superset: FHIR R4 for the modeled resources. The model is generated at build time from the FHIR R4 XSDs (`BUILD-FHIR-CODEGEN`). The output is deterministic (`TECH-DETERMINISM`), and the generated code is not committed. The generated model is plain data with no Spark or FHIR library dependency, and the compiler has no runtime FHIR (HAPI) dependency. It never asks Spark for a schema while it compiles (`ARCH-NO-RUNTIME-SCHEMA`), and typing and lowering make no Spark call for any library (`TYPE-OFFLINE-COMPILE`).

Typing and lowering reach FHIR-specific facts through one interface (`ARCH-SEAMS`, `DATA-MODEL-SEAM`). For a type and an element path, it answers four questions: the element's type, its cardinality, its choice slots, and the physical schema of a resource. Typing and lowering use only that interface and the `CqlType` lattice, so the compiler can take another data model without changing them. FHIR R4 is the only implementation. The interface becomes a `DataModel` trait only when a second model arrives (`ARCH-DATAMODEL-TRAIT`).

A CQL model surfaces FHIR extensions as elements. The build reads each model's extension urls and value types, and it generates the values the compiler reads (`BUILD-MODEL-EXTENSIONS`). A model type that the model info bases on a System type is generated as that type. QI-Core's `NotDoneRecorded` is a DateTime, its `DoNotPerformReason` is a Concept, and its `ServiceRequestStatus` is a String, so a value of each reads as the data holds it (`BUILD-MODEL-VALUE-TYPES`). An extension whose target has another shape, such as an extension on a nested element, is left out, and a read of it fails in Spark. Resources are typed structs, not `VARIANT` or JSON strings (`DATA-MODEL-STATIC-STRUCT`). A struct stores each field as its own column, so a query reads only the columns it navigates. A heterogeneous choice uses the flat choice encoding (`EMIT-SQL-FLAT-CHOICE`), not a `VARIANT`. A complex type that keeps no fields is omitted rather than written as an empty `STRUCT<>`, because table formats reject an empty struct column (`DATA-NO-EMPTY-STRUCT`). The rationale for the struct is in [resource-schema.md](../../docs/decisions/resource-schema.md).

The compiler holds two views of each type. `CqlType` is the semantic type, so `Patient.birthDate` is a `Date`, and it drives operator dispatch. The physical schema types the same element as an ISO `string`, which becomes a temporal struct at use. A Retrieve has the resource's structured type, and navigation into modeled elements is typed from the model. Unmodeled navigation stays `AnyType` (`TYPE-FHIR-MODEL`). Lowering reads every schema it needs from the model, never from a live frame (`DATA-SCHEMA-CONTRACT`, `DATA-CONTEXT-RESOURCE`).

#### Reading Only What a Define Navigates

A resource passed through a plan is wide at analysis time, before Catalyst can prune columns. `passes.RetrieveDemand` finds, per resource type, the top-level fields the library navigates anywhere, and `describe` returns the result as `retrieveDemand`. A resource that escapes the analysis is demanded whole (`ARCH-RETRIEVE-PROJECT`). The SQL reads a bound relation's `resource` as it is and never rebuilds it, so Catalyst's nested-column pruning narrows each scan to the paths the plan reads. A JVM `DataProvider` is given that demand and may read only those fields (`BIND-ESCAPE`). A heterogeneous choice has a handle of identity columns and the fields that consumers navigate (`ARCH-RESOURCE-HANDLE`).

In the JVM test harness, the data and terminology inputs are the `DataProvider` and `TerminologyProvider` traits (`retrieve/`). Each has one method, `retrieve` and `expand`, so a test can wire in-memory adapters.

### Terminology

Expanded value sets are relations of `(valueset_id, version, system, code)` rows, where `version` is FHIR `ValueSet.version` (`DATA-TERMINOLOGY-ADAPTER`). Expansion happens outside the compiler, which reads the expansions and never expands a value set. A terminology rule or site entry is a list of such relations, in precedence order.

A membership test reads its set from the first relation that holds it, filtered to the one version it needs (`LANG-VALUESET-VERSION`, [Value-Set Filter](transforms.md#value-set-filter)). It then lowers to a semi-join against that set, so an overlay of a development terminology over a published one replaces a value set rather than merging it (`CLIENT-RESOLVER-OVERLAY`). A membership test with no terminology fails the compile rather than emit a wrong plan (`CORE-NO-SILENT-MISLOWER`).

In `GuideWalkthrough`, `[Condition: "Diabetes"]` collects the expansion once and keeps a Condition when one of its codings is in it:

```sql
... CROSS JOIN (SELECT ... collect_list(named_struct('system', system, 'code', code)) AS __codes ...) AS __vsc
WHERE arrays_overlap(arrays_zip(__resource.code.coding.system, __resource.code.coding.code), __vsc.__codes)
```

The step that collects the expansion fails the run when the value set is in no bound relation, or when it holds several versions and the library pins none. [Value-Set Filter](transforms.md#value-set-filter) shows the whole statement.

### Output

What comes out is a script and its metadata. The script has a base view, one statement per define, and a statement for each [cut](#cuts) the planner makes inside a define, and each statement comes after the statements it reads. The client runs it on a SQL warehouse or on Spark ([Running the Script](#running-the-script)).

Each define is evaluated across every subject at once (`ARCH-SET-EVAL`). A subject is a row of the context resource, identified by its subject ID. In the `Patient` context, the subject ID is the patient's ID. `Population` and `Unfiltered` have no per-subject grouping, so the whole population is evaluated as one subject ([Contexts](transforms.md#contexts)). The compiler walks the define graph once and lowers each define over all subjects, never walking the ELM tree once per patient.

Each define also keeps its natural grain (`ARCH-GRAIN`). A scalar is one value per subject. A list of resources is one row per element, keyed by subject ID and ordinal (the element's position in its subject's list), instead of one array per subject. A consumer at the same grain then filters and projects the rows rather than joining and exploding them.

## From ELM to a Plan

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
- **Logical Plan:** Each define as values, relations, and reductions over subjects, with each IR node planned once (`ARCH-PLAN-DAG`). [The Plan](#the-plan) describes it.
- **Spark SQL:** The script the caller runs, with its metadata. It has the base view, then one statement for each cut and each define, and each statement comes after the statements it reads.

The arrows are the transitions:

- **Load:** Lifts the ELM into the IR and keeps the translator's type on each expression.
- **Resolve:** A check first rejects any ELM node the IR doesn't model, in every build. Resolve then rejects reference cycles among defines and functions.
- **Normalize:** Rewrites the IR without changing its meaning. It inlines function calls, substitutes parameters, resolves codes and concepts, and gives each query binder a unique name. When verifiers are on, checks after Normalize confirm that every node is well typed and every binder name is unique.
- **Optimize:** Moves value-set, date, and Period predicates onto the retrieves they narrow, so a retrieve reads fewer rows. A pushed predicate keeps a superset of the rows, and the precise filter still runs later.
- **Plan:** The first half of Lower. It checks each path the CQL reads against the shape of the bound data, orders the defines so each follows the defines it reads, and plans each IR node once as a value, a relation, or a reduction. A construct the planner doesn't plan fails the compile.
- **Emit:** The second half of Lower. It writes the SQL from the finished plan: the base view, the cuts each define needs, and each define as a view or a stored relation, as the materialization policy chooses.

Two steps fall outside the diagram. Before Load, the cqframework `cql-to-elm` translator turns the CQL into ELM, in process. Between Load and Resolve, the compile service turns each measure observation that targets a function into a define of that name, then merges the library's dependencies into one library and drops what no target reads ([Knowledge](#knowledge)).

The table lists the rules in each stage. How Lower writes each construct is in [transforms.md](transforms.md).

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
| Lower | `EMIT-SQL-CORRELATED-JOIN` | Writes correlated relations as joins, with no correlated subquery and no lambda (`plan/PlanEmit.scala`) |
| Lower | `DATA-MATERIALIZE` | Picks which defines become stored barriers and which stay views (`SqlMaterialization`) |

A pushdown only has to keep a superset of the rows. The precise filters stay downstream, so a pushed predicate may keep rows that a later filter drops. The whole-measure differential runs the optimized path against the Java reference, which catches a pushdown that drops a row it should keep (`CONF-GATE-MEASURE`).

Two properties hold at every stage. A node that several paths reach is handled once (`ARCH-IR`), so the compile is linear in the graph even when the tree it stands for is exponentially larger. A construct the compiler cannot plan fails the compile with its define in the error (`CORE-NO-SILENT-MISLOWER`).

### A Define through the Stages

Take a library with a function `Double(n)` that returns `n * 2`, a parameter `Threshold` with default `3`, and a define `Score` that equals `Double(2) + Threshold`. Load lifts `Score` into an `Add` node whose operands are a `FunctionRef` and a `ParameterRef`. Normalize inlines the call, so the first operand becomes `Multiply(2, 2)`. It then replaces the parameter reference with its default, so `Score` becomes `Add(Multiply(2, 2), 3)`. Lower sees only arithmetic. It writes `Score` as one column of one statement over the base view, one value per subject.

The inlining happens before parameter binding, so a parameter read inside an inlined body is bound too. CQL doesn't allow recursive functions, and bounded recursion uses `aggregate` (CQL Developer's Guide, `LANG-FUNCTION`). The ELM already resolves each `FunctionRef` to one `FunctionDef`, and the call graph is acyclic, so inlining ends.

### Binder Names

Normalize gives every query binder a name unique within its define. A binder is a source alias, a `let`, a related source, or an `aggregate` accumulator (`ARCH-RESOLVED-NAMES`). A define's binders are named first, outermost first. A later binder that reuses a name, and each binder of an inlined function body, takes `<name>_<k>`, so a name identifies its binder everywhere in the define. A body that binds `E` and is called with the caller's `E` therefore reads the caller's row, as CQL scoping requires. Two equal queries in one scope, and the bodies of two calls of one function with equal arguments, take equal names, because each pair is one value. The `ResolvedNames` verifier checks the rule after Normalize. Each bare sort-key identifier is bound to its query's alias before any binder is named, so equal expressions read equal values.

### Checks between Stages

The verifiers check each stage's output, so a bug surfaces at the stage that caused it (`CONF-VERIFIER`). `OnlyKernelNodes` runs after Load in every build, so no unmodeled ELM node reaches Normalize, and `DefineGraph.assertAcyclic` runs in Resolve. When `verifiers.enabled` is `true`, the default, `WellFormedLibrary` also runs after Load, and `WellTyped` and `ResolvedNames` run after Normalize. Lower fails with `UnsupportedNode` on any node it does not plan.

Load keeps each expression's translator result type (the ELM `resultTypeSpecifier`, else its `resultTypeName`) beside its fields. A rebuild keeps that type, and a node that a stage builds has none. `TypeAgreementSpec` compares the IR's typer with the translator's type at every node of the corpus, after it reads a FHIR primitive as its value's type and a choice of equal members as that member. A position where either side is `Any`, or where the translator gives a FHIR type outside the compiler's model, is not compared. Any other difference fails the test (`ARCH-TYPE-DIRECTED-LOWER`).

## The Plan

The compiler has one lowering, the relational lowering. It lowers each define through a logical plan (`ARCH-PLAN-DAG`). A CQL define reads as a program for one patient: take this patient's encounters, keep the ones in the measurement period, and count them. The plan runs that program for every patient at once, so it restates each CQL operator in the algebra that a SQL engine plans and runs. The relational structure of a define, such as `FROM`, `JOIN`, `WHERE`, `GROUP BY`, and `EXISTS`, does the data access, and the CQL scalar semantics do the calculations: three-valued logic, precision-aware temporals, intervals, and quantities. Calculation results flow back into the relational operators, so pushdown still works over them.

The plan has three kinds of value. A scalar is one value per subject. A relation (`Rel`) is rows that each hold a subject ID, an ordinal, and a value, the form a list takes while the compiler computes over it. A reduction (`Reduce`), such as `exists`, `Count`, `First`, or `in`, turns a relation into a scalar. Each plan node is an immutable value, so two equal nodes are one node, and a value that several statements read is written once. A query binds an alias to each element of its source. In the plan, `where` becomes a filter, `return` becomes a map, and several sources become a product.

### How Values Are Held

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

### A Superset of Relational Algebra

Codd's relational algebra works on relations that are sets of flat tuples. In its usual textbook form, it has six operators: selection (σ), projection (π), product (×), union (∪), difference (−), and rename (ρ). Join, semi-join (⋉), and anti-join (▷) are built from them. A SQL engine plans in this algebra, so a lowering that stays in it gets join reordering, predicate pushdown, and parallel execution from the engine. An opaque function call, by contrast, hides its shape from the planner ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).

The plan (`plan/Plan.scala`, `ARCH-PLAN-DAG`) keeps those operators and extends them in five ways. [transforms.md](transforms.md) shows the CQL constructs that need each one:

- **Bags with an Order Column:** A relation is a bag of rows, so duplicates stay, and each row has an `__ordinal` that orders the rows of one subject (`DATA-LIST-ENCODING`).
- **Grouping and Aggregation:** Grouping (γ) reduces a subject's rows to one value, as `Count`, `exists`, `First`, and the CQL aggregate functions do.
- **Outer Joins:** A left outer join to the subjects keeps a subject that has no rows, so it still gets an answer.
- **Nested Values:** A value can be a struct or an array. Unnest (μ) turns an array into rows, and nest (ν) collects rows into an array.
- **Order and Recursion:** A window over a subject's ordered rows numbers them and reads the row before. Recursion repeats a step until the step returns no rows, which a fold needs.

Each plan node has one SQL form (`plan/PlanEmit.scala`). These are the main ones:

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

### Lifting a Per-Patient Program

The step from one patient to all of them adds a key. A CQL list for one patient becomes a relation of `(__subject_id, __ordinal, __val)` rows for every patient, and an aggregate for one patient becomes a grouping by `__subject_id` (`ARCH-GRAIN`). Every node in the table above keeps the key, so no row of one patient meets a row of another unless the CQL relates them.

A nested query adds one more key. In `Visits With Observation`, the `with` runs once per visit `E` for one patient, so it is a dependent join (the inner relation depends on the outer row). The lowering removes the dependence by adding each visit's ordinal and value as key columns (`__k_E`, `__v_E`). The Observations join to the visits on `__subject_id`, the `such that` filters the pairs, and the `exists` groups by `(__subject_id, __k_E)`, which gives one answer per visit (`EMIT-SQL-CORRELATED-JOIN`). Each level of nesting in the CQL adds one key column, and the SQL has no correlated subquery and no lambda. The technique is loop lifting, which relational compilers for XQuery use for that language's ordered, nested loops (see References). [Correlation](transforms.md#correlation) shows the SQL.

### Why the Plan Extends the Algebra

Each subsection below follows one CQL construct to the extension that computes it.

#### Lists Have Order and Duplicates

A CQL list is ordered and keeps duplicates (`LANG-LIST`). A set has neither, so `First("Visits In Period")` has no meaning over a set, and `Count([Encounter] E return all E.status)` over 2 finished encounters counts 1 after a set projection where CQL counts 2. The plan works over bags and keeps the order as data in `__ordinal`, because Spark keeps no row order across a shuffle. Each operator that makes a list defines the new order: `Concat` puts the left rows first, `Sort` orders by its keys with ties in input order (`LANG-QUERY-SORT`), and `Product` orders by the first source, then the second.

#### An Empty Group Has No Row

`Count("Visits In Period")` is 0 for a patient with no visits. Grouping the visits by subject gives that patient no row at all, so a plain grouping drops the patient instead of answering 0. Query optimizers call this the count bug, and it appears when a correlated aggregate is rewritten as a grouping followed by an inner join. The lowering joins each grouped result back to the base view (one row per subject) with a left outer join, which gives the missing patient a null, and then `coalesce` supplies the answer CQL defines for an empty list: 0 for `Count` and `false` for `exists`. `Max` of an empty list is null in CQL, so a `Max` has no `coalesce`.

A relation also shows a null list and an empty list the same way, with no rows. The few operators that tell them apart, such as `is null` and `Coalesce`, read a per-subject condition beside the rows (`LANG-LIST-NULL-STATE`).

#### Three-Valued Logic Differs from SQL's

Codd's selection is two-valued. SQL adds a third value, and CQL has three values too (`LANG-3VL`), but the two languages place the unknowns differently:

- **Membership:** In CQL, `null in { null }` is `true`, because `in` of a null is true when the list holds a null (CQL Reference, List Operators, In). In SQL, `NULL IN (NULL)` is null. The lowering writes membership, `distinct`, `except`, and `intersect` with null-safe equality (`<=>`).
- **Precision:** In CQL, `@2012 < @2012-05-01` is null, because a date known only to the year might fall on either side of May 1. A SQL timestamp has no precision, so the comparison is always true or false. The lowering holds each date's precision as data and compares at the precision both values have (`LANG-INTERVAL`).

Equivalence (`~`) is a third rule, total and always true or false. [Equality and Equivalence](transforms.md#equality-and-equivalence) has the rules for each type.

#### A Resource Is a Tree

A FHIR Condition holds its codes as `code.coding`, an array of structs, inside a resource that has dozens of other nested elements. Codd's algebra assumes first normal form, where every value is atomic, so a resource stored that way becomes one table per repeating element, and a measure joins those tables for each path it reads. The plan keeps each resource as one nested value and unnests only where a computation iterates. A value-set test reads the codings in place, `arrays_overlap(arrays_zip(code.coding.system, code.coding.code), <expansion>)`, which works like a semi-join against the expansion (`LANG-TERMINOLOGY`), without a row per coding.

#### A Fold Is Not an Aggregate

The aggregates that grouping offers (`count`, `sum`, `min`, `max`) give the same answer in any row order, which lets the engine split a group across workers and combine the parts. A CQL `aggregate` clause is a left fold: each step reads the running value and the next element, in order (`LANG-QUERY-AGGREGATE`). A medication rollout (the fixture `AggregateRollout`) moves each supply interval to start after the one before it ends, so each interval's start depends on every interval before it. A particular fold can have a closed form, but a step can be any CQL expression, so the general fold needs iteration, which relational algebra lacks (it can't compute a transitive closure, even with grouping added). The lowering writes the fold as a recursive common table expression, a least fixpoint with one level per row of the longest list. A running sum of numbers is the exception, since addition gives the same total in any grouping of the rows, so it lowers as a `sum`.

`Min` and `Max` of Dates and DateTimes at mixed precision need a fold too. `@2012` and `@2012-05-01` have no order between them, so a set of such dates has no total order, and SQL's `max` assumes one. The lowering follows the reference engine's left fold over the values in order ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).

#### Merging Intervals in One Ordered Pass

`collapse` merges the intervals of a list that overlap or meet. An interval starts a new merged interval when its start falls after the successor of the latest end among the intervals that start before it. The algebra can state that rule by comparing each interval with every interval that starts before it (with the successor as a scalar function), but the work grows with the square of a subject's intervals. The lowering solves it as gaps and islands instead (`EVAL-COLLAPSE-ISLANDS`). It orders each subject's intervals by start, keeps a running `max` of the ends, and uses `lag` to read that running end at the row before. A row starts an island when its start falls after the successor of that end. A running `sum` of the island starts numbers the islands, and a grouping by island number gives each merged interval its least start and greatest end.

### Expressive Power and Cost

The extensions do two different jobs. Some compute what no expression in Codd's algebra computes, however long the expression. Others replace an expression the algebra has with a cheaper one, where the algebra's form compares each row with every other row of its subject or needs the data in another shape.

Five properties of the original algebra set the line between the two:

- **No New Values:** Every value in a result appears in the input or as a constant in the query. A selection keeps rows, a projection keeps columns, and a join pairs rows, but no operator computes a new value.
- **No Row Order:** A relation is a set, so no operator can depend on which row comes first. Values can still be compared with `<`.
- **Flat Values:** Every value is atomic (first normal form).
- **Total Operators:** Every query returns a relation, never an error, and the original algebra has no null.
- **Fixed Depth:** The query fixes how many times each operator applies, so the data can't change how many steps the evaluation takes.

These extensions add expressive power:

- **New Numbers:** `count`, `sum`, `avg`, `var_samp`, `var_pop`, `count_if`, `row_number`, and a running `sum` each compute a number from several rows, which the first property rules out. The limit holds even for a yes-or-no question about a count: Codd's algebra has the expressive power of first-order logic (see Relational Completeness in References), and first-order logic can't tell a relation with an even number of rows from one with an odd number. A fixed threshold is different: `Count("Visits In Period") >= 2` is a self-join on two visits with different ids, so "at least 2 visits" fits the algebra, but the count itself doesn't. `Median` and `Mode` need counting too. Grouping (γ) is therefore a new operator rather than a shorthand for the old ones, and Klug gave the extended algebra its formal definition (see References).
- **Numbering:** `row_number()` counts the rows before each row, so it is a new number as well. With ties in the order, it isn't a function of its input, because two runs can number the tied rows differently. The lowering ends every order with a key that breaks ties (the input ordinal, the union branch, or the resource id, since the data holds one resource of a type per id), so the same input gives the same numbering (`CORE-DETERMINISM`).
- **Iteration:** A recursive common table expression repeats its step until the step returns no rows, so the data decides how many steps run. A CQL `aggregate` clause over lists of any length needs that ([A Fold Is Not an Aggregate](#a-fold-is-not-an-aggregate)). The same fold inside one row is Spark's `aggregate(array, start, (acc, x) -> step)`, which the lowering uses for `Min` and `Max` of Dates and DateTimes at mixed precision and for the `Product` aggregate function ([relational-lowering.md](../../docs/decisions/relational-lowering.md)).
- **Nulls and Errors:** Three-valued logic came after the original algebra, as an extension, so every null rule in the SQL (`coalesce`, `CASE`, and null-safe equality with `<=>`) sits outside it. So do errors. `raise_error` and the ANSI checks on overflow and casts let a query fail instead of returning a relation, and `try_cast` and `try_element_at` turn a possible failure back into a null.

These extensions lower the cost:

- **`Min`, `Max`, `AnyTrue`, and `AllTrue`:** These return a value that is already in the input, so they fit. The maximum is the value with no larger value beside it, an anti-join on `<`, and `bool_or` is an `exists`. Spark's `max` and `bool_or` read each row once, whereas the anti-join compares each row with every other row of its subject.
- **Arg-Min, Arg-Max, `lag`, and a Running `max`:** Once ordinals exist, these fit the same way. The first row is the row with no smaller ordinal in its subject, the row before is the row with the greatest smaller ordinal, and a running maximum is the maximum over the rows with smaller ordinals. Each is a join on `<` that grows with the square of a subject's rows, whereas `min_by`, `max_by`, `lag`, and a window `max` read the rows in order once.
- **Merging Intervals:** `collapse` fits too, given the successor function that decides when two intervals meet ([Merging Intervals in One Ordered Pass](#merging-intervals-in-one-ordered-pass)).
- **Nested Values:** A query that reads flat tables and returns a flat result gains no expressive power from nested values (see Wong in References). A resource could be normalized into one table per repeating element, and every query would still be expressible, at the cost of those tables and a join for each path a measure reads. `arrays_zip`, `arrays_overlap`, `array_contains`, and `element_at` compute inside one row instead, so the value-set test is a semi-join that never leaves its row ([A Resource Is a Tree](#a-resource-is-a-tree)).

A projection can compute `f(row)`, and the algebra leaves the meaning of `f` to the values it works on, so it accounts for how rows flow and not for what each function returns. What `timestampadd` gives at the end of a month, how `try_element_at` over the UCUM factor map scales milligrams to grams, and what `make_interval` does with a calendar unit read from the data are all decided inside these functions. A wrong rule in one of them changes a result without raising an error, so [transforms.md](transforms.md) gives the meaning of each operator, and the differential against the reference engine checks it ([conformance.md](conformance.md)).

## Writing the SQL

`plan/PlanEmit.scala` writes the SQL from the finished plan. The base view comes first, and then each define is a statement that holds its value. A statement computes its values over one input, either the base view or a relation's rows. It joins flat on the subject to each define value and each reduction that it reads. A reduction groups its relation by subject and joins the result back to the base view, so a subject with no rows gets the reduction's empty answer ([Reductions](transforms.md#reductions)).

### Cuts

A cut stores part of a define as a statement of its own, which the rest of the define reads by name (`ARCH-STMT-CUT`). The planner cuts where the plan changes key a second time, and never by size or node count. Each cut is named by the define that first reads it, its kind, and the hash of its SQL, and it holds the common table expressions it reads, so it stands alone. The planner makes five kinds, and each exists because a reproduction failed a hard limit without it:

- **Reduction Cuts:** A correlated reduction inside a frame that an enclosing row already keys. Without the cut, each nested reduction re-reads its enclosing input, and the analyzer depth grows with every level.
- **Input Cuts:** The frame input that a cut reads as a common table expression. Without the cut, the input is written in two statements and computed twice.
- **Let-Chain Cuts:** Two or more levels in a row that each read a column below more than once, under a `GROUP BY`, a `DISTINCT`, or a per-subject collect. A SQL warehouse that plans the aggregate over the inlined chain copies each level once per read, and its planning time grows with the depth (`CONF-GATE-WAREHOUSE-PLAN`).
- **Depth Cuts:** A frame whose next level would take its relation past 16 analyzer iterations. Spark analyzes N nested levels in about N + 3 iterations, and the bound is 25. The depth estimate weighs 1 per nested `SELECT`, 2 per `explode` or `posexplode`, and 3 per other generator (`CONF-GATE-GROWTH`).
- **Fold Cuts:** The input of an aggregate clause's recursive fold, with its rows numbered from 1 in order. Each step of the recursion reads it, so it is stored once.

A cut costs a stored statement, and the reader then scans stored rows rather than re-analyzing the query. Two details keep Spark from undoing a cut. A filter projects its predicate as a column and reads it back through a generator, so Spark does not push the filter down through the projections that make the values it reads ([Where](transforms.md#where)). Inside one statement, a `return` over a `where` of the same binder is one frame, so a value that both read is one column. No optimizer hint or barrier stands in for a cut.

### Feasibility and Optimization

Every rule of the relational lowering exists for one of three reasons: it makes the answer match the CQL Reference, it keeps the plan inside a hard limit, or it makes the plan smaller or faster. The hard limits are the run and plan time limit (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement size a warehouse accepts, and a warehouse planning time that grows with depth. A rule for a hard limit enters the base lowering only with a reproduction that fails the limit without it (`ARCH-FEASIBILITY-REPRO`). A rule that only makes the plan smaller or faster is an optimization, and the plan is correct without it. `Config.Optimization` lists the five, and every run applies all of them (`ARCH-OPTIMIZATION-OPTIONAL`):

- **Array Reductions (`ARCH-OPT-ARRAY-REDUCTION`):** An `exists`, `Count`, `First`, `Last`, index, `singleton from`, or `in` of a plain value over an array the row holds becomes an array function, with no rows to unnest, group, and join back.
- **Read Binders Only (`ARCH-OPT-LIFT-READ-BINDERS`):** A nested reduction's lift keeps only the enclosing binders it reads or that decide its input's ordinals.
- **Equal Cuts (`ARCH-OPT-EQUAL-CUTS`):** Two cuts with equal SQL are one statement.
- **Equal Defines (`ARCH-OPT-EQUAL-DEFINES`):** A define or cut equal to an earlier stored relation reads that relation.
- **Shared Fields (`ARCH-OPT-SHARED-FIELD`):** A field of a computed value that two readers share is one column.

`NoOptimizationsDifferentialSpec` runs the differential with the list empty, which shows that no optimization changes an answer (`CONF-GATE-NO-OPTIMIZATIONS`). Apart from those rules, the base lowering writes each construct one plain way, as a person would write it in SQL, with common table expressions, joins, and `GROUP BY`.

### What the SQL Calls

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

### Defines as Views or Tables

Every `ExpressionDef` lowers to a SQL relation, such as a view, a temporary table, or a table, that holds its result (`DATA-DEFINE-DF`). The materialize policy chooses between them (`DATA-MATERIALIZE-POLICY`). Under the default `costly`, the populations and the defines that prune rows are stored, as barriers that cut the Catalyst plan on deep graphs. Storage is a session temporary table by default (`DATA-MATERIALIZE-STORAGE`). The `materialize.mode`, `materialize.as`, and `materialize.schema` keys set the policy and the storage ([Keys](service.md#keys)). A define that reads another joins to its relation on the subject. `emit.object_prefix` starts each object name with a prefix, so two libraries with a define of the same name do not overwrite each other in one session (`EMIT-SQL-OBJECT-PREFIX`). The compiler's default is no prefix, and the client's `exec()` on Spark sends a prefix of each run's own.

`Visit Count` reads the visits and counts them per subject. The planner keeps the list of visits as rows and does not box it into an array. A list define of resources is published as its rows, and a Date or DateTime is published as CQL text, which a reader converts back to its type.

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

### What a Result Looks Like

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

## Purity and Determinism

State flows down the tree as an immutable `Env` (`env/Env.scala`, `ARCH-ENV`), which holds the scope chain, the context, the parameter bindings, and the `Config` (`TECH-CONFIG`). The `Config` is resolved once from the request's overrides, so nothing reads mutable session state. The keys are in [Keys](service.md#keys).

Lowering performs no Spark action, no I/O, and no shared mutation (`ARCH-PURITY`). Schema comes from types and the static FHIR R4 model, never from a running session (`ARCH-NO-RUNTIME-SCHEMA`). The compiler needs no `SparkSession`, so its output can be read and reviewed before it runs. The build enforces the boundary: `./gradlew checkNeutrality` fails if a Databricks artifact reaches `compiler/core`.

Hash-map order, the wall clock, and shuffle order never affect the output. Lists keep their order through their ordinals, so the same ELM, data, and compiler version give the same script (`TECH-DETERMINISM`).

## Known Trade-Offs

- **Struct Comparison:** Struct equality and ordering need canonical units and canonical code order (`EXEC-CANON-TYPE`).
- **Join Choice:** Choosing between a semi-join and a nested loop needs a cardinality signal, and the compiler has none.

## Extension Points

The compiler lowers only to Spark SQL (`ARCH-EXECUTE-NOT-TRANSPILE`). Within that target, four kinds of addition fit the design:

- **New Data Model:** A new retrieve binding and model binding behind the model interface (`ARCH-SEAMS`, [The Model behind the Types](#the-model-behind-the-types)).
- **New Terminology Source:** A new value-set table. The compiler does not change.
- **New Optimization:** A `Config.Optimization` entry that the planner checks, and a test that shows it changes no answer (`CONF-GATE-NO-OPTIMIZATIONS`).
- **New Operator:** An IR node, its lowering, and a conformance test (`compiler/conformance/src/test/resources/cql/operators/`).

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
