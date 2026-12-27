# Data Contract

This page answers one question: what must a user's tables look like, and how does a compiled retrieve reach them? The contract is SQL that the data owner writes. It needs no JVM code and no change to the compiler. Requirement IDs (`BIND-*`, `DATA-*`) sit beside the rules they name. The materialization settings and barrier reason codes are in [configuration.md](configuration.md).

## Two Seams

Clinical data and terminology enter the compiler through two seams. Each retrieve reads the relation that the request binds to the retrieve's call site (`DATA-RETRIEVER`). The relation returns a `resource` struct, as [The Contract](#the-contract) describes, and the engine reads each of its rows as `(__subject_id, __resource)`: the context key and the resource struct. The binding absorbs the differences between sources, and the resource stays a struct. CQL collapses cardinality only where the CQL says to, with `where` or `singleton from`.

Expanded value sets are a table of `(valueset_id, system, code)` rows (`DATA-TERMINOLOGY-ADAPTER`). Expansion happens outside the compiler, which reads the expansions and never expands a value set. In the JVM test harness, these seams are the `DataProvider` and `TerminologyProvider` traits (`retrieve/`).

## Relations and the Retrieve Request

Each retrieve in a compiled library is a call site. A data resolver (`CLIENT-DATA-RESOLVER`) answers each call site with a rule that covers every type, or with an entry for each site. A resolver that answers per site receives a `RetrieveRequest` and the site's context (`BIND-CALL-SITE`). The context names the library the retrieve is written in and its define, never the root being compiled (`EMIT-ROOT-INDEPENDENT`). So a define's SQL, and its stored result, stay the same whichever library includes it (`DEC-RESULT-IDENTITY`).

| Field | Type | Meaning |
|---|---|---|
| `fhir_type` | `STRING` | The FHIR resource type retrieved |
| `value_set` | `STRING` | The value-set id of a value-set-filtered retrieve |
| `codes` | `ARRAY<STRUCT<system STRING, code STRING>>` | The declared codes of a code-filtered retrieve |
| `date_property` | `STRING` | The FHIR element the date filter applies to |
| `date_low`, `date_high` | `STRING` | The inclusive ISO bounds of a closed literal date window |
| `parameters` | `MAP<STRING, VARIANT>` | Each parameter the define's closure uses whose default is a compile-time literal, keyed by its CQL name in the define's own library. Empty for the context's own retrieve |

An absent value is NULL, or an empty array or map. A new field gets a default, and a retired field stays, so a resolver written today keeps working (`BIND-RETRIEVE-REQUEST`). The fields are advisory (`BIND-CAPABILITY`). The compiled plan reapplies every filter above the relation, so a resolver may ignore all fields but `fhir_type`. The relation it returns must hold every resource of that type that matches the request. A relation that misses one gives a wrong result with no error.

A resolver returns a relation (`BIND-RELATION`). The relation locates the rows and never has a field mapping, so the mapping lives in the view, pipeline, or Job that produces the rows. The engine adds no mapping language of its own, and SQL on FHIR ViewDefinitions aren't used (`BIND-STD-SCOPE`):

| Kind | Names | Runs on |
|---|---|---|
| `TableRelation` | A Delta table or Unity Catalog view on the contract | Warehouse and Spark |
| `VolumeRelation` | A volume folder of `<Type>.ndjson` files or FHIR Bundles, read with `read_files` | Warehouse and Spark |
| `DataFrameRelation` | A DataFrame, on the contract or with FHIR's fields as columns | Spark only |

A DataFrame with a `resource` column is on the contract, as a table is, and passes through unchanged. Its own columns are its shape, so the compiler checks them, and a path the CQL reads that the DataFrame leaves out fails the compile (`DATA-PATH-IN-SCHEMA`). It never reads as null. A volume relation, and a DataFrame of FHIR's fields as columns, is checked and reshaped, as [Reshaping and Publishing](#reshaping-and-publishing) describes. Each volume or DataFrame relation is registered as a temporary view under a name the client owns, on the session that runs the SQL, so the compiler only ever sees table names. A DataFrame relation on a SQL warehouse run fails before the run and names the resolver. Nothing is materialized.

