# Getting Started

This guide takes CQL on Databricks from nothing to your first results. It installs a sandbox, runs CQL in a notebook, introduces each tool and who it's for, explains the environments every evaluation reads from, and shows how to bring your own data.

## Before You Begin

A sandbox needs a Databricks workspace with Unity Catalog, a serverless SQL warehouse, and a catalog you own or hold `MANAGE` on. It needs no admin rights. A deploy for a whole organization needs more: a workspace admin to run it, an account admin for the first deploy that connects Genie One, and the groups that decide who may use it ([deploy.md](deploy.md#before-you-start-a-shared-deploy)).

## Install a Sandbox

A sandbox is a copy that only you can use. In Databricks, ask Genie Code:

> Install https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions

Genie Code asks for a catalog, a serverless SQL warehouse, and an optional name for the sandbox, and the install takes about 15 minutes. It checks the workspace first and stops on anything that would fail (`DEPLOY-PREFLIGHT`): the catalog must be one you own or hold `MANAGE` on, and no App of the same name may belong to someone else. One workspace holds one deploy, because App names are unique in a workspace.

To install by hand, follow [INSTALL.md](../INSTALL.md), either in a notebook or from a terminal. In a notebook, the `cql-databricks-installer` package makes the same sandbox as you, with no CLI or token: `install()` takes the catalog, the sandbox's name, and the warehouse, `plan=True` prints what it would do and changes nothing, and `uninstall()` removes what it made. From a terminal, `scripts/install.sh` does the same, and its `--plan` option changes nothing.

Every Unity Catalog grant a sandbox makes goes to you, so nobody else gains access. It creates no service principal, so its maintenance Job runs as you. It has no tag policy, no Genie One connection, and no Explorer run log. With a name, every schema it makes is named after it, such as `<sandbox_name>_data`, and so is its environment, `<sandbox_name>-synthetic-population`, so sandboxes from different workspaces can share one catalog. With no name, it uses the plain schema names, and the install stops if one of them already belongs to someone else. To share a sandbox later, set `audience: shared` and the group settings, and deploy again as a workspace admin ([deploy.md](deploy.md)).

## What the Install Gives You

| What | Where |
|---|---|
| The compiler App, which turns CQL into SQL and stores nothing | `cql-databricks-compiler` |
| The Explorer App, which serves the Specification and the welcome tour | `cql-databricks-explorer` |
| The MCP App, which serves the agent's tools | `mcp-cql-databricks` |
| The default environment, with ten example measures and 10,000 synthetic patients | Four schemas in your catalog (see Environments) |
| A base environment for serverless notebooks, with the client installed | "CQL on Databricks" in a notebook's Environment pane |
| The example notebooks | `/Shared/cql_databricks/examples` |
| The agent's skills for Genie Code | Your Genie Code skills folder (a shared deploy also publishes them for Genie One) |

The example measures and their data are described in [examples/README.md](../examples/README.md). Every patient is synthetic.

## Run Your First CQL

Open a serverless notebook and pick the **CQL on Databricks** base environment in its Environment pane. A notebook that picks no environment runs in the default one, with its data, value sets, and libraries.

```python
from cql_databricks.compiler import cql
cql('define "Two": 2 + 2').exec("Two").display()
```

Then run one of the example measures by name. `exec()` returns one DataFrame per define, with one row per patient:

```python
from cql_databricks.compiler import connect

client = connect(spark)
measure = client.cql(library="HypertensionBPControl").with_measurement_period("2026-01-01", "2026-12-31")
results = measure.exec("Denominator", "Numerator")
results["Numerator"].display()
```

The notebooks in `/Shared/cql_databricks/examples` go further, in this order:

| Notebook | What it covers |
|---|---|
| `01_getting_started` | The two ways to run CQL, `%%cql` cells and `cql()`, and how results reach Python and SQL |
| `02_cql_language_tour` | What the language can express, one idea per cell |
| `03_authoring_libraries` | A library and a measure written in cells, then a folder of measures |
| `04_inspection` | Reading a measure without running it: its define graph, ELM, and Spark plan |
| `05_data_and_knowledge_resolution` | Where an evaluation's data, value sets, libraries, and results come from, and how to replace each |
| `06_mapping_your_data` | Mapping a non-FHIR source to FHIR and checking the mapping against plain SQL |
| `07_quality_measurement` | An example measure run by name: per-patient results, the rate, and a follow-up question |
| `08_clinical_research` | A cohort, predictors, and an outcome in CQL, then a model in Python |

## Features

Every tool runs CQL as the signed-in user, under that user's Unity Catalog grants (`SEC-OBO`), and every one reads the same environments.

### Genie One, for Business Users and Quality Leads

Genie One answers questions about measure results through the agent's MCP tools: it finds a definition, reuses a saved result, runs a what-if experiment that saves nothing, and shows the CQL it ran. It always works in the default environment (`AGENT-DEFAULT-ENVIRONMENT`). Genie One needs a shared deploy, because a sandbox doesn't connect it. Once it's connected, each user signs in once (Catalog, External data, Connections, the connection, Sign in) and adds the MCP Service as a connector in Genie One. [agent/README.md](../agent/README.md) lists every tool and what it may read or write.

### The Explorer, for Analysts, Measure Authors, and Clinical Reviewers

The Explorer shows a measure as a readable document: each define with its author's prose, its CQL, and its dependencies, so a clinician can review the logic without reading code. Open the `cql-databricks-explorer` App and go to `/explorer`. A measure opens in the default environment and starts computing on open, on the warehouse you pick, and its Analytics tab shows the rate, the open gaps, and where patients stop. It edits nothing. [explorer/README.md](../explorer/README.md) covers the rest.

### Notebooks and Jobs, for Data Scientists and Engineers

The `cql-databricks` Python client runs CQL from a notebook or a Job and returns DataFrames, which compose with the rest of a pipeline. A notebook declares a library in a `%%cql` cell or names one in `cql(library=...)`. `materialize()` computes the requested defines and their dependencies into Delta tables you own, and reuses results already computed. [The client README](../compiler/client/README.md) covers the API, and [calculation-architecture.md](../compiler/client/docs/calculation-architecture.md) covers kept results.

### Genie Code, for CQL Authors

The install publishes the agent's skills to Genie Code, so Genie Code can write CQL, explain a measure, import measures into a folder, and write a measure's narrative tags. CQL written there runs in a notebook, and the Explorer reads it from the folder.

## Environments

Every evaluation of CQL reads four inputs: data, terminology (value sets), knowledge (libraries and measures), and somewhere to keep its results. An environment supplies all four. It's the Unity Catalog schemas and tables tagged with its name, and each member has a role (`CLIENT-ENVIRONMENT`, `DATA-ENVIRONMENT-LAYOUT`). A person who picks no environment works in the default environment, so nobody is asked to choose a data source.

| Tag | Goes on | Holds |
|---|---|---|
| `cql_databricks_environment` | A catalog or a schema | The environment's name, such as `prod`, `uat`, or `demo`. Everything under it inherits it |
| `cql_databricks_role` | A schema or a table | `data`, `knowledge`, `draft`, or `official`. A table's own role overrides its schema's |
| `cql_databricks_environment_default` | A catalog or a schema in the environment | `true` on the default environment |

| Role | Holds | Who writes it |
|---|---|---|
| `data` | One table or view per FHIR type, named for the type in lower case (`patient`, `condition`) | The implementer |
| `knowledge` | `library`, `measure`, and `valueset` | The deploy for the default environment. Otherwise whoever the implementer grants |
| `official` | Official results, reused by everyone. One schema | Whoever the implementer grants, usually a scheduled Job |
| `draft` | Each user's own results. One schema | Each user, through the Explorer and the agent's tools. Users can't read each other's tables |

The install builds the default environment, `synthetic-population`, as 4 schemas, `data`, `knowledge`, `results` (official), and `draft_results` (draft), with the example measures and synthetic patients (`DEPLOY-DEFAULT-ENVIRONMENT`). It stores the patients once, as normalized tables in a fifth schema, `data_model`, and `data` holds one materialized view per FHIR type that rebuilds each resource nested, one row per resource (`DEPLOY-DATA-MODEL`, [Data Model](data-model.md)). A sandbox with a name prefixes them with it, and every sandbox uses plain tags (`DEPLOY-SANDBOX`). In a shared deploy the role and default tags are governed tags, so only the project's admins can make an object part of an environment, give it a role, or make an environment the default. The name tag is a plain tag, since each organization names its own environments (`DEPLOY-ENVIRONMENT-TAG-POLICIES`).

### Who Uses Which Environment

| Who | Where | Environment |
|---|---|---|
| Business users, quality leads, data scientists | Genie One and the agent's tools | The default, always (`AGENT-DEFAULT-ENVIRONMENT`) |
| The same people | A notebook with `cql()` | The default, unless they name one |
| Analysts and measure authors | The Explorer | The default is preselected. They can pick any environment they can see (`DOC-ENVIRONMENT-PICKER`) |
| Engineers and data scientists | Notebooks and Jobs | Any environment by name, or their own resolvers |

Environments are found as the caller, through Unity Catalog (`CLIENT-ENVIRONMENT-RESOLVER`). A user sees only the members they hold a privilege on. If a user can see two default environments, or none, their evaluations fail with an error that lists the environments found. Some organizations have one environment. Others have formal ones, such as `prod`, `uat`, and `demo`, each a catalog tagged with its name or schemas in shared catalogs, and an admin tags the one most people should use as the default. A notebook picks another environment with `connect(spark, environment="uat")` or `CQL_DATABRICKS_ENVIRONMENT`.

### What an Environment Holds

An object with no role isn't part of the environment, so a table a user creates beside the data is ignored. A table a user creates in the draft schema is a draft result and can't take another role. An environment's members may sit in different catalogs. An environment that breaks a rule, such as two official schemas or one FHIR type found twice, fails when an evaluation uses it, with an error that lists each problem. The Explorer's Open menu describes an environment with its knowledge schema's Unity Catalog comment, so set that comment to say what the environment's measures are for (`DOC-OPEN-SAVE`). The bundle sets the comment on the default environment's knowledge schema, so change that one in `databricks.yml`. [Where State Lives](architecture.md#where-state-lives) gives the layout each role's schema follows, the grants its readers need, and how a link finds a library.

## Bring Your Own Data

A CQL library names the data model it expects (FHIR, for every measure here), so data reaches the engine as tables or views in FHIR shape. Each returns the FHIR resource as one struct column, `resource`, and optionally a patient key and date bounds, and it needs to map only what the measures read. [data-contract.md](data-contract.md) defines the contract, the README's [OMOP example](../README.md#run-cql-over-your-own-data) shows one view, and `06_mapping_your_data` maps a small source and checks the mapping against plain SQL.

### Resolvers

A resolver answers one of an evaluation's four inputs (`CLIENT-RESOLVERS`). The compiler never calls a resolver or reads the catalog. The client asks the resolvers and sends the compiler what they answered (`BIND-CALL-SITE`). `EnvironmentResolver` finds an environment and returns its four resolvers, which is the default path. For other work, the client ships these:

| Role | Resolver | Reads | Runs on |
|---|---|---|---|
| Data | `SchemaDataResolver` | `<schema>.<type>` in any `catalog.schema`. An environment's data schema is one | Warehouse and Spark |
| Data | `TableDataResolver` | A table or view you name per type | Warehouse and Spark |
| Data | `VolumeDataResolver` | A volume folder of `<Type>.ndjson` files or FHIR Bundles | Warehouse and Spark |
| Data | `DataFrameDataResolver` | A DataFrame per type, for developing a mapping. Never kept or reused | Spark only |
| Terminology | `TableTerminologyResolver`, `FolderTerminologyResolver`, `DataFrameTerminologyResolver` | A value-set table, a folder of FHIR `ValueSet` files, or a DataFrame | |
| Knowledge | `TableKnowledgeResolver`, `FolderKnowledgeResolver`, `CellsKnowledgeResolver` | Library tables, a folder of `.cql` files, or `%%cql` cells | |

`Overlay` layers resolvers, so one part can be replaced while the rest stays. For example, DataFrames for the one type being mapped, over the default environment's views for the others (`CLIENT-RESOLVER-OVERLAY`). Pass resolvers to `connect()`, or set them for a notebook's `%%cql` cells with `use_resolvers()` (`CLIENT-SESSION-RESOLVERS`). The [client README](../compiler/client/README.md#your-own-data-value-sets-and-libraries) shows each one. To bring measures that aren't in an environment, import them into a folder of your own and read it with the folder resolvers ([Importing Measures](../compiler/client/src/cql_databricks/data_bindings/README.md#importing-measures)).

### Compute

| Compute | Who uses it | Notes |
|---|---|---|
| SQL warehouse | The Explorer, the agent's tools, notebooks that choose it | The fast path. Reads tables, views, and volumes |
| Spark (serverless or a cluster) | Notebooks, Jobs, and pipelines | Also reads DataFrames |

Both run the same compiled SQL.

### Share Your Data With Others

Custom resolvers work from notebooks and Jobs only. The Explorer, Genie One, and the agent's tools see environments, not schemas. To give people who don't write code data you prepared, make it an environment: tag its schemas with a name and a role, and grant the team `SELECT` on them. The team then uses it from the Explorer and from notebooks, like any other environment. [deploy.md](deploy.md#content) covers the content an environment needs.

## Next Steps

- **Deploy for an Organization:** [deploy.md](deploy.md) covers the settings, the grants, connecting Genie One, redeploying, and uninstalling.
- **Use the Client in Depth:** [compiler/client/README.md](../compiler/client/README.md) and [calculation-architecture.md](../compiler/client/docs/calculation-architecture.md).
- **Understand the Compiler:** [compiler/README.md](../compiler/README.md) and [Compiler Design](../compiler/docs/design.md).
- **Contribute:** [CONTRIBUTING.md](../CONTRIBUTING.md) sets up a working copy and lists the rules every change follows.
