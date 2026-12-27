# Explorer

The Explorer is everything people open in a browser. One Databricks App, `cql-databricks-ui` (the Explorer App), serves it, and each visualization is a module with its own paths. One App means one URL, one sign-in consent and one `CAN_USE` grant for every module.

| Module | Path | What it shows |
|---|---|---|
| Specification | `/explorer` | A measure as a Specification document built from its ELM. You pick an environment and a SQL warehouse, then run it, and the figures in the document come from the results |
| Welcome | `/welcome` | The [welcome tour](docs/welcome.md), the Explorer's intro, which tells the product's story one step at a time |

## What the App does

- Serves every module the Explorer lists in code, once in the server and once in the web shell (`APP-UI-HOST`).
- Gives each module its own paths and routes: `/<id>/...` and `/api/<id>/...` (`APP-UI-URLS`).
- Serves what every module shares: health, the workspace host, the environments, the cache revision, the top bar, the theme and the intro.
- Declares every scope its modules call with as the signed-in user (`APP-UI-SCOPES`).

Modules reach each other only by URL (`APP-UI-LINKS`). The compiler and the agent's MCP server stay their own Apps.

## What the Specification does

- Specification. Each define renders once, with its prose, its CQL and its dependencies, with dependency counts in both directions (`APP-DEP-COUNTS`). Prose comes from the CQL's narrative tags and the measure's FHIR `Measure` resource: only the author's words ([narrative-tags.md](docs/narrative-tags.md)).
- Read-only. It opens a library from an environment's knowledge or a workspace folder, as you, and edits nothing. CQL is written elsewhere, such as in Genie Code or a notebook (`APP-READ-ONLY`).
- CQL source. On the Specification tab, the CQL toggle in the top bar shows the CQL of the measure and of every library it includes, one full-height card each on one scroll. The nav stays in the CQL source and marks the define it picks (`APP-LOGIC-VIEW`).
- Analytics. The Analytics tab shows the population through the measure, from the runs' results and the environment's data, as you (`APP-ANALYTICS`). Its sections are a tree in the left pane. Overview states the rate, the open gaps, the rate at risk from thin months in the data, and where patients stop, with the criterion that stopped them. Trends runs the measure over rolling windows, or the same season each year for a period shorter than a year, and splits why the rate moved between two of them. Breakdowns scores the measure by stratum and shows which criteria fail together, overall and by group. Compare splits the patients two defines name. Patient Journey lists the Initial Population beside the open patients, each in a tab, with their landing in each window, their timeline and care plan, when their evidence ages out, where their values sit against the CQL's thresholds, and their result at every define. Terminology shows each value set's code system mix and hits by code. Data Fitness checks the records by month, how full each element is and how far back the data reaches. Every question is read from the ELM by rule.
- Export PDF. A button in the top bar prints the Specification through the browser, which saves it as a PDF. The PDF holds the whole document opened, with its figures and inline charts, and names the environment and refresh its figures come from (`SPEC-EXPORT-PDF`).
- Open. The Open button in the top bar goes to the Open page, which shows each measure as a card, from the environment's knowledge, a store or a workspace folder (`APP-HOME`). ⌘K on macOS and Ctrl+K elsewhere open the quick switcher from any screen (`APP-OPEN-PALETTE`).
- Links. The URL opens what it names: `env`, the environment (else the default); `at`, a location; `open`, a library as `Name@version`, or `Name` for its newest version; and `crit`, a define. For example `/explorer/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator`. Whoever opens a link runs it as themselves (`APP-EXPLORER-URL`, `KNOWLEDGE-LINK-IDENTIFIER`).
- Run. The execution control at the top is a Refresh play button, then the run status and a menu of the environment, the warehouse and Automatic (`APP-EXECUTION-PILL`). A measure opens in the default environment in Automatic, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). Refresh runs the measure through the Python client's durable calculations, as you, on the warehouse you picked. Results go to the environment's draft schema, as tables only you can read (`RUN-CLIENT-DRAFT-RESULTS`). Opening a measure reopens its last matching results when they exist (`RUN-CLIENT-REQUEST-REOPEN`).
- Genie. A panel that hosts Genie One's own view as you, with the open measure, define and environment as context. Genie One uses the agent's tools when the agent is connected to it ([agent](../agent/README.md)). Off unless the deploy sets it up (`genie_panel`, `APP-GENIE-PANEL`).
- Run log. Every run is written in the background to Delta tables for operators ([run-log.md](docs/run-log.md)).
- CQL highlighting in the browser, from a Monarch grammar (`APP-GRAMMAR`).