A relation takes no arguments. The compiled plan applies the request's filters above it, and Catalyst pushes them through a view into the scans beneath it (`BIND-PUSHDOWN`). The compiler never reads the catalog, builds a scan, or holds a `SparkSession` (`ARCH-PURITY`).

## The Contract

A data relation, a view or a table, returns one row per resource. The resource is a struct column named `resource`. It holds any subset of FHIR R4 for its type (`DATA-MODEL-SUBSET`), named and typed as FHIR JSON, with FHIR's fields only. It holds the fields its data fills. CQL that reads a field the relation leaves out fails the compile and names the path (`BIND-CONTRACT`). Beside `resource`, the relation may return three root columns, each optional, so the engine reaches rows faster:

| Column | Type | Requirement |
|---|---|---|
| `resource` | struct | The resource, a faithful subset of FHIR R4. Required |
| `patient_id` | string or integer | The subject key (`DATA-SUBJECT-KEY`) |
| `min_date`, `max_date` | date | The coarse date filter (`BIND-PREFILTER`) |

The compiler refuses any other root column, naming it, and it refuses any engine `__*` column at the root or at the top of `resource` (`DATA-SYSTEM-COLUMNS`). The view decides how it builds `resource`:

```sql
CREATE VIEW acme.data.condition AS
SELECT person_id AS patient_id,
       named_struct(
         'id', CAST(condition_id AS STRING),
         'code', named_struct('coding', array(named_struct('system', code_system, 'code', code))),
         'subject', named_struct('reference', concat('Patient/', person_id)),
         'onsetDateTime', CAST(onset_date AS STRING)) AS resource,
       least(onset_date, end_date) AS min_date,
       greatest(onset_date, end_date) AS max_date
FROM acme.ehr.conditions
```

The engine reads each row as its own `(__subject_id, __resource)`. `__resource` is `resource`, passed through and never rebuilt. `__subject_id` is the row's subject key, set as follows:

- **Patient and Patient-compartment types:** The root `patient_id`, when the view returns it. Otherwise FHIR's own field in `resource`: `id` on a Patient, or the id at the end of `subject.reference` (or of `patient`, `beneficiary`, or `for`) on a Patient-compartment type.
- **Types with no patient context:** Null, whatever `patient_id` the view returns. Medication is one example. One Medication can be named by many patients' MedicationRequests, so it belongs to no one patient.

A Patient-compartment view with neither `patient_id` nor a subject reference fails the compile, and the error names the fix.

`patient_id` works like a fully qualified key in an entity-relationship model. It is an optimization, used mostly for joins and for the subject filter, and it is also a promise. A view's `patient_id` must be the id that the other views' references name. So `acme.data.patient` returns `person_id AS patient_id` too, or no `patient_id` and an `id` with the same value. A `patient_id` that breaks the promise breaks joins with no error, just as dates that break their promise drop rows.

How a view builds `resource` decides what a query pays for it. A table that stores the struct passes it through unchanged. A view that builds the struct from columns, like the example above, is inlined into every query that reads it, so the warehouse plans the `named_struct` in each one. On the default environment's warehouse, with HypertensionBPControl over 4,000 patients, building the struct at read time cost 18 to 23% more end to end, all of it Spark planning. Execution was the same. For speed, write the view's rows to a table and publish over that table.

The compile service serves the stock shape of each type from `/resource-schema` (`SVC-RESOURCE-SCHEMA`), as [compiler-service.md](compiler-service.md) describes. The Python client exposes it as `client.resource_schema(type)` (`CLIENT-RESOURCE-SCHEMA`).

## Filter and Refine

A relation may return `min_date` and `max_date`, so the engine can prune rows on columns that the warehouse filters and clusters on before the exact predicates run (`BIND-PREFILTER`). Together the two columns cover every date in the record. Beside a retrieve's literal date range, the engine keeps rows with `max_date >= low` and `min_date <= high`, each bound widened by a day for time zones.

