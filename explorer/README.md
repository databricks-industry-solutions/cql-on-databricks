# Explorer

The Explorer is everything people open in a browser. One Databricks App, `cql-databricks-ui` (the Explorer App), serves it, and each visualization is a module with its own paths. One App means one URL, one sign-in consent and one `CAN_USE` grant for every module.

| Module | Path | What it shows |
|---|---|---|
| Specification | `/explorer` | A measure as a Specification document built from its ELM, with prose from the measure's narrative tags, and an Analytics tab that counts the population through the measure. The figures come from the runs |
| Welcome | `/welcome` | The [welcome tour](docs/welcome.md), the Explorer's intro, which tells the product's story one step at a time |

## What the App Does

- **Modules:** Serves every module the Explorer lists in code, once in the server and once in the web shell (`APP-UI-HOST`).
- **Routes:** Gives each module its own paths and routes: `/<id>/...` and `/api/<id>/...` (`APP-UI-URLS`).
- **Shared Routes:** Serves what every module shares: health, the workspace host, the environments, the cache revision, the top bar, the theme and the intro.
- **Scopes:** Declares every scope its modules call with as the signed-in user (`APP-UI-SCOPES`).

Modules reach each other only by URL (`APP-UI-LINKS`). The compiler and the agent's MCP server stay their own Apps.

## The Specification

### Read-Only

The Specification opens a library from an environment's knowledge or a workspace folder, as you, and edits nothing. CQL is written elsewhere, in Genie Code or a notebook (`APP-READ-ONLY`). The Specification computes nothing itself. It calls the Python client like any other caller.

### Refresh and Run on Open

A measure opens in the default environment in Automatic, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). Refresh runs it through the client's durable calculations, as you, on the warehouse you picked. Results go to the environment's draft schema, where only you can read them (`RUN-CLIENT-DRAFT-RESULTS`). Each run is logged for operators ([run log](docs/run-log.md)).

### URL Grammar

The URL sets the view and every selection in the table below. Whoever opens a link runs it as themselves (`APP-EXPLORER-URL`).

| Parameter | Opens |
|---|---|
| `env` | The environment. The default one when absent |
| `at` | A location |
| `open` | A library, as `Name@version`, or `Name` for its newest version |
| `crit` | A define |

For example, `/explorer/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator`. [Screens](docs/screens.md#links) lists every parameter.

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

## Add a Module

1. Make a folder under `explorer/web/src/` with an `index.tsx` that exports a `MODULE` value, and list it in `explorer/web/src/shell/modules.ts`.
2. If the module has routes, make a subpackage of `cql_databricks_explorer` with a `module.py` that exposes a `MODULE` value with the same id, and list it in `MODULES` in `explorer/server/src/cql_databricks_explorer/app.py`. Its routes go under `/api/<id>/`.
3. Add its scopes to the App's `user_api_scopes` in `databricks.yml`. The contract test fails until they match (`APP-UI-SCOPES`).

Styles follow the [design system](docs/design-system.md).

## Run It Locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the Explorer App (`:3000`) and the Vite dev server (`:5173`). It reads `databricks.local.yml` for workspace settings, the optional `.env` for local settings, and `~/.databrickscfg` for auth.

## Build and Test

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
| [docs/screens.md](docs/screens.md) | The Specification's screen: top bar, panes, Open page, CQL source, Genie panel, links |
| [docs/specification.md](docs/specification.md) | The Specification document and its figures |
| [docs/analytics.md](docs/analytics.md) | The Analytics tab |
| [docs/narrative-tags.md](docs/narrative-tags.md) | The CQL tags behind the Specification's prose |
| [docs/run-log.md](docs/run-log.md) | The run log tables and their grants |
| [docs/welcome.md](docs/welcome.md) | The welcome tour: its steps and where each one goes |
| [docs/design-system.md](docs/design-system.md) | Tokens and component rules. Read before changing the UI |

The Explorer's requirements are in [docs/requirements.md](docs/requirements.md), including the App's, the modules' and the tour's.
