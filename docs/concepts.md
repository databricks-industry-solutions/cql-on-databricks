# How CQL on Databricks finds data and keeps results

This page explains the model behind every run: environments, resolvers, the data contract and results. Read it
before you map your own data or set up environments for other people. To start using the product, see
[getting-started.md](getting-started.md).

## The short version

- Every run is in one **environment**: the Unity Catalog schemas and tables tagged with its name, which hold a run's
  data, value sets, libraries and results (`CLIENT-ENVIRONMENT`).
- A person who names nothing runs in the **default environment**. Nobody is asked to choose a data source.
- **Resolvers** decide where each part of a run comes from. The environment gives one resolver per role. An
  engineer can replace any of them with their own.
- Data reaches the engine as **views or tables in FHIR shape**. You map only what your measures read.
- **Results are a cache.** People evaluate CQL definitions; the result tables let the next run reuse the answer.

## Environments

An environment is the objects tagged with its name. Each member has a role (`CLIENT-ENVIRONMENT`,
`DATA-ENVIRONMENT-LAYOUT`).

| Tag | Goes on | Holds |
|---|---|---|
| `cql_databricks_environment` | A catalog or a schema | The environment's name, such as `prod`, `uat` or `demo`. Everything under it inherits it |
| `cql_databricks_role` | A schema or a table | `data`, `knowledge`, `draft` or `official`. A table's own role overrides its schema's |
| `cql_databricks_environment_default` | A catalog or a schema in the environment | `true` on the default environment |

| Role | Holds | Who writes it |
|---|---|---|
| `data` | One table or view per FHIR type, named for the type in lower case (`patient`, `condition`) | The implementer |
| `knowledge` | `library`, `measure` and `valueset` | The deploy for the default environment. Otherwise whoever the implementer grants |
| `official` | Official results, reused by everyone. One schema | Whoever the implementer grants, usually a scheduled Job |
| `draft` | Each user's own results. One schema | Each user, through the Specification Explorer and the agent's tools. Users can't read each other's tables |

An object with no role is not part of the environment, so a table a user creates beside your data is ignored. A
table a user creates in the draft schema is a draft result and can't take another role. An environment's members
may sit in different catalogs. An environment that breaks a rule, such as two official schemas or one FHIR type
found twice, fails when a run uses it, and the failure names each problem.

The deploy builds the default environment in the catalog you configure, as four schemas, `data`, `knowledge`,
`results` (official) and `draft_results` (draft), with the example measures and synthetic patients
(`DEPLOY-DEFAULT-ENVIRONMENT`). In a shared deploy the role and default tags are governed tags, so only the project's
admins can make an object part of an environment, give it a role or make an environment the default. The name tag is
a plain tag, since each customer names its own environments (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). A sandbox, a deploy for one person, uses plain tags and prefixes its schemas
with its name (`DEPLOY-SANDBOX`).

### Who uses which environment

| Who | Where | Environment |
|---|---|---|
| Business users, quality leads, data scientists | Genie One and the agent's tools | The default, always (`AGENT-DEFAULT-ENVIRONMENT`) |
| The same people | A notebook with `cql()` | The default, unless they name one |
| Analysts and measure authors | The Specification Explorer | The default is preselected; they can pick any environment they can see (`DOC-ENVIRONMENT-PICKER`) |
| Engineers and data scientists | Notebooks and Jobs | Any environment by name, or their own resolvers |

Environments are found as the caller, through Unity Catalog (`CLIENT-ENVIRONMENT-RESOLVER`). A user sees only the
members they hold a privilege on. If a user can see two default environments, or none, their runs fail and name what
was found.

Some organizations have one environment. Others have formal ones, such as `prod`, `uat` and `demo`. Each may be a
catalog tagged with its name, or schemas in shared catalogs. An admin tags the one most people should use as the
default.

### Why environments are found by tags

- **Your data stays where it is.** A role on a table lets you tag the FHIR tables in a schema you already have, and
  leave the rest out. Nothing is copied or wrapped.
- **A schema is the grant boundary.** Patient data, knowledge, official results and each user's own results need
  different grants, so draft and official results each get a schema of their own.
- **Results need room.** Every kept result is a table, one per define, period, data change and user. One schema
  holds at most 10,000 tables, so the draft schema holds only results.
- **Roles are trusted.** In a shared deploy only the project's admins assign the tags. Every user may create tables
  in the draft schema, and none of them can become data, knowledge or an official result
  (`RUN-CLIENT-DRAFT-RESULTS`).
- **Fixed names keep runs cheap.** A run binds each type's table by name. When an environment's data is one schema,
  it binds `<catalog>.<schema>.<type>` in one compiler call (`BIND-PUBLISHED-VIEW`).

The rationale is in [decisions/environments.md](decisions/environments.md).

## Resolvers

A run needs four things: data, terminology (value sets), knowledge (libraries and measures) and somewhere to keep
results. A resolver answers each one (`CLIENT-RESOLVERS`). The compiler never calls a resolver or reads the catalog.
The client asks the resolvers and sends the compiler what they answered (`BIND-CALL-SITE`).

`EnvironmentResolver` finds an environment and returns its four resolvers. That is the default path. For other
work, the client ships these:

| Role | Resolver | Reads | Runs on |
|---|---|---|---|
| Data | `SchemaDataResolver` | `<schema>.<type>` in any `catalog.schema`. An environment's data schema is one | Warehouse and Spark |
| Data | `TableDataResolver` | A table or view you name per type | Warehouse and Spark |
| Data | `VolumeDataResolver` | A volume folder of `<Type>.ndjson` files or FHIR Bundles | Warehouse and Spark |
| Data | `DataFrameDataResolver` | A DataFrame per type, for developing a mapping. Never kept or reused | Spark only |
| Terminology | `TableTerminologyResolver`, `FolderTerminologyResolver`, `DataFrameTerminologyResolver` | A value-set table, a folder of FHIR `ValueSet` files, or a DataFrame | |
| Knowledge | `TableKnowledgeResolver`, `FolderKnowledgeResolver`, `CellsKnowledgeResolver` | Library tables, a folder of `.cql` files, or `%%cql` cells | |

`Overlay` layers resolvers, so you can replace one part and keep the rest. For example, DataFrames for the one type
you are mapping, over the default environment's views for the others (`CLIENT-RESOLVER-OVERLAY`).

Pass resolvers to `connect()`, or set them for a notebook's `%%cql` cells with `use_resolvers()`
(`CLIENT-SESSION-RESOLVERS`). The [client README](../compiler/client/README.md#your-own-data-value-sets-and-libraries)
shows each one.

Custom resolvers work from notebooks and Jobs only. The Specification Explorer, Genie One and the agent's tools see
environments, not schemas. To give non-engineers data you prepared, make it an environment.

## The data contract

Each table or view a retrieve reads returns the FHIR resource as one struct column, `resource`, and optionally three
root columns (`BIND-CONTRACT`):

| Column | What it is |
|---|---|
| `resource` | The FHIR R4 resource as a struct, with FHIR's names and types at every level |
| `patient_id` | Optional. The patient key, a string or an integer (`DATA-SUBJECT-KEY`). Without it the engine reads `id` on a Patient, or the subject reference |
| `min_date`, `max_date` | Optional. Dates covering every date in the record, so the engine can skip rows early (`BIND-PREFILTER`) |

- **Map only what you need.** `resource` may hold any part of FHIR R4, at any depth (`DATA-MODEL-SUBSET`). It may
  never hold a field FHIR doesn't define, and no other root column is allowed.
- **The compile tells you what's missing.** If CQL reads a FHIR path your view leaves out, the compile fails and
  names the path as not in this environment (`DATA-PATH-IN-SCHEMA`). Add the path to the view, as nulls if you
  have no data for it.
- **Unused fields cost nothing.** The engine passes your `resource` through unchanged, and Spark reads only the
  paths the query uses (`ARCH-RETRIEVE-PROJECT`).
- **The mapping is yours.** A view, a pipeline or a Job turns your tables into this shape. The engine adds no
  mapping language of its own (`BIND-RELATION`).
- **Tables made by SQL on FHIR ViewDefinitions bind as they are.** Give the ViewDefinitions and their tables. The
  client rebuilds each FHIR type from them and checks, per measure, that the tables kept everything the measure
  reads. A measure gives the answer it gives over the original FHIR, or it is refused, naming what is missing and
  how to fix it (`BIND-VIEWDEF`, `BIND-STD-SCOPE`).
- **The full shape is published.** `CqlClient.resource_schema()` and the compiler service's `/resource-schema`
  return the stock struct for each type (`CLIENT-RESOURCE-SCHEMA`, `SVC-RESOURCE-SCHEMA`). That shape only gains
  fields or widens types safely, so a view written against it keeps working (`COMPAT-DATA` in
  [pr-checks.md](pr-checks.md)).

[06_mapping_your_data](../examples/06_mapping_your_data.ipynb) maps a small non-FHIR source and checks the mapping
against plain SQL over the source. [09_sql_on_fhir_views](../examples/09_sql_on_fhir_views.ipynb) runs a measure over
tables made by ViewDefinitions, and [view-definitions.md](../compiler/client/docs/view-definitions.md) says how to
bind them. The compiler's side of the contract is in
[data-binding.md](../compiler/docs/data-binding.md).

## Results

People evaluate CQL definitions. Results are kept so the next evaluation can reuse them:

- A result's identity is what it computes: the define's SQL, its parameters, what it reads and the data it was
  bound to (`RUN-CLIENT-RESULT-IDENTITY`). A change to any of them computes again.
- A run reuses the caller's own results first, then the environment's official ones (`RUN-CLIENT-RESULT-OWNERSHIP`).
  Only what neither holds is computed.
- The Specification Explorer and the agent's tools keep each user's results in `draft_results`. Official results in `results` are
  written by whoever the implementer grants. The repository ships no publishing Job (`RUN-CLIENT-PUBLISHED`).
- Results from DataFrames, `%%cql` cells and CQL with no `library` header are never kept.

Result table names carry a fingerprint, so they change when the inputs change. To build reports or dashboards on
results, make your own tables from them.

## Where it runs

| Compute | Who uses it | Notes |
|---|---|---|
| SQL warehouse | The Specification Explorer, the agent's tools, notebooks that choose it | The fast path. Reads tables, views and volumes |
| Spark (serverless or a cluster) | Notebooks, Jobs and pipelines | Also reads DataFrames |

Both run the same compiled SQL, as the signed-in user, under their Unity Catalog grants (`SEC-OBO`).