The retrieve's own date test runs after the coarse filter and decides each row, so a coarse filter that admits extra rows changes no answer. Dates that break the promise drop rows the CQL should see. On OSS Spark 4.0.1, a subject derived from a reference built with `concat` reached the source table as no pushed filter. The same filter on a stored key column reached the source column.

Delta collects file statistics for a table's first 32 columns by default, counting each struct field, and `resource` alone has more. A stored table therefore puts `patient_id`, `min_date`, and `max_date` before `resource`, as the reshape does. It can also list them in `delta.dataSkippingStatsColumns`. It clusters on the key with `CLUSTER BY (patient_id)`. Partitioning needs a top-level column, and these are top-level.

## Reshaping and Publishing

`cql_databricks.compiler.reshape` turns FHIR data into the contract, `(patient_id, resource)` (`BIND-RESHAPE`). It generates SQL over a named relation. The same text serves as the view behind a volume relation or a DataFrame of FHIR's fields as columns, as a published view's body, and as the query the deploy uses to write the store.

| Source | How it is read |
|---|---|
| JSON text, one resource per row | `from_json` against the model's DDL. Missing fields read as null, and extra fields are dropped. Parsed on every read |
| A structured relation, one type | The model's struct rebuilt field by field. A missing field becomes a typed null, an extra field is dropped, and a safe widening (`int` to `long`, a date to its ISO string) is cast |
| A relation on the contract | Its `resource` rebuilt the same way, with its own `patient_id` kept |

`patient_id` is the source's own `patient_id` when it has one. Otherwise it is `id` for Patient, or the trailing id of `subject`, `patient`, `beneficiary`, or `for` `.reference` on a Patient-compartment type (`Patient/<id>`, `urn:uuid:<id>`, and full URLs are all accepted). It is null for other types. The reshape reads no SQL text from its caller (`BIND-RESHAPE`).

The same walk is also the check (`BIND-SCHEMA-CHECK`). It reports every problem at once:

| Finding | Severity |
|---|---|
| A modeled field is missing | WARN, reads as null |
| A safe widening, or a field not in the model | INFO |
| A type no cast fixes safely (a timestamp for a FHIR `dateTime` string) | ERROR |
| A merged choice field, such as `value` for `valueQuantity` or `valueString` | ERROR |
| A reference or other struct stored as a JSON string, as dbignite writes them | ERROR |
| No `id`, or no reference to derive `patient_id` from | ERROR |

A source with an ERROR is refused. The check covers every field the source holds, not only the fields that one query demands. Whatever the relation, the compile then checks every path a query reads against the shape the relation returns (`DATA-MODEL-SUBSET`, `DATA-PATH-IN-SCHEMA`).

`cql_databricks.compiler.publish_data_source` writes an environment's published views over the customer's tables. It never copies data. It returns a plan that holds the SQL and every finding of the check. `run()` refuses the plan on any ERROR, and otherwise runs it as the caller (`BIND-PUBLISH`):

```sql
CREATE OR REPLACE VIEW acme.data.observation AS
<the reshape of acme.silver.observation: patient_id and resource>;
```

Each view replaces the one that selected the environment's store (`DATA-ENVIRONMENT-LAYOUT`). A type whose relation in that schema is a table fails in the warehouse, naming it, because a customer's mapping belongs in an environment of its own. Three rules apply to publishing:

- **Tables only:** A view can't name a session DataFrame or files read on the driver. Raw JSON is refused too, because a view over it would parse JSON on every query. Write `FhirJson(...).to_df(spark, type)` to a table, and publish that table.
- **Pushdown:** A view takes no arguments. It returns its whole table, a correct superset (`BIND-CAPABILITY`), and Catalyst pushes the compiled plan's filters into it.
- **Change logs:** A change log is optional in the layout, and publishing writes none.

## The Compile Request

The compiler knows nothing of environments, users, or results. It reports its call sites and binds them from the request (`BIND-CALL-SITE`). `describe` returns every call site: each retrieve with its request, each value-set reference, and each library include. Each one records the library it is written in and its define. A site's id is its kind and 12 hex digits of a hash of its context, its position in the define, and its request.

