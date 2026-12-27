# UI App

The UI App is the one Databricks App, `cql-databricks-ui`, that serves every UI people open in a browser: the [Specification Explorer](../explorer/README.md), the [welcome tour](#welcome-tour), and any UI added later, such as a review UI. One App means one URL, one sign-in consent and one `CAN_USE` grant for all of them.

## What It Does

- **Hosts Listed UIs:** Hosts the UIs that `uis.json` lists (`APP-UI-HOST`). Adding a UI means listing it there. Neither the server's code nor the shell's hardcodes a UI.
- **Routes:** Gives each UI its own paths: `/<id>/...` and `/api/<id>/...` (`APP-UI-URLS`).
- **Shared Routes:** Serves what every UI shares: health, the workspace host, the environments, the cache revision, the top bar, the theme and the intro.
- **Scopes:** Declares every scope its UIs call with as the signed-in user (`APP-UI-SCOPES`).

UIs reach each other only by URL (`APP-UI-LINKS`). The compiler and the agent's MCP server stay their own Apps.

## Components

| Directory | What it is |
|---|---|
| `ui/server` | The FastAPI App, `cql_databricks_ui`: the contract (`contract.py`), the list (`uis.json`, `registry.py`), the App (`app.py`), the shared routes and the cache revision |
| `ui/server/deploy` | The App's `app.yaml` and `requirements.txt` |
| `ui/web` | The shell SPA: the router, the intro, and the one Vite build of every listed UI |
| `ui/kit` | `@cql-databricks/ui-kit`, what every UI's web package shares: the contract (`contract.ts`), the top bar, the theme, the icons, the design tokens (`theme.css`, `chrome.css`) and the data cache |
| `welcome` | The welcome tour, a UI of this App (see [Welcome Tour](#welcome-tour)) |

## The UI List

`uis.json` lists each UI with its id, its title, its npm package and, for a UI with routes of its own, the Python module that exposes its `UI`. It also names the home UI and the intro. The server reads the list at startup, and the shell's build reads the same file, so the browser and the server serve the same UIs (`APP-UI-HOST`). A bad id, a repeated id, a `home` or `intro` that names no listed UI, or a server module whose `UI` is missing or set to another id fails the App at startup and the shell's build.

The server's `UI` value holds the UI's id, its user API scopes and a `mount`. The mount builds the UI's routers from what the host shares, the compiler's client and the environments. A mount also names the stores its responses depend on, which move the cache revision (`PERF-CACHE-REVISION`), and which of its GETs a browser may cache, as an allowlist (`APP-UI-CONTRACT`).

The shell hands every screen the chrome that all UIs share: the reader's appearance and the intro's toggle. The top bar, the theme store, the icons, the design tokens and the data cache come from the kit.

## Add a UI

1. Make a top-level feature folder with a web package that exports a `ui` value (`UiModule` in `ui/kit/src/contract.ts`), and add it to the root `package.json` workspaces.
2. If it has routes, give it a Python package that exposes a `UI` value (`ui/server/src/cql_databricks_ui/contract.py`). Its routes go under `/api/<id>/`. Stage the package in `scripts/deploy/stage-app.sh`.
3. List it in `ui/server/src/cql_databricks_ui/uis.json`.
4. Add its scopes to the App's `user_api_scopes` in `databricks.yml`. The contract test fails until they match (`APP-UI-SCOPES`).

Styles follow the [design system](../explorer/docs/design-system.md).

## Welcome Tour

The welcome tour tells the product's story one step at a time (`APP-WELCOME`). Each step ends in a real place: the example measure in the Specification Explorer, or a published notebook.

- **Steps:** Each step has a tab, a figure and an Explore now. The steps are `WELCOME_STEPS` in `welcome/src/steps.ts`. To add a step, add it there, and it appears in the tour.
- **Explore Now:** Explore now opens a Specification Explorer URL, under the workspace host the backend reports, or a published notebook's path if the host is unknown. It never opens an import (`APP-UI-LINKS`).
- **Opening:** `/welcome` opens the tour, which an install links to (`DEPLOY-FIRST-RUN`). `uis.json` lists the tour as the App's intro, so `/` opens it the first time a browser opens the App, and the home UI after that. The bar's welcome button opens it from any UI.
- **Closing:** Closing the tour returns to where it was opened, else to the home UI.
- **Workspace Host:** The tour has no server of its own. It reads the workspace host from the App's `/api/workspace-host`.

| Path | What it is |
|---|---|
| `welcome/src/index.tsx` | The `ui` value the UI App's shell renders (`APP-UI-CONTRACT`) |
| `welcome/src/Welcome.tsx` | The tour |
| `welcome/src/steps.ts` | The steps, and where each Explore now goes |
| `welcome/src/figures/` | The steps' figures |

## Run It Locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the UI App (`:3000`) and the Vite dev server (`:5173`).

## Build and Test

From the repository root:

```bash
npm run ui:build      # build the shell with every listed UI into ui/web/dist
npm run typecheck     # every npm workspace
npm test              # every npm workspace
npm run test -w @cql-databricks/welcome
```

The server tests run with pytest from `ui/server` in the root venv. `scripts/test.sh` runs them all. The UI App's requirements are in [docs/requirements.md](docs/requirements.md), including the tour's (`APP-WELCOME`).