The Specification computes nothing itself. It calls the client like any other caller.

## Components

| Directory | What it is |
|---|---|
| `explorer/server` | `cql_databricks_explorer`, the FastAPI App: the module contract (`contract.py`), the list of modules with routes and the App itself (`app.py`), the shared routes, the cache revision, and each module's server (`specification/`) |
| `explorer/server/deploy` | The App's `app.yaml` and `requirements.txt` |
| `explorer/server/src/cql_databricks_explorer/specification/schema` | `specification.xsd`, the Specification document schema, and example instances. Tests validate the instances against it |
| `explorer/server/src/cql_databricks_explorer/specification/explain` | The reference set: every name, read and value set a library's compile declares (`SPEC-EXPLAIN-INPUTS`) |
| `explorer/web` | `@cql-databricks/explorer`, the one Vite build of the SPA: the shell (`src/shell`), the kit (`src/kit`), and each module's web side. In `src/specification`, `measures/` is the workspace and the Specification, and `authoring/` the CQL helpers. `src/welcome` is the tour |
| `explorer/packages/cql-grammar` | The Monaco Monarch grammar for CQL |
| `explorer/scripts` | `build-design-doc.mjs`, which builds the design-system HTML page, the UI fixture build and the narrative check |

## Modules

A module's web side is a folder under `explorer/web/src/` whose `index.tsx` exports one `MODULE` value (`Module` in `explorer/web/src/kit/contract.ts`): its id, its title, and the screen the shell renders. A module with routes also has a subpackage of `cql_databricks_explorer` whose `module.py` exposes `MODULE` (`Module` in `explorer/server/src/cql_databricks_explorer/contract.py`): the same id, the user API scopes its routes call, and a `mount` that builds its routers from what the App shares (`APP-UI-CONTRACT`).

The shell hands every module's screen the chrome all modules share: the reader's appearance and the intro's toggle. The kit holds what the shell and two or more modules use: the contract, the top bar, the theme, the icons, the design tokens (`theme.css`, `chrome.css`) and the data cache. A module imports only its own files and the kit, and `explorer/web/src/shell/modules.test.tsx` fails on an import that crosses into another module (`APP-UI-LINKS`).

## Add a module

1. Make a folder under `explorer/web/src/` with an `index.tsx` that exports a `MODULE` value, and list it in `explorer/web/src/shell/modules.ts`.
2. If the module has routes, make a subpackage of `cql_databricks_explorer` with a `module.py` that exposes a `MODULE` value with the same id, and list it in `MODULES` in `explorer/server/src/cql_databricks_explorer/app.py`. Its routes go under `/api/<id>/`.
3. Add its scopes to the App's `user_api_scopes` in `databricks.yml`. The contract test fails until they match (`APP-UI-SCOPES`).

Styles follow the [design system](docs/design-system.md).

## Run it locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the Explorer App (`:3000`) and the Vite dev server (`:5173`). It reads `databricks.local.yml` for workspace settings, the optional `.env` for local settings, and `~/.databrickscfg` for auth.

## Build and test

From the repository root:

```bash
npm run explorer:build   # build the SPA, every module included, into explorer/web/dist
npm run typecheck        # every npm workspace
npm test                 # every npm workspace
```

The server tests run with pytest from `explorer/server` in the root venv. `scripts/test.sh` runs them all.

`npm run doc:design -w @cql-databricks/explorer` builds `explorer/docs/design-system.html` from [design-system.md](docs/design-system.md) and `docs/design-system.tmpl.html`. The output is not gitignored.

## Docs

| File | What it covers |
|---|---|
| [docs/design-system.md](docs/design-system.md) | Tokens, type scale and component rules. Read before changing the UI |
| [docs/narrative-tags.md](docs/narrative-tags.md) | The CQL annotation tags behind the Specification's prose, and their precedence |
| [docs/run-log.md](docs/run-log.md) | The run log tables and their grants |
| [docs/welcome.md](docs/welcome.md) | The welcome tour: its steps and where each one goes |

The Explorer's requirements are in [docs/requirements.md](docs/requirements.md), including the App's, the modules' and the tour's.