Each role has a `rule`, a `sites` map, or both. For each site, the compiler uses the map's entry when there is one, and the rule otherwise. A run in an environment sends only rules and makes one compiler call:

```json
{"data": {"rule": {"schema": "acme.data", "identity": "acme.data"},
          "shapes": {"observation": "struct<patient_id:string,resource:struct<id:string,status:string,code:struct<…>,…>>"}},
 "terminology": {"rule": [{"table": "acme.knowledge.valueset", "identity": "acme.knowledge"}]},
 "knowledge": ["<dependency ELM>", {"cql": "…", "name": "Helpers", "version": "1.0.0"}],
 "runtime": {"schema": "acme.runtime"}}
```

The data rule binds a retrieve of `Observation` to `acme.data.observation`. A resolver that binds per site calls `describe` first, then sends its answers by site id:

```json
{
  "data": {
    "rule": {"schema": "acme.data", "identity": "acme.data"},
    "sites": {"retrieve_3f2a9c01b7de": {"table": "hist.data.condition_archive", "identity": "hist.data"}}
  }
}
```

The `shapes` entry holds the columns of each bound type's relations (`DATA-MODEL-SUBSET`). The compiler reads no catalog, so the client supplies the shapes:

- **Environment views:** Every column of an environment's views comes from one `information_schema` query, run once per client session (about 1.5 s warm on a SQL warehouse).
- **Tables bound per site:** Each table's columns come from its catalog's `information_schema` at each bind.
- **DataFrames on the contract:** Each DataFrame's own columns.
- **Reshaped volumes and DataFrames:** The stock shape that the reshape produces.

The client does not read `DESCRIBE TABLE`, because it cuts a struct of many fields short. Two relations of one type with different shapes fail before the compile.

The compiler embeds each relation in the SQL it emits, so the SQL records which relation each site used. A site with no relation fails the compile, and the error names it. `identity` is the identity of the resolver that answered, and a kept result's fingerprint covers it (`CLIENT-RESOLVER-IDENTITY`). The client never patches the SQL that the compiler returns. The `knowledge` field is the root's include closure. The client may resolve it per include site, and one name and version is one library in a compile, so two different answers for it fail. A request that binds no data compiles CQL that retrieves nothing, and a retrieve in it fails, naming its site. A request that includes `sources`, `dataSource`, or `libraries` is refused, naming the field. `describe` lowers over placeholder relations that no SQL runs, so it needs no binding. A run whose resolvers all bind by rule makes one compiler call. A run bound per site translates the CQL twice, once in `describe` and once in the compile, because the per-site relations are known only after `describe` (`BIND-CALL-SITE`, `BIND-PUBLISHED-VIEW`).

A terminology rule or site entry is a list of relations of `(valueset_id, version, system, code)` rows, in precedence order. `version` is FHIR `ValueSet.version`. A membership test reads its set from the first relation that holds it, filtered to the one version it needs (`LANG-VALUESET-VERSION`). It then lowers to a semi-join against that set. An overlay of a development terminology over a published one therefore replaces a value set rather than merging it (`CLIENT-RESOLVER-OVERLAY`). A membership test with no terminology fails the compile rather than emit a wrong plan (`CORE-NO-SILENT-MISLOWER`).

## Environments and Change Logs

An environment's data is its tables or views whose role is `data` (`DATA-ENVIRONMENT-LAYOUT`). There is one per FHIR type, named for the type in lower case. A run binds them by name (`BIND-PUBLISHED-VIEW`). `EnvironmentResolver` finds environments by their name and role tags, and it returns the default environment or one named environment (`CLIENT-ENVIRONMENT`, `CLIENT-ENVIRONMENT-RESOLVER`). A retrieve of a type with no such table or view fails in the warehouse and names the type. The [client README](../client/README.md) says what an environment is.

| Object | Required | What it is |
|---|---|---|
| `<type>` (`patient`, `condition`, and so on) | One per type that a measure retrieves | A table or view that returns one FHIR type's resources |
| `change_log` | No | `(parameters, changed_at)`: which evaluation sets changed (`DATA-CHANGE-LOG-PERIODS`) |

