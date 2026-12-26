# Documentation

## Start here

| File | What it covers |
|---|---|
| [getting-started.md](getting-started.md) | A path for each kind of user: the default environment, named environments, your own data, deploying, developing |
| [concepts.md](concepts.md) | Environments, resolvers, the data contract and results: how a run finds its inputs and keeps its outputs |
| [usage-scenarios.md](usage-scenarios.md) | What people use it for, with what works today and what is planned |

## Features

Each feature's docs sit next to its code. Start with the feature you need.

| Feature | What it covers |
|---|---|
| [compiler/](../compiler/README.md) | CQL to Spark: semantics, IR, execution, the binding contract, conformance |
| [compiler/client/](../compiler/client/README.md) | Using the `cql-databricks` Python client in notebooks and Jobs |
| [Data Bindings](../compiler/client/src/cql_databricks/data_bindings/README.md) | Reading an environment's libraries, measures and value sets, and importing measures |
| [Durable calculations](../compiler/client/docs/calculation-architecture.md) | How the client's durable calculations store, tag and reuse results; [data sources](../compiler/client/docs/data-sources.md) |
| [SQL on FHIR views](../compiler/client/docs/view-definitions.md) | Running CQL over tables made by SQL on FHIR ViewDefinitions: what is accepted, the loss labels, refusals and declarations |
| [ui/](../ui/README.md) | The UI App, which serves every UI |
| [explorer/](../explorer/README.md) | The Specification Explorer, a UI for reading and running a measure |
| [welcome/](../welcome/README.md) | The welcome tour, the UI App's intro |
| [agent/](../agent/README.md) | MCP tools and skills |
| [common/](../common/README.md) | The shared server library |
| [examples/](../examples/README.md) | Example notebooks |

## Across features

| File | What it covers |
|---|---|
| [benchmarks.md](benchmarks.md) | Measured run time, cost and correctness of published measures at about a million patients |
| [deploy.md](deploy.md) | Deploying with the Asset Bundle, grants, local runs, making a release |
| [structure.md](structure.md) | How the repository is organized, and naming |
| [systems.md](systems.md) | What each feature owns and the dependency rules |
| [coding-standards.md](coding-standards.md) | Code conventions. Read before writing code |
| [pr-checks.md](pr-checks.md) | The checks every pull request must pass, including customer compatibility |
| [requirements.md](requirements.md) | Requirements that span features, and where each feature's registry is |
| [decisions/](decisions/README.md) | An index of decision IDs cited in code |

## Conventions

- File names are kebab-case. Only `README.md`, `LICENSE.md`, `NOTICE.md` and similar are upper case.
- Every ID is a descriptive mnemonic, `<TYPE>-<SLUG>`, never a number (`PROC-DESCRIPTIVE-ID`). Order goes
  in an "after" column, never in the name.
- A requirement that stops being true is deleted from its registry, in the same change that removes every
  citation of it (`PROC-CURRENT-DEFINITION`).
- `DEC-<SLUG>` is a decision. A settled one amends a requirement and is listed in
  [decisions/](decisions/README.md).
