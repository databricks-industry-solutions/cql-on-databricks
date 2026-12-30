# Explorer

The Explorer is everything people open in a browser. One Databricks App, `cql-databricks-explorer` (the Explorer App), serves it, and each visualization is a module with its own paths (`APP-EXPLORER-HOST`). One App means one URL, one sign-in consent, and one `CAN_USE` grant for every module.

| Module | Path | What It Shows |
|---|---|---|
| Specification | `/explorer` | A measure as a document built from its ELM, with prose from its narrative tags, and an Analytics tab that explores the results of the measure's runs |
| Welcome | `/welcome` | The [welcome tour](#the-welcome-tour), the Explorer's intro, which tells the product's story one step at a time |

## The Specification

The Specification shows a measure as a [document](docs/design.md#the-specification-document) built from its ELM, with prose from its [narrative tags](docs/design.md#narrative-tags), and an [Analytics tab](docs/design.md#analytics) that explores the results of the measure's runs. For the top bar, the panes, the Open page, the CQL source, and the Genie panel, see [UI Layout](docs/design.md#ui-layout).

The Specification opens a library from an environment's knowledge or a workspace folder, as the signed-in user, and edits nothing (`APP-READ-ONLY`). CQL is written elsewhere, in Genie Code or a notebook. It doesn't evaluate CQL itself. It runs the measure through the Python client's durable calculations, on the warehouse the reader picked. Results go to the environment's draft schema, where only that user can read them (`RUN-CLIENT-DRAFT-RESULTS`), and each run is logged for operators in the [run log](docs/design.md#the-run-log).

The URL sets the view and every selection, so a link reopens the same screen, and whoever opens it runs it as themselves (`APP-EXPLORER-URL`). For example, `/explorer/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator` opens the `Numerator` define of the newest `DiabetesHighOrMissingA1c` in the `uat` environment. For every parameter, see [Links](docs/design.md#links).

## The Welcome Tour

The welcome tour is the Explorer's Welcome module and its intro (`APP-WELCOME`). It tells the product's story in five steps (What CQL is, Quality management, Open medical models, Agents, and How it works), and each step has a tab, a figure, and one or two links into the product.

- **Links:** A link opens either the example measure, by an Explorer URL such as `/explorer/define?mode=static` (`APP-MODULE-LINKS`), or a published notebook in a new tab. A notebook link uses the workspace host from the App's `/api/workspace-host`. When the deployment reports no host, the tour shows the notebook's path as text instead.
- **Opening:** `/welcome` opens the tour, and an install links to it (`DEPLOY-FIRST-RUN`). The shell lists the tour as the intro in `explorer/web/src/shell/modules.ts`, so the first visit to `/` redirects to it, and later visits go to the Specification. The bar's welcome button opens it from any module.
- **Closing:** Closing the tour returns to where it was opened, or else to the Specification.
- **Adding a Step:** The steps are `WELCOME_STEPS` in `explorer/web/src/welcome/steps.ts`, and their figures are in `explorer/web/src/welcome/figures/`. A step added there appears in the tour. The tour has no server routes.

## How the App Serves Modules

A module's id is the first segment of its paths and the prefix of its routes: `/<id>/...` and `/api/<id>/...` (`APP-MODULE-URLS`). The App itself serves `/`, the built assets, and the routes every module shares: `/api/health`, `/api/workspace-host`, `/api/environments`, `/api/cache/...`, and `/api/debug/...`.

A module's web side is a folder under `explorer/web/src/`. Its `index.tsx` exports one `MODULE` value, typed by `Module` in `explorer/web/src/kit/contract.ts`, with the module's id, its title, and the screen the shell renders. A module with routes also has a server side, a subpackage of `cql_databricks_explorer`. Its `module.py` exposes a `MODULE` value, typed by `Module` in `explorer/server/src/cql_databricks_explorer/contract.py`, with the same id, the user API scopes its routes call with, and a `mount` that builds its routers from what the App shares (`APP-MODULE-CONTRACT`). The App requests the union of every module's scopes (`APP-EXPLORER-SCOPES`).

The shell hands every module's screen the chrome all modules share: the reader's appearance and the intro's toggle. The kit holds what the shell and two or more modules use: the contract, the top bar, the theme, the icons, the design tokens (`theme.css`, `chrome.css`), and the data cache. A module imports only its own files and the kit, and reaches another module only by URL. `explorer/web/src/shell/modules.test.tsx` fails on an import that crosses into another module (`APP-MODULE-LINKS`). The compiler and the agent's MCP server are separate Apps.

## Components

| Directory | What It Is |
|---|---|
| `explorer/server` | `cql_databricks_explorer`, the FastAPI App: the module contract (`contract.py`), the App and its list of modules with routes (`app.py`), the shared routes (`routes/`), the cache revision (`cache_stamp.py`), and each module's server (`specification/`) |
| `explorer/server/deploy` | The App's `app.yaml` and `requirements.txt` |
| `explorer/server/src/cql_databricks_explorer/specification/schema` | `specification.xsd`, the Specification document schema, and example instances. Tests validate the instances against it |
| `explorer/server/src/cql_databricks_explorer/specification/explain` | The narrative tag parser (`narrative.py`), its [check](docs/design.md#the-narrative-check) (`narrative_check.py`), and the reference set a narrative resolves against (`reference_set.py`, `SPEC-EXPLAIN-INPUTS`) |
| `explorer/web` | `@cql-databricks/explorer`, the single-page app, built with Vite: the shell (`src/shell`), the kit (`src/kit`), and each module's web side. In `src/specification`, `measures/` holds the screens and `authoring/` the ELM graph and CQL highlighting helpers. `src/welcome` is the tour |
| `explorer/packages/cql-grammar` | The CQL grammar, in Monaco's Monarch format, that the CQL highlighting reads (`APP-GRAMMAR`) |
| `explorer/scripts` | `build-ui-fixtures.sh` and `translate-cql.init.gradle` (the UI fixtures), and `check-narratives.sh` (the narrative check) |

## Add a Module

1. Make a folder under `explorer/web/src/` with an `index.tsx` that exports a `MODULE` value, and list it in `explorer/web/src/shell/modules.ts`.
2. If the module has routes, make a subpackage of `cql_databricks_explorer` with a `module.py` that exposes a `MODULE` value with the same id, and list it in `MODULES` in `explorer/server/src/cql_databricks_explorer/app.py`. Its routes go under `/api/<id>/`.
3. Add its scopes to the App's `user_api_scopes` in `databricks.yml`. The contract test fails until they match (`APP-EXPLORER-SCOPES`).

Styles follow the [style guide](docs/style-guide.md).

## Run It Locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the Explorer App (`:3000`), and the Vite dev server (`:5173`). It reads `databricks.local.yml` for workspace settings, the optional `.env` for local settings, and `~/.databrickscfg` for auth.

## Build and Test

From the repository root:

```bash
npm run explorer:build   # build the SPA, every module included, into explorer/web/dist
npm run typecheck        # every npm workspace
npm test                 # every npm workspace
```

The server tests run with pytest from `explorer/server` in the root venv. `scripts/test.sh` runs both the npm and the pytest suites.

## Docs

| File | What It Covers |
|---|---|
| [Explorer Design](docs/design.md) | The Specification's screen, document, Analytics tab, narrative tags, run log, and links |
| [Authoring Narrative Tags](docs/authoring.md) | How to write the tags in a measure's CQL that become the Specification's prose: tag names, markdown, links, embeds, and translator limits |
| [Explorer Style Guide](docs/style-guide.md) | Tokens and component rules. Read it before changing the UI |
| [Explorer Requirements](docs/requirements.md) | The Explorer's requirements, including the App's, the modules', and the tour's |
