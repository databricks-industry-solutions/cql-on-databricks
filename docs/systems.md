# Features and their boundaries

What each feature owns, what it doesn't, and how others reach it (`BUILD-SYSTEMS`). The levels and naming
rules are in [`structure.md`](structure.md).

Where a built-in Databricks object can carry a concern (a Unity Catalog tag, a grant, a Delta table), it
does. No feature builds its own store for it.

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
  subgraph FOUNDATION["Foundation"]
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

An arrow means "depends on". The UI App serves the UIs without importing them: it lists them as data
(`APP-UI-HOST`).

## compiler

`compiler/{core,service,server,runtime,client,conformance,cqf}`.

- **Owns:** CQL to ELM to typed IR to Spark SQL, and CQL semantics. The data contract: what each per-type data
  view must return (`DATA-CONTRACT`), and the optional change log. The `cql_*` runtime functions the arrays lowering calls, registered for open-source Spark (`udf`) or Unity Catalog (`uc`). The Python client (below). The conformance
  suite, and `cqf`, the reference engine conformance checks against.
- **Doesn't own:** state or scheduling. Results belong to the client, never the service. Any Databricks
  dependency in `core` or `runtime/udf`
  (`ARCH-PURITY`, checked by `./gradlew checkNeutrality`).
- **Interface:** `/translate`, `/compile-sql`, `/compile-pipeline` and `/describe` over HTTP, and the
  client.

## client

`compiler/client`, the `cql-databricks` wheel. Part of the compiler feature; it runs as the caller.

- **Owns:**
  - `cql_databricks.compiler`: `cql()`, compiling through the stateless compiler service, and binding a run.
    Publishing a data source over your tables (`BIND-PUBLISH`): its published views, never its data.
  - `cql_databricks.resolvers` (`CLIENT-PACKAGE-SPLIT`): everything a run reads and writes through. The resolver
    interfaces and the shipped data, terminology and knowledge resolvers (`CLIENT-RESOLVERS`), the environments
    (`CLIENT-ENVIRONMENT-RESOLVER`) and the value-set digest.
  - `cql_databricks.data_bindings`: `ContentResolver`, which reads an environment's knowledge and its library
    closures; the knowledge and terminology layouts; and the measure import (`CONTENT-IMPORT-MEASURES`).
  - `cql_databricks.result` (`RESULT-INTO-CLIENT`): durable bulk calculations (`materialize`). They run in your
    SQL session, reuse your own and the official results, and write result tables you own (`RUN-CLIENT-DURABLE`,
    `CLIENT-RESULT-RESOLVER`). Reading results: the membership
    predicate and the explain, flow, strata and metrics derivations (`cql_databricks.result.insights`). The
    expiry of private results that the maintenance Job runs (`RUN-CLIENT-MAINTENANCE`).
- **Doesn't own:** writing FHIR data, content or value sets (the deploy's shipped sources), value-set expansion (done upstream),
  rendering (explorer), the Jobs and principals the deploy creates (`DEPLOY-OWNS-PRINCIPALS`), publishing
  shared results (the implementer's, `RUN-CLIENT-PUBLISHED`). It has no Lakebase state.
- **Interface:** the `cql_databricks.compiler`, `cql_databricks.resolvers`, `cql_databricks.data_bindings` and
  `cql_databricks.result` packages. A result's UC tags are the contract another client discovers and reuses it by.

## agent

`agent/{service,server,skills}`.

- **Owns:** the tools over the client's results and data bindings (`service`), the MCP surface, a tool registry
  and the MCP App (`server`), and the skills the server serves and the deploy publishes (`skills`).
- **Doesn't own:** the Specification tools. The Specification Explorer registers those.
- **Interface:** MCP.

## ui

`ui/{server,web,kit}`.

- **Owns:** the UI App, the one Databricks App every UI runs in (`APP-UI-HOST`): the list of UIs, the UI contract
  (`APP-UI-CONTRACT`), the URL layout (`APP-UI-URLS`), the App's user API scopes (`APP-UI-SCOPES`), the routes every
  UI shares (health, the workspace host, the environments, the cache revision), the shell and its intro, and the kit:
  the top bar, the theme, the icons, the design tokens and the data cache.
- **Doesn't own:** any UI. It imports none and names them only in `uis.json`.
- **Interface:** an App, and to a UI the contract and the kit.

## explorer

`explorer/{web,server}`.

- **Owns:** the Specification document (narrative, provenance, lenses, outline), opening and running a
  library without editing it (`APP-READ-ONLY`), the run log and the Genie panel.
- **Doesn't own:** running measures or deriving results. It calls the client, as the signed-in user, like
  any other caller (`SEC-OBO`). The App it runs in is the UI App's.
- **Interface:** a UI of the UI App, at `/explorer`.

## welcome

`welcome/`.

- **Owns:** the welcome tour, the UI App's intro (`APP-WELCOME`).
- **Doesn't own:** any route. It links into the Specification Explorer by URL (`APP-UI-LINKS`).
- **Interface:** a UI of the UI App, at `/welcome`.

## installer

`installer/`, the `cql-databricks-installer` package, attached to each GitHub Release.

- **Owns:** installing a sandbox from a Databricks notebook, as its user (`DEPLOY-WORKSPACE-INSTALLER`): the release it
  carries, the answers it asks for, and making the bundle's resources through the SDK.
- **Doesn't own:** any deploy step. It runs the deploy's own (`scripts/deploy/`), and reads its resources from
  `databricks.yml` (`SVC-DEPLOY-BUNDLE`).
- **Interface:** a library: `install()` and `uninstall()` in a notebook.

## Apps

| App | Feature |
|---|---|
| `cql-databricks-compiler` | compiler |
| `cql-databricks-ui` | ui, which serves every UI: explorer and welcome |
| `mcp-cql-databricks` | agent |

The Apps find each other by name (`SVC-APP-TOPOLOGY`). None of them uses Lakebase.

## Client verbs

| Verb | Runs where | Who owns the work |
|---|---|---|
| `compile(...)` | the compiler service | nobody; it returns SQL |
| `run(...)` | your session or warehouse | you: retries, tables, cleanup |
| `materialize(...)` | your SQL warehouse, through the client (`cql_databricks.result`) | you; the client manages the tables |

The client's mode is fixed when you construct it. It never switches per call (`BUILD-CLIENT-SCOPES`).

## Dependency rules

1. No two-way dependencies between features.
2. HTTP counts as a dependency.
3. Each feature exposes one public package. Other features import only that.
4. One owner per definition: the membership predicate, the results address and the fingerprint each have
   one implementation.
5. A feature reads another's data through its interface, never by querying its tables.
6. Contracts customers implement, the data contract (the per-type views returning a `resource` struct)
   and the change log, are versioned on purpose (`DATA-CONTRACT`).

Known crossings: the agent reads result tables through the client's reader (`agent/wiring.py`). The UI App, Specification Explorer and agent servers import `cql_databricks_common`. A dependency check
(`CHECK-FEATURE-DEPS`) is not built yet.