Your tables become FHIR through your own logic, inside views, in an environment of your own. The default environment holds tables, which the deploy loads. If your tables already hold one FHIR type each, `publish_data_source` writes the views for you (`BIND-PUBLISH`).

The Explorer's run list reads `change_log` to show when an evaluation period last changed. Durable calculations don't read it, so you decide when to refresh them. A change time must be the moment the data changed: the load time, the commit time, or `meta.lastUpdated`. It must never be a clinical date. Deletes must move it.

Value-set expansions are the environment's `valueset` table. Libraries and measures are its `library` and `measure` tables. All three belong to the knowledge role. The deploy writes those tables for the default environment. Elsewhere, whoever the implementer grants writes them, and nothing the client does writes them (`DEC-NO-CONTENT-PUBLISHING`). A user's own measures and value sets are files in a folder. They are imported with `CONTENT-IMPORT-MEASURES` and read with the folder resolvers.

Two environments ship with this repository:

- **Synthetic Population Small (`synthetic-population-small`):** The default environment. It holds the patients in `examples/data`, about 1,000 synthesized patients per measure, and the example measures. `scripts/deploy/deploy.sh` builds it in `uc_catalog` (`DEPLOY-DEFAULT-ENVIRONMENT`, `DATA-SYNTH-SMALL`).
- **Synthetic Population Large (`synthetic-population-large`):** Synthesized cohorts with expected results for each patient. It is an environment of its own, held in schemas prefixed `large_` in a catalog that its builder chooses. The builder runs outside this repository (`DATA-SYNTH-LARGE`).

## The Stock Shape and the Superset

The compiler checks and types CQL against a superset: FHIR R4 for the modeled resources. The model is generated at build time from the FHIR R4 XSDs (`BUILD-FHIR-CODEGEN`). The output is deterministic (`TECH-DETERMINISM`), and the generated code is not committed. The generated model is plain data with no Spark or FHIR library dependency. The compiler has no runtime FHIR (HAPI) dependency. The compiler never asks Spark for a schema while it compiles (`ARCH-NO-RUNTIME-SCHEMA`), and typing and lowering make no Spark call for any library (`TYPE-OFFLINE-COMPILE`).

FHIR-specific facts sit behind a seam (`ARCH-SEAMS`, `DATA-MODEL-SEAM`). For a type and an element path, the seam answers four questions: the element's type, its cardinality, its choice slots, and the physical schema of a resource. Typing and lowering use only the seam and the `CqlType` lattice. FHIR R4 is the only implementation. The seam becomes a `DataModel` trait only when a second model arrives (`ARCH-DATAMODEL-TRAIT`).

Each relation that a compile binds returns a subset of the superset, which is its shape. The shape is a `resource` struct with any of the superset's fields, at any depth and in any order, and optionally the root columns `patient_id`, `min_date`, and `max_date`. `id` is required. `sema.ResourceShape` checks each shape when the request is read, and it names every problem at once. A retrieved type with no shape fails the compile.

The shape decides two things. It decides which paths compile (`DATA-PATH-IN-SCHEMA`): a navigation to an element that the bound shape leaves out fails the compile and names the path, as in "`Condition.clinicalStatus` is not in this environment." A `value[x]` choice that none of its typed slots the shape holds fails the same way, and so do the fields that a retrieve's own filters read: its code, its date, a period pre-filter, and a profile's `meta.profile`. `contained` and an extension on a primitive fail as not supported. A navigation is checked where it starts, so the check sees the shape where the navigation ends. A start that does not trace to a retrieve, and a compile that binds no data, are checked against FHIR R4 alone. The shape also decides which `value[x]` slots lowering reads (`sema.ViewSlots`). A slot the shape leaves out holds no value on any row, so `value is null`, type tests, casts, and choice reads test only the slots the shape holds. A nested type's slots are those its values have anywhere in the request's shapes. The SQL names no field that the relation does not return.

