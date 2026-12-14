# UI App

The UI App is the one Databricks App, `cql-databricks-ui`, that serves every UI people open in a browser: the
[Specification Explorer](../explorer/README.md), the [welcome tour](../welcome/README.md), and any UI added later, such as a
review UI. One App means one URL, one sign-in consent and one `CAN_USE` grant for all of them.

## What it does

- Hosts the UIs `uis.json` lists (`APP-UI-HOST`). Adding a UI means listing it there. Neither the server's code nor
  the shell's names a UI.
- Gives each UI its own paths and routes: `/<id>/...` and `/api/<id>/...` (`APP-UI-URLS`).
- Serves what every UI shares: health, the workspace host, the environments, the cache revision, the top bar, the
  theme and the intro.
- Declares every scope its UIs call with as the signed-in user (`APP-UI-SCOPES`).

UIs reach each other only by URL (`APP-UI-LINKS`). The compiler and the agent's MCP server stay their own Apps.

## Components

| Directory | What it is |
|---|---|
| `ui/server` | The FastAPI App, `cql_databricks_ui`: the contract (`contract.py`), the list (`uis.json`, `registry.py`), the App (`app.py`), the shared routes and the cache revision |
| `ui/server/deploy` | The App's `app.yaml` and `requirements.txt` |
| `ui/web` | The shell SPA: the router, the intro, and the one Vite build of every listed UI |
| `ui/kit` | `@cql-databricks/ui-kit`, what every UI's web package shares: the contract (`contract.ts`), the top bar, the theme, the icons, the design tokens (`theme.css`, `chrome.css`) and the data cache |

## Add a UI

1. Make a top-level feature folder with a web package that exports a `ui` value (`UiModule` in
   `ui/kit/src/contract.ts`), and add it to the root `package.json` workspaces.
2. If it has routes, give it a Python package that exposes a `UI` value (`ui/server/src/cql_databricks_ui/contract.py`).
   Its routes go under `/api/<id>/`. Stage the package in `scripts/deploy/stage-app.sh`.
3. List it in `ui/server/src/cql_databricks_ui/uis.json`.
4. Add its scopes to the App's `user_api_scopes` in `databricks.yml`. The contract test fails until they match.

## Run it locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the UI App (`:3000`) and the Vite dev server
(`:5173`).

## Build and test

From the repository root:

```bash
npm run ui:build      # build the shell with every listed UI into ui/web/dist
npm run typecheck     # every npm workspace
npm test              # every npm workspace
```

The server tests run with pytest from `ui/server` in the root venv. `scripts/test.sh` runs them all. The UI App's
requirements are in [docs/requirements.md](docs/requirements.md).
