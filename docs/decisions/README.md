# Decision and Step IDs

Code and docs cite these IDs. This index lists each settled decision with one line on what it decided, and a pointer to its record or to the requirement that states it. A settled decision amends or creates a requirement. Requirements are in [`../requirements.md`](../requirements.md) and the registries it lists. "Index only" means the decision has no record of its own, and its requirement text, where one exists, is in the registry.

| ID | What it decided | Pointer |
|---|---|---|
| `API-CONTENT-ADDRESSED` | Expensive read routes in the Specification Explorer are content-addressed GETs, so they can be cached. | Index only |
| `BINDINGS-INTO-CLIENT` | Data Bindings ships inside the `cql-databricks` client, in `compiler/client/`. | Index only |
| `CALC-API` | Retired with the evaluator App's HTTP API. | `DEC-STATELESS-SERVICES` |
| `CALC-ONLY` | A conformance comparison times the calculation alone, without infrastructure (`MeasureCalcOnlySpec`). | Index only |
| `CARVE-CONTENT` | Content became the importer, the synthesizer, and the resolver. Its separate store and registry were removed. | `DEC-CONTENT-LOADERS-AND-RESOLVER` |
| `COMMON-LIBRARY` | `common/` (`cql_databricks_common`) is a small library that the servers and apps share. | Index only |
| `DEC-AGENT-EXPLORER-CYCLE` | The Specification Explorer may depend on the agent, never the reverse. | Index only |
| `DEC-BINDINGS-IN-CLIENT` | Data Bindings is a subpackage of the client (`cql_databricks.data_bindings`), not its own distribution. | Index only |
| `DEC-CLIENT-PER-FEATURE` | One client distribution holds per-feature subpackages under the `cql_databricks` namespace. | Index only |
| `DEC-CLIENT-PUBLISHES-DATA-SOURCE` | The client publishes a data source as views over tables, and it never writes data. | `BIND-PUBLISH` |
| `DEC-COMMON-HOME` | `cql_databricks_common` is a small shared server library. It is not public interface, and the client doesn't use it. | Index only |
| `DEC-CONSOLE-TOPOLOGY` | Each feature that serves requests runs as one App, which serves its own UI and API in one process. | Index only |
| `DEC-CONTENT-LOADERS-AND-RESOLVER` | Tagged UC tables are the store of record for content. There is no separate store, database, or App. | Index only |
| `DEC-ENGINE-PLUGIN` | The client finds engines through the `cql_databricks.engines` entry-point group. | Index only |
| `DEC-ENGINE-SESSION-OPTIONS` | Engine options are session settings, set once up front, so each call is `cql(...)`. | Index only |
| `DEC-ENVIRONMENT` | Every run is in one environment, which is the objects tagged with its name, each with a role. A client given nothing runs in the default environment. | [environments.md](environments.md), `CLIENT-ENVIRONMENT` |
| `DEC-EVALUATOR-APP-REHOME` | The Python evaluator App's work moved into the client and the Specification Explorer server, run as the signed-in user. | `RESULT-INTO-CLIENT` |
| `DEC-EXPLORER-ONE-MODULE` | The Specification Explorer has one module. Sharing, Mapping, Scheduling, and Data Readiness are not part of it. | `EXPLORER-ONE-MODULE` |
| `DEC-FEATURE-ORDER` | Feature order, lowest first: compiler (with the client), agent, and explorer. | Index only |
| `DEC-GENIE-VIEW-ORIGIN` | Genie One's view runs in a sandboxed frame on the UI App's own origin, not on a second origin. | [genie-panel.md](genie-panel.md) |
| `DEC-KNOWLEDGE-LAYOUT-HOME` | The client owns and checks the knowledge and terminology layouts. The deploy's shipped sources write them. | Index only |
| `DEC-LIBRARY-OWNS-RESULTS` | A library version owns its results. A shared library's defines are computed once, in its own schema, for every measure that includes it. | [compiler requirements](../../compiler/docs/requirements.md) |
| `DEC-MODEL-SUPERSET-BOUND` | The compiler's superset is FHIR R4 for the modeled resources, with every element and every `value[x]` slot. | [data-shapes.md](data-shapes.md), `DATA-MODEL-SUBSET` |
| `DEC-NO-CONTENT-PUBLISHING` | The product reads knowledge and terminology and never publishes them. Users author and run in places of their own, and their results go to `draft_results` or a schema they own. | `CLIENT-RESOLVER-READ-WRITE`, `CONTENT-IMPORT-MEASURES`, [knowledge-layer.md](knowledge-layer.md) |
| `DEC-NOTEBOOK-DEFAULT-RESOLVER` | A notebook's `connect()` with no resolvers named runs in the default environment, and it never picks among data sources. | [environments.md](environments.md), `CLIENT-ENVIRONMENT-RESOLVER` |
| `DEC-ONE-VERB-ENGINE-OPTION` | Retired: there is no evaluator engine. `cql()` runs on the caller's compute. | `DEC-STATELESS-SERVICES` |
| `DEC-POINT-UC-FUNCTION` | Retired: point evaluation runs in a separate point App, not a UC function. | `EVALUATOR-RETIRE` |
| `DEC-PROVIDER-RELATION` | A retrieve reads the relation its data resolver returns. A DataFrame is for development on Spark only, and published data must be readable by SQL alone. | [providers.md](providers.md), `BIND-RELATION`, `BIND-PUBLISHED-VIEW` |
| `DEC-PUBLISHED-STORE-LOCATION` | Published data, knowledge, and their stores live in an environment's standard schemas, not in schemas each customer names. | [environments.md](environments.md), `DATA-ENVIRONMENT-LAYOUT` |
| `DEC-RELATIONAL-LOWERING` | The relational lowering is the compiler's only SQL lowering. It emits no lambda, higher-order function, catalog function, or SQL UDF. | [relational-lowering.md](relational-lowering.md) |
| `DEC-RESOURCE-VARIANT` | `__resource` stays a typed struct, not a `VARIANT`: FHIR R4 JSON with some fields left out and loops cut. | [resource-schema.md](resource-schema.md), `DATA-MODEL-STATIC-STRUCT`, `DATA-MODEL-CUTS` |
| `DEC-RESULT-IDENTITY` | A result is identified by what it computes: its SQL, its parameter values, the defines it reads, the data and terminology it binds, and the codes of its value sets. | `RUN-CLIENT-RESULT-IDENTITY` |
| `DEC-RESULT-SCOPE` | A run finds results in two layers: the caller's own results, owner only, and then the environment's official results. | `RUN-CLIENT-RESULT-OWNERSHIP`, [environments.md](environments.md) |
| `DEC-RUN-LOG-FAILURE` | The run log is written in the background and never delays a run. A failed write is logged at ERROR with the run ID. | [run-log.md](../../explorer/docs/run-log.md) |
| `DEC-RUN-LOG-LOCATION` | The run log lives in a deploy-created `explorer` schema in the `explorer_catalog` bundle variable. | [run-log.md](../../explorer/docs/run-log.md) |
| `DEC-RUN-LOG-SCOPE` | The run log records Refresh and Automatic runs, including failures, with the measurement period. | [run-log.md](../../explorer/docs/run-log.md) |
| `DEC-RUN-LOG-SHAPE` | The run log is two tables, `explorer.runs` and `explorer.run_steps`, so a run that fails early still has a row. | [run-log.md](../../explorer/docs/run-log.md) |
| `DEC-SAME-ANSWER` | One compiled artifact per library version serves every strategy, and conformance runs each supported strategy. | Index only |
| `DEC-SPA-OUTPUT` | The UI App serves one SPA, built into `ui/web/dist` and shipped in the release as `ui-dist`. | Index only |
| `DEC-SPEC-SPLIT` | The Specification document model belongs to the Specification Explorer, and measure repository metadata belongs to Data Bindings. | Index only |
| `DEC-SPECIFICATION-SCOPE` | Content holds Library and Measure resources only. Specification overlays stay with the Specification Explorer. | Index only |
| `DEC-STATELESS-SERVICES` | The compiler service is stateless. Shared calling code lives in the Python client and runs as the caller. | Index only |
| `DEC-TERMINOLOGY-UC-TAG` | The terminology table is found by the `cql_databricks_terminology` tag, and value sets arrive already expanded. | Index only |
| `DEC-TOOLCHAIN-VS-EXECUTION` | The compiler is the toolchain that turns CQL into SQL, and the client runs that SQL as the caller. | Index only |
| `DEC-UI-HOST` | Every UI that people open in a browser is served by one App, the UI App, which lists each UI as its own feature. | `APP-UI-HOST` |
| `DEC-UNCERTAIN-INTEGER` | A duration, difference, or age less precise than its unit keeps its uncertainty interval inside an expression. No result column changes type. | `LANG-INTERVAL-UNCERTAINTY` |
| `DEPLOY-OWNS-PRINCIPALS` | The deploy creates the service principals that Jobs run as, before `bundle deploy`. The client holds no deploy code. | Index only |
| `DERIVATIONS-TO-LIBRARY` | The explain, flow, strata, and metrics derivations live in the client (`cql_databricks.result.insights`). | Index only |
| `EVALUATOR-REMOVE` | The Python evaluator App was removed, and the code that other features import moved into the client. | `EVALUATOR-RETIRE` |
| `EVALUATOR-RETIRE` | The evaluator feature is removed: its point client, point service, and point App. | Index only |
| `EXPLORER-ONE-MODULE` | The Specification Explorer keeps one module, for authoring and testing. | Index only |
| `MERGE-COMPILER-FEATURE` | `runtime/`, `client/`, and `conformance/` live under `compiler/`. The published jar names did not change. | Index only |
| `POINT-CQF-UC-FUNCTION` | Retired: the CQF engine was not run as a UC function. | `EVALUATOR-RETIRE` |
| `RESULT-INTO-CLIENT` | Durable bulk calculations, result reading, result views, and private-result expiry live in `cql_databricks.result`, shipped in the client. | Index only |
| `SCRIPTS-BY-OWNER` | A script lives with what it serves. `scripts/` keeps dev tooling. | Index only |
| `SPLIT-LAKEBASE` | Retired: no feature uses Lakebase. | Index only |
| `SPLIT-PACKAGES` | The single App package is split into per-feature packages. | Index only |