The stock shape is FHIR R4 JSON with some fields left out. The reshape, the deploy's population lander, and the store write all produce it, and `/resource-schema` serves it (`DATA-MODEL-SCHEMA`). Nothing is moved or renamed. Any FHIR JSON reads into it, and a field that it leaves out is dropped on read. The main rules are these:

| FHIR shape | Spark encoding |
|---|---|
| Primitive | A JSON-native scalar. `boolean` is `boolean`, `integer` and its variants are `long`, `decimal` is `double`, and string-backed types are `string` |
| `0..*` | `array<element>`. Code membership reads this to decide between a single value and a list (`DATA-SCHEMA-CONTRACT`) |
| `value[x]` | One typed slot per type, such as `valueQuantity` or `valueString`. There is no merged `value` field |
| `extension` | On resources only. Each Extension has `url`, one slot per open value type, and one nested level of `extension` |
| `contained` | Left out, because it would add the width of every resource type |

Recursive types are cut at fixed edges (`DATA-MODEL-CUTS`). The one loop that the modeled resources reach is `Reference.identifier` to `Identifier.assigner`, and the cut sits at `Identifier.assigner`. A Reference there is `{reference, type, display}`. The cuts are a committed list (`FhirShape.Cuts`). A view that returns `Identifier.assigner.identifier` still compiles CQL that reads it, so the cuts are not compile rules.

A CQL model surfaces FHIR extensions as elements. The build reads each model's extension urls and value types, and it generates the values the compiler reads (`BUILD-MODEL-EXTENSIONS`). A model type that the model info bases on a System type is generated as that type. QI-Core's `NotDoneRecorded` is a DateTime, its `DoNotPerformReason` is a Concept, and its `ServiceRequestStatus` is a String, so a value of each reads as the data holds it (`BUILD-MODEL-VALUE-TYPES`). An extension whose target has another shape, such as an extension on a nested element, is left out, and a read of it fails in Spark. Resources are typed structs, not `VARIANT` or JSON strings (`DATA-MODEL-STATIC-STRUCT`). A struct stores each field as its own column, so a query reads only the columns it navigates. The flat choice encoding (`EMIT-SQL-FLAT-CHOICE`) replaces the heterogeneous-choice `VARIANT` encoding. A complex type that keeps no fields is omitted rather than written as an empty `STRUCT<>`, because table formats reject an empty struct column (`DATA-NO-EMPTY-STRUCT`). The rationale for the struct is in [resource-schema.md](../../docs/decisions/resource-schema.md).

A resource passed through a plan is wide at analysis time, before Catalyst can prune columns. The compiler narrows it with the static model, never a runtime schema. `passes.RetrieveDemand` finds, per resource type, the top-level fields the library navigates anywhere, and `describe` returns the result as `retrieveDemand`. A resource that escapes the analysis is demanded whole (`ARCH-RETRIEVE-PROJECT`). The SQL back end reads a bound relation's `resource` as it is and never rebuilds it, so Catalyst's nested-column pruning narrows each scan to the paths the plan reads. A JVM `DataProvider` is given that demand and may read only those fields (`BIND-ESCAPE`). A heterogeneous choice has a handle of identity columns and the fields that consumers navigate (`ARCH-RESOURCE-HANDLE`).

The compiler holds two views of each type. `CqlType` is the semantic type, so `Patient.birthDate` is a `Date`, and it drives operator dispatch. The physical schema types the same element as an ISO `string`, which becomes a temporal struct at use. A Retrieve has the resource's structured type, and navigation into modeled elements is typed from the model. Unmodeled navigation stays `AnyType` (`TYPE-FHIR-MODEL`). `typeOf` is still a recomputed attribute (`ARCH-TYPE-ATTR`). Lowering reads every schema it needs from the model, never from a live frame (`DATA-SCHEMA-CONTRACT`, `DATA-CONTEXT-RESOURCE`).

## Physical Values

The compiler never collapses cardinality early. CQL collapses cardinality where the CQL says to, with `where` or `singleton from`. Each value lives in one physical form, and lowering picks the form and inserts conversions at operator boundaries (`DATA-VALUE-TAXONOMY`):

