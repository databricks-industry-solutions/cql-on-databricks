# Specification Explorer

The Specification Explorer is a UI for reading and running a measure. The [UI App](../ui/README.md) serves it at
`/explorer`. You open a measure and read it as a Specification document built from its ELM. You pick an environment and a SQL warehouse, then run it. The
figures in the document come from the results.

## What it does

- Specification. Each define renders once, with its prose, its CQL and its dependencies, with dependency
  counts in both directions (`APP-DEP-COUNTS`). Prose comes from the CQL's narrative tags and the measure's
  FHIR `Measure` resource: only the author's words ([narrative-tags.md](docs/narrative-tags.md)).
- Read-only. It opens a library from an environment's knowledge or a workspace folder, as you, and edits
  nothing. CQL is written elsewhere, such as in Genie Code or a notebook (`APP-READ-ONLY`).
- CQL source. On the Specification tab, the CQL toggle in the top bar shows the CQL of the measure and of every
  library it includes, one full-height card each on one scroll. The nav stays in the CQL source and marks the define
  it picks (`APP-LOGIC-VIEW`).
- Analytics. The Analytics tab shows the population through the measure, from the runs' results and the
  environment's data, as you (`APP-ANALYTICS`). Its sections are a tree in the left pane. Overview states the rate,
  the open gaps, the rate at risk from thin months in the data, and where patients stop, with the criterion that
  stopped them. Trends runs the measure over rolling windows, or the same season each year for a period shorter than
  a year, and splits why the rate moved between two of them. Breakdowns scores the measure by stratum and shows which
  criteria fail together, overall and by group. Compare splits the patients two defines name. Patient Journey lists
  the Initial Population beside the open patients, each in a tab, with their landing in each window, their timeline
  and care plan, when their evidence ages out, where their values sit against the CQL's thresholds, and their result
  at every define. Terminology shows each value set's code system mix and hits by code. Data Fitness checks the
  records by month, how full each element is and how far back the data reaches. Every question is read from the ELM
  by rule.
- Export PDF. A button in the top bar prints the Specification through the browser, which saves it as a PDF. The
  PDF holds the whole document opened, with its figures and inline charts, and names the environment and refresh its
  figures come from (`SPEC-EXPORT-PDF`).
- Open. The Open button in the top bar goes to the Open page, which shows each measure as a card, from the
  environment's knowledge, a store or a workspace folder (`APP-HOME`). ⌘K on macOS and Ctrl+K elsewhere open the
  quick switcher from any screen (`APP-OPEN-PALETTE`).
- Links. The URL opens what it names: `env`, the environment (else the default); `at`, a location; `open`,
  a library as `Name@version`, or `Name` for its newest version; and `crit`, a define. For example
  `/explorer/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator`. Whoever opens a link runs it as
  themselves (`APP-EXPLORER-URL`, `KNOWLEDGE-LINK-IDENTIFIER`).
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

The Specification Explorer computes nothing itself. It calls the client like any other caller.

## Components

| Directory | What it is |
|---|---|
| `explorer/web` | The web package, `@cql-databricks/explorer`. `src/index.tsx` is the `ui` value the UI App's shell renders. `measures/` is the workspace and Specification, `authoring/` the CQL helpers |
| `explorer/packages/cql-grammar` | The Monaco Monarch grammar for CQL |
| `explorer/server` | The Specification Explorer's routes, `cql_databricks_explorer`, under `/api/explorer/`. `ui.py` is the `UI` value the UI App mounts (`APP-UI-CONTRACT`) |
| `explorer/server/src/cql_databricks_explorer/schema` | `specification.xsd`, the Specification document schema, and example instances. Tests validate the instances against it |
| `explorer/server/src/cql_databricks_explorer/explain` | The reference set: every name, read and value set a library's compile declares (`SPEC-EXPLAIN-INPUTS`) |
| `explorer/scripts` | `build-design-doc.mjs`, which builds the design-system HTML page, and the UI fixture build |

## Run it locally

```bash
scripts/setup.sh          # once: the Python venv and npm packages
scripts/run-app.sh --dev
```

This starts the UI App with the Specification Explorer in it (`ui/README.md`). It reads `databricks.local.yml` for workspace
settings, the optional `.env` for local settings, and `~/.databrickscfg` for auth.

## Build and test

From the repository root:

```bash
npm run typecheck -w @cql-databricks/explorer
npm run test -w @cql-databricks/explorer      # vitest
```

The UI App's shell builds the Specification Explorer with every other UI (`npm run ui:build`). The server tests run with pytest
from `explorer/server` in the root venv. `scripts/test.sh` runs both.

`npm run doc:design -w @cql-databricks/explorer` builds `explorer/docs/design-system.html` from
[design-system.md](docs/design-system.md) and `docs/design-system.tmpl.html`. The output is not gitignored.

## Docs

| File | What it covers |
|---|---|
| [docs/design-system.md](docs/design-system.md) | Tokens, type scale and component rules. Read before changing the UI |
| [docs/narrative-tags.md](docs/narrative-tags.md) | The CQL annotation tags behind the Specification's prose, and their precedence |
| [docs/run-log.md](docs/run-log.md) | The run log tables and their grants |

The Specification Explorer's requirements are in [docs/requirements.md](docs/requirements.md).
