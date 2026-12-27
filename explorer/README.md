# Specification Explorer

The Specification Explorer is a UI for reading and running a measure. The [UI App](../ui/README.md) serves it at `/explorer`. It shows a measure as a Specification document built from its ELM, with prose from the measure's narrative tags, and an Analytics tab that counts the population through the measure. The figures come from the runs.

## Read-Only

The Explorer opens a library from an environment's knowledge or a workspace folder, as you, and edits nothing. CQL is written elsewhere, in Genie Code or a notebook (`APP-READ-ONLY`). The Explorer computes nothing itself. It calls the Python client like any other caller.

## Refresh and Run on Open

A measure opens in the default environment in Automatic, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). Refresh runs it through the client's durable calculations, as you, on the warehouse you picked. Results go to the environment's draft schema, where only you can read them (`RUN-CLIENT-DRAFT-RESULTS`). Each run is logged for operators ([run log](docs/run-log.md)).

## URL Grammar

The URL sets the view and every selection in the table below. Whoever opens a link runs it as themselves (`APP-EXPLORER-URL`).

| Parameter | Opens |
|---|---|
| `env` | The environment. The default one when absent |
| `at` | A location |
| `open` | A library, as `Name@version`, or `Name` for its newest version |
| `crit` | A define |

For example, `/explorer/define?env=uat&open=DiabetesHighOrMissingA1c&crit=Numerator`. [Screens](docs/screens.md#links) lists every parameter.

## Run It Locally

Follow [Run It Locally](../ui/README.md#run-it-locally) in the UI App's README. It starts the UI App with the Specification Explorer in it.

## Build and Test

From the repository root:

```bash
npm run typecheck -w @cql-databricks/explorer
npm run test -w @cql-databricks/explorer      # vitest
```

The server tests run with pytest from `explorer/server` in the root venv. `scripts/test.sh` runs both, and the UI App's shell builds the Explorer with every other UI (`npm run ui:build`).

## Docs

| File | What it covers |
|---|---|
| [docs/screens.md](docs/screens.md) | The screen: top bar, panes, Open page, CQL source, Genie panel, links |
| [docs/specification.md](docs/specification.md) | The Specification document and its figures |
| [docs/analytics.md](docs/analytics.md) | The Analytics tab |
| [docs/narrative-tags.md](docs/narrative-tags.md) | The CQL tags behind the Specification's prose |
| [docs/run-log.md](docs/run-log.md) | The run log tables and their grants |
| [docs/design-system.md](docs/design-system.md) | Tokens and component rules. Read before changing the UI |

The Specification Explorer's requirements are in [docs/requirements.md](docs/requirements.md).