| Form | Shape | Notes |
|---|---|---|
| Literal or parameter | A literal | Not keyed by subject, such as the measurement period or a threshold |
| Context scalar | One value per subject, in a column keyed by `__subject_id` | |
| List, relation-encoded | One row per element, with `__ordinal` | The default encoding. The compiler stores a list of resources this way |
| List, array-encoded | An array column | Only at forced boundaries |
| Tuple | A struct column | |
| Choice | Typed slots per type | Mirrors FHIR `value[x]`. See [language-semantics.md](language-semantics.md#6-choice-types) |

A relation-encoded list is rows keyed by `__subject_id` and `__ordinal`. An array-encoded list is one array in one row. `explode` converts an array to a relation, and `collect_list` converts it back. Filters, projections, set operations, and aggregates are native on a relation, so it is the type encoding's default (`DATA-LIST-ENCODING`). A list is array-encoded when it is a struct field, when lists nest, when an operator takes the whole list as one argument (a positional `Indexer`, for example), or when it is a list literal such as `{ 1, 2, 3 }`. `__ordinal` is required, because CQL lists are ordered and Spark has no row order across a shuffle.

Every define's output column is `__val` (`EMIT-SQL-VALUE-COLUMN`, `DATA-VALUE-CARRIER`). It is a scalar for a primitive, a struct for a tuple or resource, and an array for an array-encoded list. The define's name names the object, not a column. A consumer reads `SELECT __val FROM <object>` for any define. The row shape travels as metadata (`ARCH-NO-RUNTIME-SCHEMA`):

| Row shape | Schema | Rows |
|---|---|---|
| `scalar` | `(__subject_id, __val)` | One per subject |
| `relation` | `(__subject_id, __ordinal, __val)` | One per element, in `__ordinal` order |

A list define whose rows come from a retrieve, such as `[Encounter]` or a query over it, has the `relation` shape. A list literal has the `scalar` shape, with the whole list as an array in `__val`.

A reader of a result selects the shape's `valueRead` as `__val`. The read projection appends the run's evaluation offset to each millisecond-precision date-time in the value, so the reader gets an offset-bearing value (`LANG-DATETIME-OFFSET`, `LANG-EVALUATION-OFFSET`). A value with no date-time is read as `__val` itself.

The double-underscore namespace `__*` is reserved (`spark/SystemColumns.scala`). FHIR JSON uses a single underscore for primitive extensions, such as `_birthDate`, so the two never collide. pandas-on-Spark uses some `__*` names, such as `__index_level_0__`, so strip them before passing such a frame in. The reserved columns are:

| Column | Purpose |
|---|---|
| `__subject_id` | The subject's identifier, the grouping and join key |
| `__ordinal` | Element order in a relation-encoded list |
| `__val` | The one payload column of every define |
| `__resource` | The resource struct a retrieve returns, the view's `resource` passed through |
| `__resource_id`, `__resource_type` | A resource's identity in the engine's handle for an element of a mixed list. A resource itself has neither |
| `__choice` | The choice discriminator |
| `__is_null` | Whether a list define is null for a subject, in a companion relation `(__subject_id, __is_null)` that only a consumer testing for null reads (`ARCH-LIST-NULL-SIDECAR`) |

Every `ExpressionDef` lowers to a SQL relation, such as a view, a temporary table, or a table, that holds its result (`DATA-DEFINE-DF`). A barrier stores a define's rows and cuts the Catalyst plan on deep graphs. Which defines become barriers, and how they are stored, is configured as [configuration.md](configuration.md) describes.

The compiler produces two kinds of output for each run (`DATA-EXPORT`). The first is each define's result as a relation of its CQL type: population membership, resources, or scalars. The second is the identity of the source resources behind each result, which is each resource's type and its own `id`. A resource value has no lineage field. Its type is the define's declared type. In a list of mixed types, the handle for each element holds the type as `__resource_type`, beside the `__choice` tag. Building a `MeasureReport` or a QRDA file from these outputs is outside the compiler.
