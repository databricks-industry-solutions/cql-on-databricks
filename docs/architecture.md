# Architecture

This page describes the architecture: its features, their components, and the dependencies between them (`BUILD-FEATURE-BOUNDARIES`). Where a built-in Databricks object can handle a concern, such as a Unity Catalog tag, a grant, or a Delta table, it does. No feature builds its own store for it.

## Overview

A feature is a part of the product that people use directly, such as the compiler or the Specification Explorer, and it has its own scope, interface, `README.md`, and requirement family (`BUILD-TAXONOMY`). A feature with more than one build unit is split into components, and each component is made of modules.

The table below lists the product's features, what each one does, and its components. The features run from the lowest (the compiler) upward, and each one depends only on the features before it, whether it imports them or calls them over HTTP. The build enforces what a component may import. For example, `./gradlew checkNeutrality` keeps Databricks out of `compiler/core`.

| Feature | Description   | Components |
|---|---|---|
| [Compiler](../compiler/README.md) | Turns CQL into Spark SQL, and its client runs that SQL as the caller and writes the results | `core`, `service`, `server`, `client`, `conformance`, `cqf` |
| [Agent](../agent/README.md) | Serves the client's results and data bindings over MCP, with the skills that use them | `service`, `server`, `skills` |
| [UI](../ui/README.md) | The one Databricks App that every UI runs in, and the kit the UIs share | `server`, `web`, `kit` |
| [Explorer](../explorer/README.md) | Shows a library as a Specification document and runs it, without editing it | `web`, `server`, `packages/cql-grammar` |
| [Welcome](../ui/README.md#welcome-tour) | The welcome tour, the UI App's intro | none |
| [Installer](../installer/README.md) | Installs a sandbox from a Databricks notebook, as the notebook's user | none |

The Apps reach the compiler only through its public interface: the client and the HTTP API. Customers' notebooks and Jobs use the same interface, and a customer's pinned client can meet a newer compiler App, so the HTTP API only grows (`SVC-PROTOCOL`). [compiler-service.md](../compiler/docs/compiler-service.md#endpoints) lists its endpoints.

```mermaid
flowchart TD
  subgraph UIS["UIs"]
    EXPLORER["Specification Explorer"]
    WELCOME["Welcome tour"]
  end
  subgraph APPS["Apps"]
    UIAPP["UI App"]
    AGENT["Agent"]
  end
  subgraph COMPILERFEATURE["Compiler"]
    CLIENT["Client: compiler, data_bindings, result"]
    COMPILER["Compiler service"]
  end
  LAKE[("Unity Catalog and Delta")]

  EXPLORER --> UIAPP
  WELCOME --> UIAPP
  EXPLORER --> AGENT
  EXPLORER --> CLIENT
  UIAPP --> CLIENT
  AGENT --> CLIENT
  CLIENT --> COMPILER
  CLIENT --> LAKE
```

An arrow means "depends on." The UI App serves the UIs without importing them, because it reads them from [the UI list](../ui/README.md#the-ui-list) in `uis.json` (`APP-UI-HOST`).

### Dependency Rules

1. No two features depend on each other, directly or over HTTP.
2. Each feature exposes one public package, and other features import only that.
3. Each shared definition has one owner. The membership predicate, the results address, and the fingerprint each have one implementation.
4. A feature reads another feature's data through its interface, never by querying its tables.
5. Two contracts that customers implement are versioned on purpose: the [data contract](../compiler/docs/data-contract.md#the-contract) (the per-type views that return a `resource` struct) and the [change log](../compiler/docs/data-contract.md#environments-and-change-logs) (`DATA-CONTRACT`).
6. Packages stay shallow, with no circular imports.

Two crossings are known. The agent reads result tables through the client's reader (`agent/server/src/cql_databricks/agent/server/wiring.py`), and the UI App, Specification Explorer, and agent servers import [`cql_databricks_common`](../common/README.md).

## How a Calculation Flows

Follow one call from a notebook to its results. An analyst connects with `connect(spark)` and asks for the `Numerator` of an example measure:

```python
measure = client.cql(library="HypertensionBPControl").with_measurement_period("2026-01-01", "2026-12-31")
results = materialize(measure, "Numerator", spark=spark, results=environments.draft_store(env))
```

1. **Find the Environment:** While `connect()` resolves the compiler App's endpoint, the client reads the environments in the background, as the caller, from the Unity Catalog tag tables (`CLIENT-DISCOVERY-PARALLEL`). [Environments](#environments) below covers the tags and roles. With no environment given, the run uses the default one, and `EnvironmentResolver` returns one resolver for each of its roles (`CLIENT-ENVIRONMENT-RESOLVER`).
2. **Read the Library:** The knowledge resolver reads `HypertensionBPControl` from the environment's `library` table, and the client core [resolves its includes](../compiler/client/src/cql_databricks/data_bindings/README.md#reading-knowledge) (`CLIENT-KNOWLEDGE-RESOLVER`).
3. **Compile:** The client sends the library sources and the relation for each retrieve's call site to the compiler service's [`/compile-pipeline`](../compiler/docs/compiler-service.md#pipeline-plans). The compiler translates the CQL to ELM, lowers it to Spark SQL, and returns one definition per define (and per materialized retrieve), each with its fingerprint and whether it may be reused (`RUN-CLIENT-RESULT-IDENTITY`). It never calls a resolver or reads a catalog (`BIND-CALL-SITE`), so it sees CQL and table names, never rows.
4. **Look Up Kept Results:** The client folds a digest of each value set's codes into the [fingerprints](../compiler/client/docs/calculation-architecture.md#fingerprints-and-reuse) (`CLIENT-RESOLVER-IDENTITY`). Then it asks the draft store for the closure of `Numerator`, which looks first in the caller's own draft results and then in the environment's official results, one statement each (`RUN-CLIENT-RESULT-OWNERSHIP`).
5. **Run What's Missing:** Each define that neither layer holds runs on the caller's session, as the caller, as soon as the defines it reads are done, up to 4 at once by default (`RUN-CLIENT-PARALLEL-DEFINES`).
6. **Keep the Results:** Each define is written to a [Delta table](../compiler/client/docs/calculation-architecture.md#tables-and-tags) in the draft schema, named for its library, define, fingerprint, and writer (`RUN-CLIENT-TABLE-NAMES`). The table is tagged pending before the write and complete after it succeeds (`RUN-CLIENT-CATALOG-CHECKPOINTS`).

A later run by the same user, from the notebook or from the Specification Explorer, finds those tables by fingerprint and computes only what changed. On Spark, `exec()` reads kept results the same way when the CQL declares a library and its data resolver is reusable, but it writes none (`CLIENT-QUERY-REUSE`). [calculation-architecture.md](../compiler/client/docs/calculation-architecture.md) covers each step in full.

## Features

Each section below covers what one feature owns and how the other features reach it.

### Compiler

The compiler ([`compiler/`](../compiler/README.md)) turns CQL into Spark SQL, by way of ELM and a typed IR, and it owns [CQL semantics](../compiler/docs/language-semantics.md) along the way. The compiler's own [architecture page](../compiler/docs/architecture.md) follows one define through those passes. The compiler also owns the [data contract](../compiler/docs/data-contract.md), which defines what each per-type data view must return (`DATA-CONTRACT`), and the optional change log.

The [conformance suite](../compiler/docs/contributing.md#the-gates) and `cqf`, the reference engine that conformance checks against, complete the feature.

The compiler service holds no state and schedules nothing. Results belong to the client, never to the service. `core` takes [no Databricks dependency](../compiler/docs/architecture.md#environment-and-purity) (`ARCH-PURITY`), and `./gradlew checkNeutrality` fails the build if one appears.

Other features reach the compiler through the client or its HTTP endpoints: `GET /health`, `GET /capabilities`, `POST /translate`, `POST /compile-sql`, `POST /compile-pipeline`, `POST /describe`, `POST /resource-schema`, and `POST /merge-cql`. [compiler-service.md](../compiler/docs/compiler-service.md) documents each one.

#### The Client

The client is the compiler component that callers install: [`compiler/client`](../compiler/client/README.md), published as the `cql-databricks` wheel. It runs as the caller, and its work splits across four packages:

- **`cql_databricks.compiler`:** It holds `cql()`, compiles through the stateless compiler service, and binds a run. It also publishes a data source over the caller's tables (`BIND-PUBLISH`), which means publishing the source's views, never its data.
- **`cql_databricks.resolvers`:** Everything a run reads and writes goes through it (`CLIENT-PACKAGE-SPLIT`). It holds the [resolver interfaces](../compiler/client/docs/calculation-architecture.md#resolvers), the shipped data, terminology, and knowledge resolvers (`CLIENT-RESOLVERS`), the environments (`CLIENT-ENVIRONMENT-RESOLVER`), and the value-set digest.
- **[`cql_databricks.data_bindings`](../compiler/client/src/cql_databricks/data_bindings/README.md):** Its `ContentResolver` reads an environment's knowledge and its library closures. The package also holds the knowledge and terminology layouts and the measure import (`CONTENT-IMPORT-MEASURES`).
- **`cql_databricks.result`:** It runs [durable bulk calculations](../compiler/client/README.md#durable-results-and-scoring) through `materialize` (`RESULT-INTO-CLIENT`). A calculation runs in the caller's SQL session, reuses the caller's own results and the official results, and writes result tables the caller owns (`RUN-CLIENT-DURABLE`, `CLIENT-RESULT-RESOLVER`). For reading results, it holds the membership predicate and the explain, flow, strata, and metrics derivations (`cql_databricks.result.insights`). It also holds the expiry of private results, which the maintenance Job runs (`RUN-CLIENT-MAINTENANCE`).

Each of the client's three verbs puts the work in a different place, and that decides who owns the retries, the tables, and the cleanup:

| Verb | Runs where | Who owns the work |
|---|---|---|
| `compile(...)` | the compiler service | nobody, since it returns SQL |
| `run(...)` | the caller's session or warehouse | the caller: retries, tables, and cleanup |
| `materialize(...)` | the caller's SQL warehouse, through the client (`cql_databricks.result`) | the caller, and the client manages the tables |

The client's mode is fixed when it's constructed and never switches per call (`BUILD-CLIENT-SCOPES`). [The Explicit Client](../compiler/client/README.md#the-explicit-client) describes the two layers it picks between.

Several neighboring jobs belong elsewhere. FHIR data, content, and value sets come from the deploy's shipped sources, and value-set expansion happens upstream. Rendering belongs to the Specification Explorer, the Jobs and principals belong to the deploy (`DEPLOY-OWNS-PRINCIPALS`), and publishing shared results is the implementer's work (`RUN-CLIENT-PUBLISHED`). The client keeps no Lakebase state.

Callers use the four packages above. A result's UC tags are part of the interface too, because another client finds and reuses a result by its tags.

### Agent

The agent ([`agent/`](../agent/README.md)) serves the client's results and data bindings over MCP. Its `service` component holds the tools as plain functions and imports nothing that hosts them, which a test enforces. The `server` component adds the MCP surface, a tool registry, and the MCP App. The `skills` component holds the skills that the server serves and the deploy publishes, one folder per skill, each a `SKILL.md`. The Specification tools aren't the agent's, because the Specification Explorer registers those.

#### MCP Tools

Every tool runs as the signed-in user (`SEC-OBO`) in the default environment (`AGENT-DEFAULT-ENVIRONMENT`), and `save_library` is the only tool that saves anything. The tools fall into three groups: the result tools, the research tools, and the skill pair (`SVC-MCP-TOOLS`). The agent's [Tools](../agent/README.md#tools) section adds the `location` argument that some tools take.

The result tools read a saved calculation, and all but `query_data` take a result-set locator from the Specification Explorer or a publishing Job:

| Tool | What It Answers |
|---|---|
| `list_tables` | The output names in one complete result set |
| `get_output` | One define's output: a bounded preview, its row count, and its address |
| `query_data` | One read-only `SELECT` or `WITH` statement over the outputs and the environment's data views |
| `get_freshness` | Whether a result exists and when it was computed |
| `get_population_summary` | A saved calculation's populations, counted as written, and its score |

The research tools find a definition, check and run CQL, and save a draft. `run_cql` and `compare_cql` run inline and save nothing, so their figures are experiments, never the measure's result:

| Tool | What It Answers |
|---|---|
| `list_definitions` | Every library in the environment's knowledge, with its title and description |
| `get_definition` | One library's CQL as written, and its declared scoring |
| `list_value_sets` | Every value set the libraries declare, the names it's declared under, and the libraries that use it |
| `value_sets_with_code` | The value sets in the terminology that contain a code |
| `find_results` | Whether the caller already saved a calculation of this definition and period, and when |
| `check_cql` | A library's translation diagnostics, with a diff against a baseline |
| `run_cql` | A library's counts and score from an inline run, with the CQL that ran |
| `compare_cql` | What changed between a baseline and an edit, and who moved |
| `save_library` | Saves a draft measure in the user's workspace and returns a Specification Explorer link to it |

The skill pair, `list_skills` and `get_skill`, lists the skills below and serves one on demand.

#### Skills

A skill is a `SKILL.md` that an agent loads before a task, so every client follows the same workflow. The agent serves each one through `get_skill`, and the deploy publishes the same file as a UC skill and to the workspace skills folder (`DEPLOY-AGENT-SKILLS`).

| Skill | What It Guides |
|---|---|
| [`population-question`](../agent/skills/population-question/SKILL.md) | Answering how many patients a population has or how a measure scored, reusing a saved calculation where one exists |
| [`what-if`](../agent/skills/what-if/SKILL.md) | Changing a definition (removing a criterion, changing the period, or using a code list), comparing it with the original, and saving it as a draft |
| [`explain-cql`](../agent/skills/explain-cql/SKILL.md) | Explaining a define to a clinician in plain prose, from its CQL |
| [`cql-authoring`](../agent/skills/cql-authoring/SKILL.md) | Writing and editing CQL that a measure author would accept |
| [`clinical-explain`](../agent/skills/clinical-explain/SKILL.md) | Writing a measure's narrative tags, so a clinician can read the measure without the code |
| [`import-quality-measures`](../agent/skills/import-quality-measures/SKILL.md) | Importing measures and their value-set codes into a folder the user owns (in their workspace home or a Unity Catalog volume) |
| [`measure-job`](../agent/skills/measure-job/SKILL.md) | Running a measure on a schedule as a Lakeflow Job whose DAG shows every define |

The write rules for drafts and experiments are in the agent's [Write Rules](../agent/README.md#write-rules).

### UI App

The UI App ([`ui/`](../ui/README.md)) is the one Databricks App that every UI runs in (`APP-UI-HOST`). A UI is a feature people open in a browser, such as the Specification Explorer, the welcome tour, or a review UI added later.

The UI App owns what the UIs share: the list of UIs, the UI contract (`APP-UI-CONTRACT`), the URL layout (`APP-UI-URLS`), the App's user API scopes (`APP-UI-SCOPES`), the routes every UI uses (health, the workspace host, the environments, and the cache revision), and the shell and its intro. It also owns the kit (the top bar, the theme, the icons, the [design tokens](../explorer/docs/design-system.md), and the data cache). It owns no UI and imports none of them. Each UI is an entry in `uis.json`, so [adding a UI](../ui/README.md#add-a-ui) changes no UI App code. A UI, in turn, reaches the UI App only through the contract and the kit.

A UI's paths and routes include its id (`/explorer/...`, `/api/explorer/...`), and one UI reaches another only by a URL (`APP-UI-LINKS`).

#### Specification Explorer

The Specification Explorer ([`explorer/`](../explorer/README.md)) is a UI of the UI App, served at `/explorer`. It owns the [Specification document](../explorer/docs/specification.md) (narrative, provenance, lenses, and outline), the [Analytics tab](../explorer/docs/analytics.md), the [run log](../explorer/docs/run-log.md), and the [Genie panel](../explorer/docs/screens.md#genie-panel), and it opens and runs a library [without editing it](decisions/knowledge-layer.md#why-the-explorer-is-read-only) (`APP-READ-ONLY`). It doesn't run measures or derive results itself. It calls the client as the signed-in user, like any other caller (`SEC-OBO`).

#### Welcome Tour

The welcome tour (`welcome/`, documented in the [UI App's README](../ui/README.md#welcome-tour)) is a quick tour of the product and the UI App's intro (`APP-WELCOME`). It's served at `/welcome`, and the deploy prints its link when it finishes (`DEPLOY-FIRST-RUN`). The tour walks a new user through the product one short step at a time (what CQL is, quality management, open medical models, agents, and how it works), and each step ends at a real place to try next: the example measure in the Specification Explorer or a published [example notebook](../examples/README.md). It owns no routes and reaches the Specification Explorer only by URL (`APP-UI-LINKS`).

### Installer

The installer ([`installer/`](../installer/README.md)) is the `cql-databricks-installer` package attached to each GitHub Release. Called from a Databricks notebook through `install()` and `uninstall()`, it [installs a sandbox](getting-started.md#install-a-sandbox) as the notebook's user (`DEPLOY-WORKSPACE-INSTALLER`). It contains a release, asks for the answers the install needs, and makes the bundle's resources through the SDK. It has no deploy steps of its own: it runs [the deploy's](deploy.md) (`scripts/deploy/`) and reads its resources from `databricks.yml` (`SVC-DEPLOY-BUNDLE`). Its build and release assets are in [installer/README.md](../installer/README.md).

## Deployment Topology

A [deploy](deploy.md) adds three Databricks Apps and a runtime schema to the workspace, along with what notebooks, Genie One, and Genie Code need to reach them. The diagram shows where each kind of user starts and what each call reaches. An arrow means "calls or reads."

```mermaid
flowchart LR
  subgraph STARTS["Where users start"]
    NB["Notebook or Job"]
    BROWSER["Browser"]
    GENIE["Genie One"]
    GCODE["Genie Code"]
  end
  subgraph APPS["Databricks Apps"]
    UIAPP["cql-databricks-ui"]
    MCPAPP["mcp-cql-databricks"]
    COMPAPP["cql-databricks-compiler"]
  end
  GATEWAY["MCP Service and Unity Gateway connection"]
  BASEENV["Base environment"]
  COMPUTE["SQL warehouse or notebook compute"]
  WSKILLS["Workspace skills folder"]
  subgraph UC["Unity Catalog"]
    RUNTIME["Runtime schema: cql_ functions and the artifacts Volume"]
    ENVS["Environments: data, knowledge, and results"]
    UCSKILLS["Unity Catalog skills"]
  end

  BROWSER --> UIAPP
  UIAPP -->|Genie panel| GENIE
  GENIE --> GATEWAY --> MCPAPP
  GENIE --> UCSKILLS
  GCODE --> WSKILLS
  NB --> BASEENV --> RUNTIME
  NB --> COMPAPP
  UIAPP --> COMPAPP
  MCPAPP --> COMPAPP
  NB --> COMPUTE
  UIAPP -->|as the user| COMPUTE
  MCPAPP -->|as the user| COMPUTE
  COMPUTE --> RUNTIME
  COMPUTE --> ENVS
```

Each App hosts one feature (`SVC-APP-TOPOLOGY`):

| App | Hosts |
|---|---|
| `cql-databricks-compiler` | The compiler service, which turns CQL into SQL and stores nothing |
| `cql-databricks-ui` | The UI App, which serves the Specification Explorer and the welcome tour |
| `mcp-cql-databricks` | The agent's MCP server |

The rest of the deploy connects these Apps to the workspace:

- **Apps by Name:** The UI App and the agent App find the compiler App by name, and the agent finds the UI App the same way to build its Specification Explorer links. No App uses Lakebase, and every App call that reads data runs on the SQL warehouse as the signed-in user (`SEC-OBO`).
- **Runtime Schema:** `<uc_catalog>.runtime` holds the [`cql_*` Unity Catalog functions](../compiler/runtime/uc/README.md) that the emitted SQL calls (`SVC-RUNTIME-UDF-UC`) and the `artifacts` Volume, which holds the client wheel and the runtime jars. Every environment's runs use this one schema (`SVC-CATALOG-LAYOUT`).
- **Base Environment:** The "CQL on Databricks" base environment installs the client from the Volume, so a serverless notebook that selects it needs no install cell (`DEPLOY-BASE-ENVIRONMENT`).
- **Genie One:** Genie One reaches the agent App only through an MCP Service with a per-user Unity Gateway connection, so each tool call runs as the signed-in user (`DEPLOY-AGENT-REGISTRATION`). [The Agent in Genie One](deploy.md#the-agent-in-genie-one) lists what the deploy creates for it.
- **Skills:** The deploy publishes each skill from its one `SKILL.md` twice: as a Unity Catalog skill for Genie One and to the workspace skills folder for Genie Code (`DEPLOY-AGENT-SKILLS`).
- **Maintenance Job:** A daily Job runs as the maintenance service principal and expires completed draft results. Its schedule deploys paused (`RUN-CLIENT-MAINTENANCE`).
- **Sandbox:** A [sandbox](deploy.md#sandbox) deploys the same Apps, runtime schema, and base environment for one person. It leaves out the Genie One connection, the Unity Catalog skills, the run log, the tag policies, and the maintenance service principal, so its maintenance Job runs as the deployer (`DEPLOY-SANDBOX`).

Every resource's exact name is in [deploy.md](deploy.md#what-it-creates).

## Where State Lives

The compiler service stores nothing, and the Apps keep only in-memory caches, of the environments each user can see and of each user's knowledge (`CLIENT-ENVIRONMENT-CACHE`, `KNOWLEDGE-LAKE-DIRECT`). Everything that lasts is a Unity Catalog object or a workspace file, so access control, lineage, and audit are Unity Catalog's (`SEC-GOVERNANCE`).

| State | Where it lives | Who writes it |
|---|---|---|
| FHIR data | The environment's data schema: one table or view per FHIR type that meets the [data contract](../compiler/docs/data-contract.md), and an optional `change_log` | The implementer |
| Libraries, measures, and value sets | The environment's knowledge schema: `library`, `measure`, and `valueset` | The deploy for the default environment, and otherwise whoever the implementer grants |
| Official results | The environment's official schema (`results` in the default environment) | Whoever the implementer grants, usually a scheduled Job |
| Draft results | The environment's draft schema (`draft_results` in the default environment) | Each user, as themselves |
| Session results | Temporary tables, listed in the session's `__cqldatabricks_results` record | The session, and they go when it ends (`CLIENT-SESSION-RESULTS`) |
| Environment membership | Unity Catalog tags on catalogs, schemas, and tables | The implementer, and only the project's admins in a shared deploy |
| Result status | Four Unity Catalog tags on each result table | The client |
| [Run log](../explorer/docs/run-log.md) | `explorer.runs` and `explorer.run_steps` in `<explorer_catalog>`, in a shared deploy only (`APP-RUN-LOG`) | The Specification Explorer |
| A user's draft libraries | A `/Workspace` folder of the user's own ([Experiments in Folders](decisions/knowledge-layer.md#experiments-in-folders)) | The user, through Genie Code or the agent's `save_library` (`AGENT-SAVE-DRAFT-LIBRARY`) |

### Environments

An environment is the set of schemas and tables tagged with its name, each with a role. The tags and the roles are in [getting-started.md](getting-started.md#environments). Tags go on existing tables and schemas, so nothing is copied or wrapped. [decisions/environments.md](decisions/environments.md) gives the reasons for tags and for one schema per role.

Each member's contents follow a [fixed layout](../compiler/client/src/cql_databricks/data_bindings/README.md#environment-layout), and nothing checks it at run time (`DATA-ENVIRONMENT-LAYOUT`). A data schema holds one table or view per FHIR type, named in lower case, and may add `change_log` (`DATA-CHANGE-LOG-PERIODS`). A knowledge schema holds `library`, `measure`, and `valueset(valueset_id, system, code, version)`, one row per code, where `version` is the FHIR `ValueSet.version`. Terminology is knowledge, so the two share their readers and writers. A schema may also hold a `files` volume with the same content as files: `fhir/<Type>.ndjson`, `valuesets/<name>.json`, and `libraries/<Library>.cql`. Readers get `SELECT` on the data, knowledge, and official schemas, and `READ VOLUME` on the `files` volumes. A view's readers need no grant on the tables beneath it.

A run binds each role to its relations by name. When an environment's data is one schema, the run binds `<catalog>.<schema>.<type>` by rule in one compiler call (`BIND-PUBLISHED-VIEW`, see [Reshaping and Publishing](../compiler/docs/data-contract.md#reshaping-and-publishing)). The draft schema holds only results ([Why Draft Results Share One Schema](decisions/environments.md#why-draft-results-share-one-schema)), because one schema holds at most 10,000 tables and every kept result is a table. In a shared deploy, every user may create tables in the draft schema, but none of them can make a table into data, knowledge, or an official result (`RUN-CLIENT-DRAFT-RESULTS`).

### Library Addresses

A library's address is its location, name, and version (`RUN-ADDRESS-LOCATION`). A link identifies a library by its CQL identifier, as a name or a name and version (`KNOWLEDGE-LINK-IDENTIFIER`). A name and version reads exactly that version. A name alone reads the newest version at the link's location, or in the environment's knowledge when the link gives no location, the same way an unpinned include resolves. The identifier picks the library and the environment supplies its location, so a link includes an environment only when it means one. Every answer includes the version it read. [Identifiers and Links](decisions/knowledge-layer.md#identifiers-and-links) gives the reasons, and the Specification Explorer's [URL grammar](../explorer/README.md#url-grammar) shows a link's parameters.

## Identity and Trust

### Users and Apps

Every tool runs CQL on-behalf of the person using it. The client in a notebook or a Job runs as the caller. The Apps act as the signed-in user through OAuth on-behalf-of: each request builds a user client from the forwarded token, and a request with no token fails instead of falling back to the App's identity (`SEC-OBO`, see [Why Apps Read as the Signed-In User](decisions/environments.md#why-apps-read-as-the-signed-in-user)). So in every tool, a user sees exactly the data, knowledge, and results that their own Unity Catalog grants allow.

Each App also has its own service principal, which handles App plumbing and startup and is granted nothing on any environment (`DEPLOY-APP-GRANTS`). [App Service Principals](deploy.md#app-service-principals) covers what each principal is granted. The UI App's and the agent's principals get `USE CATALOG` on `uc_catalog`, because the Apps platform installs the client wheel from a volume as them, and no App principal holds a catalog-wide data privilege. The UI App's backend reaches the compiler App with its own identity (`SEC-APP-TO-APP`), and the compiler needs no user identity, since it reads no catalog (`BIND-CALL-SITE`). One gap is accepted: Jobs and pipelines scopes can't be declared as user API scopes, so an interactive run that orchestrates a Job or a pipeline goes through the service principal (`SEC-OBO-SCOPE-GAP`).

### Result Trust

Results have two levels of trust ([Why Results Are Read in Two Layers](decisions/environments.md#why-results-are-read-in-two-layers)). A user's own results are private. Each writer's table names include the writer's digest, and a run never reuses another identity's table, whatever the caller can read (`RUN-CLIENT-RESULT-OWNERSHIP`). In the draft schema, users hold `USE SCHEMA` and `CREATE TABLE` but no `SELECT` or `MODIFY`, so each user reads only the tables they own (`RUN-CLIENT-DRAFT-RESULTS`). An environment's official results are reused by everyone: whoever the implementer grants write access decides what they hold. That writer must read the data unfiltered, because a result computed through a row filter or a column mask is a partial result that every reader reuses, and the client doesn't check for one (`RUN-CLIENT-PUBLISHED`). [Official Results](deploy.md#official-results) covers choosing and granting that writer. `official_store` takes only the environment's own library over its own data and terminology, and refuses anything else before it computes (`RUN-CLIENT-DRAFT-RESULTS`).

### Environment Membership

Membership is governed the same way. In a shared deploy, the role and default tags are governed tags, so owning an object doesn't make it part of an environment, change its role, or make an environment the default (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). The project's admins assign them (`DEPLOY-PROJECT-ADMINS`), and the Apps refuse every lookup while either key is known not to be governed. A sandbox has no tag policy, so its Apps, notebooks, and Jobs only warn (`DEPLOY-SANDBOX`).

### Logs

The [run log](../explorer/docs/run-log.md) records who ran what and holds no CQL or patient data (`APP-RUN-LOG`), and the Clean Logs rule in [CONTRIBUTING.md](../CONTRIBUTING.md) keeps tokens, credentials, and patient rows out of every log and error.

## Contracts and Interfaces

Customers build notebooks, Jobs, resolvers, and data views on a few of these boundaries, so each one changes only in the ways listed here. The Compatibility section of [CONTRIBUTING.md](../CONTRIBUTING.md#compatibility) sets what a breaking change costs and what it needs.

- **[Data Contract](../compiler/docs/data-contract.md#the-contract):** Each per-type view returns a `resource` struct and may add the optional root columns `patient_id`, `min_date`, and `max_date` (`DATA-CONTRACT`). It takes new optional snake-case root columns only.
- **[Environment Tags](getting-started.md#environments):** The three keys, the four role values, and the table names take new roles and new table names only.
- **[Client Interfaces](../compiler/client/README.md#compatibility):** The resolver, provider, and plugin interfaces, and the `cql_databricks.libraries` and `cql_databricks.engines` entry-point groups, gain a method only with a concrete default and a parameter only as a keyword with a default. Exported names and exception classes keep their names and bases.
- **[Compiler HTTP API](../compiler/docs/compiler-service.md#endpoints):** The paths, the request and response keys, and the status codes only grow (`SVC-PROTOCOL`), because a customer's pinned wheel meets a newer App.
- **Tables:** Result tables change only by a format bump. Knowledge, terminology, and run log tables take new columns only.
- **Names:** MCP tool names, skill names, App names, the Job name, and the maintenance principal's name never change.

The emitted SQL text, the Specification Explorer's `/api/*` routes, and the imports between this repository's features aren't contracts, because only this repository depends on them.

## Code Layout and Naming

Each level of the code has its own place in the directory tree:

| Level | What It Is | Directory |
|---|---|---|
| Feature | A unit with its own scope, interface, docs, and requirements | top level |
| Component | A build unit inside a feature, named by its role | one level down, only when a feature has more than one |
| Module | A file, as in Python and TypeScript | as the language dictates |

Each component plays a role under its feature. Roles such as `service` and `server` live inside a feature, never at the top level, because nobody uses a server apart from the feature it hosts. A feature ships as whatever fits it (an App, a UI of the UI App, a Job, or a library). A component gets its own directory only when its feature has more than one, and it's named by its role after its feature: `compiler/service`, never `service/compiler`.

A role means the same thing in every feature, so a reader who knows the role knows what a component holds and what it may depend on before opening it. `compiler/service` and `agent/service`, for example, are both host-agnostic logic. The shared roles are these:

| Role | Means |
|---|---|
| `core` | A logic library with no Databricks dependency |
| `service` | Logic that's host-agnostic |
| `server` | The code that hosts the feature: a Databricks App, or a UI's routes inside the UI App |
| `client` | The Python package callers import |
| `web` | The browser code a UI or App serves |

Published names are just as predictable:

- **Packages:** They live under the `cql_databricks` namespace (`cql_databricks.compiler`, `cql_databricks.result`, `cql_databricks.agent.server`).
- **Distributions:** They are named `cql-databricks-<name>`. The client is `cql-databricks`.
- **JVM and Spark:** The JVM namespace is `com.databricks.cql`. Spark configuration keys are `spark.cqldatabricks.*`.
- **Runtime Schema:** It is `uc_schema` under `uc_catalog`, which defaults to `runtime`, and it holds the `artifacts` Volume.

### Repository Layout

Each feature has its own top-level directory. The rest of the repository supports the features:

| Path | Holds |
|---|---|
| [`common/`](../common/README.md) | `cql_databricks_common`, the server code two or more Apps share (config, workspace clients, the compiler App's HTTP client, App auth, profile lookup, and local environment loading) |
| `scripts/` | Dev tooling (`setup.sh`, `test.sh`, `run-app.sh`, `with-local-env.sh`, `lib/`), the deploy (`scripts/deploy/`, see [deploy.md](deploy.md)), and the Job entry points the bundle deploys (`scripts/jobs/`) |
| [`examples/`](../examples/README.md) | The example notebooks, measures, value sets, and synthetic patient data |
| `docs/` | The docs that cover the whole repository |
| `databricks.yml` | The bundle that declares every App and its permissions (`SVC-DEPLOY-BUNDLE`, see [What It Creates](deploy.md#what-it-creates)) |
| `build.gradle`, `settings.gradle`, `gradle/` | The single Gradle build for the JVM code (`BUILD-MODULES`) |
| `package.json` | The npm workspaces: the shell, the kit, each UI's web package, and the Specification Explorer's CQL grammar package |

`common/` isn't a feature, and the client doesn't depend on it. A module that only one feature uses lives in that feature instead. Scripts follow the same rule: `scripts/` keeps the dev tooling, the deploy, and the Job entry points, and any other script lives with the feature it serves (`SCRIPTS-BY-OWNER`).

Docs follow the code. Each feature's `README.md` covers what the feature does, its components, and how to build and test it, and it links to longer docs in `<feature>/docs/`. The welcome tour is the one exception, and the [UI App's README](../ui/README.md#welcome-tour) documents it. `docs/` holds only what covers the whole repository (the [getting-started guide](getting-started.md), the [deploy guide](deploy.md), this page, the [cross-cutting requirements](requirements.md), and the [decision records](decisions/README.md)), and the rules and coding standards are in [CONTRIBUTING.md](../CONTRIBUTING.md). A feature's requirements are in `<feature>/docs/requirements.md`. A requirement that two or more features implement, or that no feature owns, is in [docs/requirements.md](requirements.md).
