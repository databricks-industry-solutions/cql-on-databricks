# Data Contract

This page says what tables and views must look like for CQL to run over them. The contract is SQL that the data owner writes. It needs no JVM code and no change to the compiler. Requirement IDs (`BIND-*`, `DATA-*`) sit beside the rules they name. [Compiler Design](../compiler/docs/design.md#data) describes what the compiler does with these relations once a run binds them.

## The Contract

A data relation, a view or a table, returns one row per resource. The resource is a struct column named `resource`. It holds any subset of FHIR R4 for its type (`DATA-MODEL-SUBSET`), named and typed as FHIR JSON, with FHIR's fields only. It holds the fields its data fills. CQL that reads a field the relation leaves out fails the compile (`BIND-CONTRACT`). Beside `resource`, the relation may return three root columns, each optional, so the compiled SQL finds rows faster:

| Column | Type | Requirement |
|---|---|---|
| `resource` | struct | The resource, a faithful subset of FHIR R4. Required |
| `patient_id` | string or integer | The subject key (`DATA-SUBJECT-KEY`) |
| `min_date`, `max_date` | date | The coarse date filter (`BIND-PREFILTER`) |

The compiler refuses any other root column, and it refuses any column whose name starts with `__` at the root or at the top of `resource` (`DATA-SYSTEM-COLUMNS`). The compiled SQL reserves that namespace for its own columns. FHIR JSON uses a single underscore for primitive extensions, such as `_birthDate`, so the two never collide. pandas-on-Spark uses some `__*` names, such as `__index_level_0__`, so strip them before passing such a frame in.

The view decides how it builds `resource`:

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

How a view builds `resource` decides what a query pays for it. A table that stores the struct passes it through unchanged. A view that builds the struct from columns, like the example above, is inlined into every query that reads it, so the warehouse plans the `named_struct` in each one. For speed, write the view's rows to a table and publish over that table.

## The Subject Key

Each row belongs to one subject, the patient the measure counts it for. The compiled SQL takes the row's subject key as follows:

- **Patient and Patient-Compartment Types:** The root `patient_id`, when the view returns it. Otherwise FHIR's own field in `resource`: `id` on a Patient, or the text after the last `/` in `subject.reference` (or in that of `patient`, `beneficiary`, or `for`) on a Patient-compartment type.
- **Types with No Patient Context:** Null, whatever `patient_id` the view returns. Medication is one example. One Medication can be named by many patients' MedicationRequests, so it belongs to no one patient.

A Patient-compartment view with neither `patient_id` nor a subject reference fails the compile, and the error gives the fix.

`patient_id` works like a fully qualified key in an entity-relationship model. It is an optimization, used mostly for joins and for the subject filter, and it is also a promise. A view's `patient_id` must be the id that the other views' references point to. So `acme.data.patient` returns `person_id AS patient_id` too, or no `patient_id` and an `id` with the same value. A `patient_id` that breaks the promise breaks joins with no error, just as dates that break their promise drop rows.

## Filter and Refine

A relation may return `min_date` and `max_date`, so the compiled SQL can prune rows on columns that the warehouse filters and clusters on before the exact predicates run (`BIND-PREFILTER`). Together the two columns cover every date in the record. Beside a retrieve's literal date range, the compiled SQL keeps rows with `max_date >= low` and `min_date <= high`, each bound widened by a day for time zones.

The retrieve's own date test runs after the coarse filter and decides each row, so a coarse filter that admits extra rows changes no answer. Dates that break the promise drop rows the CQL should see.

Delta collects file statistics for a table's first 32 columns by default, counting each struct field, and `resource` alone has more. A stored table therefore puts `patient_id`, `min_date`, and `max_date` before `resource` (the reshape writes `patient_id` first), or lists them in `delta.dataSkippingStatsColumns`, and clusters on the key with `CLUSTER BY (patient_id)`. Partitioning needs a top-level column, and these are top-level.

## The Stock Shape

The stock shape is FHIR R4 JSON with some fields left out. The reshape, the deploy's population lander, and the store write all produce it, and the compile service serves it from `/resource-schema` (`DATA-MODEL-SCHEMA`, `SVC-RESOURCE-SCHEMA`). The Python client exposes it as `client.resource_schema(type)` (`CLIENT-RESOURCE-SCHEMA`). Nothing is moved or renamed. Any FHIR JSON reads into it, and a field that it leaves out is dropped on read. The main rules are these:

| FHIR Shape | Spark Encoding |
|---|---|
| Primitive | A JSON-native scalar. `boolean` is `boolean`, `integer` and its variants are `long`, `decimal` is `double`, and string-backed types are `string` |
| `0..*` | `array<element>`. Code membership reads this to decide between a single value and a list (`DATA-SCHEMA-CONTRACT`) |
| `value[x]` | One typed slot per type, such as `valueQuantity` or `valueString`. There is no merged `value` field |
| `extension` | On resources only. Each Extension has `url`, one slot per open value type, and one nested level of `extension` |
| `contained` | Left out, because it would add the width of every resource type |

Recursive types are cut at fixed edges (`DATA-MODEL-CUTS`). The cut at `Identifier.assigner` breaks the loop from `Reference.identifier`, so a Reference there is `{reference, type, display}`. The cut at `Extension.extension` keeps one nested level of extensions. The cuts are a committed list (`FhirShape.Cuts`). A view that returns `Identifier.assigner.identifier` still compiles CQL that reads it, so the cuts are not compile rules.

A relation's own shape may be any subset of the stock shape: a `resource` struct with any of FHIR R4's fields, at any depth and in any order, and `id` always. A navigation to an element that the relation leaves out fails the compile, as in "`Condition.clinicalStatus` is not in this environment" (`DATA-PATH-IN-SCHEMA`). So does a `value[x]` choice with none of its typed slots in the relation, and a field that a retrieve's own filters read: its code, its date, a period pre-filter, and a profile's `meta.profile`. `contained` and an extension on a primitive fail as not supported.

## Resolvers and Relations

A data resolver (`CLIENT-DATA-RESOLVER`) answers each retrieve with a relation (`BIND-RELATION`). The relation locates the rows and never has a field mapping, so the mapping lives in the view, pipeline, or Job that produces the rows. The compiler adds no mapping language of its own, and SQL on FHIR ViewDefinitions aren't used (`BIND-STD-SCOPE`):

| Kind | Names | Runs On |
|---|---|---|
| `TableRelation` | A Delta table or Unity Catalog view on the contract | Warehouse and Spark |
| `VolumeRelation` | A volume folder of `<Type>.ndjson` files or FHIR Bundles, read with `read_files` | Warehouse and Spark |
| `DataFrameRelation` | A DataFrame, on the contract or with FHIR's fields as columns | Spark only |

A DataFrame with a `resource` column is on the contract, as a table is, and passes through unchanged. Its own columns are its shape, so the compiler checks them, and a path the CQL reads that the DataFrame leaves out fails the compile instead of reading as null (`DATA-PATH-IN-SCHEMA`). A volume relation is reshaped, and a DataFrame of FHIR's fields as columns is checked and reshaped, as [Reshaping and Publishing](#reshaping-and-publishing) describes. Each volume or DataFrame relation is registered as a temporary view under a name the client owns, on the session that runs the SQL, so the compiler only ever sees table names. A SQL warehouse can't read a DataFrame, and the client never writes one to a table, so a DataFrame relation on a warehouse run fails before the run.

A relation takes no arguments. The compiled plan applies the request's filters above it, and Catalyst pushes them through a view into the scans beneath it (`BIND-PUSHDOWN`).

### The Retrieve Request

Each retrieve in a compiled library is a call site. A resolver answers with a rule that covers every type, or with an entry for each site. A resolver that answers per site receives a `CallSite`, which holds the site's `RetrieveRequest` and its context (`BIND-CALL-SITE`). The context identifies the library the retrieve is written in and its define, never the root being compiled (`EMIT-ROOT-INDEPENDENT`), so a define's SQL and its stored result stay the same whichever library includes it (`DEC-RESULT-IDENTITY`).

| Field | Type | Meaning |
|---|---|---|
| `fhir_type` | `str` | The FHIR resource type retrieved |
| `value_set` | `str \| None` | The value-set id of a value-set-filtered retrieve |
| `codes` | `tuple[Code, ...]` | The declared codes, each a `system` and a `code`, of a code-filtered retrieve |
| `date_property` | `str \| None` | The FHIR element the date filter applies to |
| `date_low`, `date_high` | `str \| None` | The inclusive ISO bounds of a closed literal date window |
| `parameters` | `Mapping[str, Any]` | Each parameter the define's closure uses whose default is a compile-time literal, keyed by its CQL name in the define's own library. A value is a string, or an interval object with `low`, `lowClosed`, `high`, and `highClosed`. Empty for the context's own retrieve |

An absent value is `None`, or an empty tuple or map. A new field gets a default, and a retired field stays, so a resolver written today keeps working (`BIND-RETRIEVE-REQUEST`). The fields are advisory (`BIND-CAPABILITY`). The compiled plan reapplies every filter above the relation, so a resolver may ignore all fields but `fhir_type`. The relation it returns must hold every resource of that type that matches the request, because a relation that misses one gives a wrong result with no error.

## Reshaping and Publishing

`cql_databricks.compiler.reshape` turns FHIR data into the contract, `(patient_id, resource)` (`BIND-RESHAPE`). It generates SQL over a named relation. The same text serves as the view behind a volume relation or a DataFrame of FHIR's fields as columns, as a published view's body, and as the query the deploy uses to write the store.

| Source | How It Is Read |
|---|---|
| JSON text, one resource per row | `from_json` against the model's DDL. Missing fields read as null, and extra fields are dropped. Parsed on every read |
| A structured relation, one type | The model's struct rebuilt field by field. A missing field becomes a typed null, an extra field is dropped, and a safe widening (`int` to `long`, a date to its ISO string) is cast |
| A relation on the contract | Its `resource` rebuilt the same way, with its own `patient_id` kept |

`patient_id` is the source's own `patient_id` when it has one. Otherwise it is `id` for Patient, or the trailing id of `subject`, `patient`, `beneficiary`, or `for` `.reference` on a Patient-compartment type (`Patient/<id>`, `urn:uuid:<id>`, and full URLs are all accepted). It is null for other types. The reshape reads no SQL text from its caller (`BIND-RESHAPE`).

For a structured source, the same walk is also the check (`BIND-SCHEMA-CHECK`): a DataFrame of FHIR's fields as columns, and each table that `publish_data_source` publishes. JSON text is not checked, so a missing field there reads as null with no finding. The check reports every problem at once:

| Finding | Severity |
|---|---|
| A modeled field is missing | WARN, reads as null |
| A safe widening, or a field not in the model | INFO |
| A type no cast fixes safely (a timestamp for a FHIR `dateTime` string) | ERROR |
| A merged choice field, such as `value` for `valueQuantity` or `valueString` | ERROR |
| A reference or other struct stored as a JSON string | ERROR |
| No `id`, or no reference to derive `patient_id` from | ERROR |

A source with an ERROR is refused. The check covers every field the source holds, not only the fields that one query demands. Whatever the relation, the compile then checks every path a query reads against the shape the relation returns (`DATA-MODEL-SUBSET`, `DATA-PATH-IN-SCHEMA`).

`cql_databricks.compiler.publish_data_source` writes an environment's published views over the customer's tables. It never copies data. It returns a plan that holds the SQL and every finding of the check. `run()` refuses the plan on any ERROR, and otherwise runs it as the caller (`BIND-PUBLISH`):

```sql
CREATE OR REPLACE VIEW acme.data.observation AS
<the reshape of acme.silver.observation: patient_id and resource>;
```

Each view replaces any view of the same name in the data schema (`DATA-ENVIRONMENT-LAYOUT`). A type whose relation in that schema is a table fails in the warehouse, because a customer's mapping belongs in an environment of its own. Three rules apply to publishing:

- **Tables Only:** A view can't read a session DataFrame or files read on the driver. Raw JSON is refused too, because a view over it would parse JSON on every query. Write `FhirJson(...).to_df(spark, type)` to a table, and publish that table.
- **Pushdown:** A view takes no arguments. It returns its whole table, a correct superset (`BIND-CAPABILITY`), and Catalyst pushes the compiled plan's filters into it.
- **Change Logs:** A change log is optional in the layout, and publishing writes none.

## In an Environment

An environment's data is its tables or views whose role is `data` (`DATA-ENVIRONMENT-LAYOUT`), one per FHIR type, named for the type in lower case. A run binds them by name (`BIND-PUBLISHED-VIEW`). `EnvironmentResolver` finds environments by their name and role tags, and it returns the default environment or one named environment (`CLIENT-ENVIRONMENT`, `CLIENT-ENVIRONMENT-RESOLVER`). A retrieve of a type with no such table or view fails the compile. [Environments](getting-started.md#environments) describes the tags and roles that make a schema part of an environment.

| Object | Required | What It Is |
|---|---|---|
| `<type>` (`patient`, `condition`, and so on) | One per type that a measure retrieves | A table or view that returns one FHIR type's resources |
| `change_log` | No | `(parameters, changed_at)`: which evaluation sets changed (`DATA-CHANGE-LOG-PERIODS`) |

A customer's tables become FHIR through views of its own logic, in an environment of its own. The default environment holds tables, which the deploy loads. When the tables already hold one FHIR type each, `publish_data_source` writes the views (`BIND-PUBLISH`).

The Explorer's run list reads `change_log` to show when an evaluation period last changed. Durable calculations don't read it, so the caller decides when to refresh them. A change time must be the moment the data changed: the load time, the commit time, or `meta.lastUpdated`. It must never be a clinical date. Deletes must move it.

Value-set expansions are the environment's `valueset` table, a table of `(valueset_id, version, system, code)` rows, where `version` is FHIR `ValueSet.version` (`DATA-TERMINOLOGY-ADAPTER`). Libraries and measures are its `library` and `measure` tables. All three belong to the knowledge role. The deploy writes those tables for the default environment. Elsewhere, anyone the implementer grants write access maintains them, and the client never writes them (`DEC-NO-CONTENT-PUBLISHING`). A user's own measures and value sets are files in a folder, imported as `CONTENT-IMPORT-MEASURES` describes and read with the folder resolvers.

The repository defines two environments:

- **Synthetic Population Nested (`synthetic-population-nested`):** The default environment. It holds the patients in `examples/data`, about 1,000 synthesized patients per measure, as one row per resource, and the example measures. `scripts/deploy/deploy.sh` builds it in `uc_catalog`, in the `nested_*` schemas (`DEPLOY-DEFAULT-ENVIRONMENT`, `DATA-SYNTH-EXAMPLE`).
- **Synthetic Population Normalized (`synthetic-population-normalized`):** The same patients and measures, the patients stored as normalized base tables with views that rebuild the contract's rows from them. The deploy builds it in the `normalized_*` schemas ([normalized-environment.md](normalized-environment.md), `DEPLOY-NORMALIZED-ENVIRONMENT`).
