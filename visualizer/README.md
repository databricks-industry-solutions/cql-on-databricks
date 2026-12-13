# Visualizer

The Visualizer is an App for reading and running a measure. You open a measure and read it as a
Specification document built from its ELM. You pick an environment and a SQL warehouse, then run it. The
figures in the document come from the results.

## What it does

- Specification. Each define renders once, with its prose, its CQL and its dependencies, with dependency
  counts in both directions (`APP-DEP-COUNTS`). Prose comes from the CQL's narrative tags and the measure's
  FHIR `Measure` resource: only the author's words ([narrative-tags.md](docs/narrative-tags.md)).
- Read-only. It opens a library from an environment's knowledge or a workspace folder, as you, and edits
  nothing. CQL is written elsewhere, such as in Genie Code or a notebook (`APP-READ-ONLY`).
- Code. The Code tab shows the CQL of the measure and of every library it includes, one full-height card each on
  one scroll. The nav stays in Code and marks the define it picks (`APP-LOGIC-VIEW`).
- Open. The Open button in the top bar goes to the Open page, which shows each measure as a card, from the
  environment's knowledge, a store or a workspace folder (`APP-HOME`). ⌘K on macOS and Ctrl+K elsewhere open the
  quick switcher from any screen (`APP-OPEN-PALETTE`).
- Links. The URL opens what it names: `env`, the environment (else the default); `at`, a location; `open`,
  a library as `Name@version`, or `Name` for its newest version; and `crit`, a define. For example
  `/measures/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator`. Whoever opens a link runs it as
  themselves (`APP-VISUALIZER-URL`, `KNOWLEDGE-LINK-IDENTIFIER`).
- Run. The execution control at the top is a Refresh play button, then the run status and a menu of the
  environment, the warehouse and Automatic (`APP-EXECUTION-PILL`). A measure opens in the default environment
  in Automatic, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). Refresh
  runs the measure through the Python client's durable calculations, as you, on the warehouse you picked.
  Results go to the environment's draft schema, as tables only you can read (`RUN-CLIENT-DRAFT-RESULTS`). Opening a measure reopens its last matching results when they exist
  (`RUN-CLIENT-REQUEST-REOPEN`).
- Genie. A panel that hosts Genie One's own view as you, with the open measure, define and environment as context.
  Genie One uses the agent's tools when the agent is connected to it ([agent](../agent/README.md)). Off unless the
  deploy sets it up (`genie_panel`, `APP-GENIE-PANEL`).
- Run log. Every run is written in the background to Delta tables for operators
  ([run-log.md](docs/run-log.md)).
- CQL highlighting in the browser, from a Monarch grammar (`APP-GRAMMAR`).

The Visualizer computes nothing itself. It calls the client like any other caller.

## Components

| Directory | What it is |
|---|---|
| `visualizer/src` | The React SPA (Vite). `measures/` is the workspace and Specification, `authoring/` the CQL helpers, `welcome/` the welcome page |
| `visualizer/packages/cql-grammar` | The Monaco Monarch grammar for CQL |
| `visualizer/server` | The FastAPI backend, `cql_databricks_visualizer`. It serves the built SPA and `/api` |
| `visualizer/server/src/cql_databricks_visualizer/schema` | `specification.xsd`, the Specification document schema, and example instances. Tests validate the instances against it |
| `visualizer/server/src/cql_databricks_visualizer/explain` | The reference set: every name, read and value set a library's compile declares (`SPEC-EXPLAIN-INPUTS`) |
| `visualizer/server/deploy` | The App's `app.yaml` and `requirements.txt` |
| `visualizer/scripts` | `build-design-doc.mjs`, which builds the design-system HTML page |

## Run it locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the compiler (`:8080`), the agent's MCP server (`:3002`), the Visualizer backend (`:3000`) and the
Vite dev server (`:5173`). It reads `databricks.local.yml` for workspace settings, the optional `.env` for
local settings, and `~/.databrickscfg` for auth. Without `--dev` it serves the built SPA on `:3000`.

## Build and test

In `visualizer/`:

```bash
npm run ui:build      # build the SPA into visualizer/dist
npm run typecheck
npm test              # vitest
```

The backend tests run with pytest from `visualizer/server` in the root venv. `scripts/test.sh` runs both.

`npm run doc:design` builds `visualizer/docs/design-system.html` from
[design-system.md](docs/design-system.md) and `docs/design-system.tmpl.html`. The output is not
gitignored.

## Docs

| File | What it covers |
|---|---|
| [docs/design-system.md](docs/design-system.md) | Tokens, type scale and component rules. Read before changing the UI |
| [docs/narrative-tags.md](docs/narrative-tags.md) | The CQL annotation tags behind the Specification's prose, and their precedence |
| [docs/run-log.md](docs/run-log.md) | The run log tables and their grants |

The Visualizer's requirements are in [docs/requirements.md](docs/requirements.md).
