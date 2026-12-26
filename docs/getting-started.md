# Getting started

Pick the path that fits you. Each one is short and ends in links. For the model behind them (environments,
resolvers, the data contract and results), read [concepts.md](concepts.md).

| You are | You want to | Path |
|---|---|---|
| A business user, quality lead or data scientist | Ask questions and run CQL with no setup | [Use the default environment](#use-the-default-environment) |
| Anyone in an organization with PROD, UAT or DEMO | Work in a named environment | [Work in a named environment](#work-in-a-named-environment) |
| A data engineer or data scientist | Bring your own data, or prepare data for others | [Bring your own data](#bring-your-own-data) |
| An administrator | Deploy the product | [Deploy](#deploy) |
| A contributor | Build and test the code | [Develop locally](#develop-locally) |

Every path assumes the product is deployed in your workspace. If it isn't, start with [Deploy](#deploy).

## Use the default environment

You don't choose a data source. Everything runs in the default environment: its data, value sets and libraries
(`CLIENT-ENVIRONMENT`). On a fresh deploy that is the example measures over 10,000 synthetic patients. Your
administrator may have made another catalog, such as production, the default.

**In a notebook.** On serverless, pick the **CQL on Databricks** base environment in the notebook's Environment
pane. The client is in it, so there is nothing to install.

```python
from cql_databricks.compiler import cql

cql('define "Two": 2 + 2').exec("Two").display()

# An example measure from the environment's libraries
(cql(library="HypertensionBPControl")
   .with_measurement_period("2026-01-01", "2026-12-31")
   .exec("Numerator")
   .display())
```

Then open `00_start_here` under `/Shared/cql_databricks/examples`. It links to every example notebook, in reading
order:

| Notebook | Covers |
|---|---|
| `01_getting_started` | The two ways to run CQL, `%%cql` cells and `cql()`, and how results reach Python and SQL |
| `02_cql_language_tour` | What the language can express, one idea per cell |
| `03_authoring_libraries` | A library and a measure written in cells, then a folder of measures |
| `04_inspection` | Reading a measure without running it: its define graph, ELM and Spark plan |
| `05_data_and_knowledge_resolution` | Where a run's data, value sets, libraries and results come from, and how to replace each |
| `06_mapping_your_data` | Mapping a non-FHIR source to FHIR and checking the mapping against plain SQL |
| `07_quality_measurement` | An example measure run by name: per-patient results, the rate, a follow-up question |
| `08_clinical_research` | A cohort, predictors and outcome in CQL, then a model in Python |
| `09_sql_on_fhir_views` | A measure over tables made by SQL on FHIR ViewDefinitions, and the check before each run |
| `10_omop_from_sql_on_fhir` | The example patients in OMOP CDM tables, read back into FHIR, and a measure proven to give the FHIR answer |

**In Genie One.** Sign in once to the CQL on Databricks connection (Catalog, External data, Connections), then add
the MCP Service as a connector in Genie One ([deploy guide](deploy.md#the-agent-in-genie-one)). Ask a population
question. The tools find the definition, reuse a saved result if one exists, and show you the CQL they ran
([agent](../agent/README.md)).

**In the Specification Explorer.** Open the UI App and choose the Specification Explorer. The default environment is preselected. Open a measure to read it as
a document, run it, and trace a count down to one patient ([Specification Explorer](../explorer/README.md)).

## Work in a named environment

Some organizations keep formal environments, each a catalog: for example `prod`, `uat` and `demo`. You see only the
ones your grants let you see.

- **Specification Explorer:** pick the environment in the picker. Runs and results use it, and the Genie panel tells Genie One about it
  (`DOC-ENVIRONMENT-PICKER`).
- **Notebook or Job:** name it, or set `CQL_DATABRICKS_ENVIRONMENT`.

  ```python
  from cql_databricks.compiler import connect

  client = connect(spark, environment="uat")
  ```

- **Genie One:** always the default environment today (`AGENT-DEFAULT-ENVIRONMENT`). Naming an environment per
  call is planned.

## Bring your own data

CQL reads FHIR. Your data reaches it as tables or views that return each resource as a `resource` struct in FHIR
R4 shape, holding only the fields your measures read ([concepts.md](concepts.md#the-data-contract)). If a measure
reads a path your view leaves out, the compile fails and names it.

1. **Develop the mapping in a notebook.** Write a view per FHIR type over your tables and run CQL over it with your
   own resolvers. [06_mapping_your_data](../examples/06_mapping_your_data.ipynb) does this with DataFrames and
   checks the answers against plain SQL over the source.

   ```python
   from cql_databricks.compiler import use_resolvers
   from cql_databricks.resolvers import DataFrameDataResolver, TableDataResolver

   # While developing, on Spark: DataFrames, never kept
   use_resolvers(data=DataFrameDataResolver({"Patient": patients_df, "Encounter": encounters_df}))

   # Once the views are in Unity Catalog: tables or views by name, on a warehouse too
   use_resolvers(data=TableDataResolver({"Patient": "acme.fhir.patient", "Encounter": "acme.fhir.encounter"}))
   ```

   Tables made by SQL on FHIR ViewDefinitions need no mapping back to FHIR. Bind the ViewDefinitions and their
   tables as they are ([view-definitions.md](../compiler/client/docs/view-definitions.md)).
   [09_sql_on_fhir_views](../examples/09_sql_on_fhir_views.ipynb) shows it on the example patients.

2. **Make it an environment for other people.** The Specification Explorer and Genie One see environments only. Create a catalog
   with the standard schemas, put one view per type in its `data` schema, and load its `knowledge`. If your tables
   already hold one FHIR type each, `publish_data_source()` writes the views
   ([client README](../compiler/client/README.md#publish-data-into-an-environment)). A project admin sets the
   environment tags, and you grant the people who will use it ([deploy guide](deploy.md#content)).

3. **Keep official results, if you want them.** A Job you schedule can write the environment's `results`, which
   everyone then reuses (`RUN-CLIENT-PUBLISHED`). The repository ships no such Job.

Every resolver, and how to layer them, is in the [client README](../compiler/client/README.md#your-own-data-value-sets-and-libraries)
and [concepts.md](concepts.md#resolvers).

## Deploy

**On your own, to try it.** In Databricks, ask Genie Code: "Install
https://github.com/databricks-industry-solutions/cql-on-databricks by following the INSTALL.md instructions". It runs the notebook installer
(`DEPLOY-WORKSPACE-INSTALLER`) and asks you for a catalog, a name for your sandbox and a serverless SQL warehouse. Or,
from a terminal, one command, with no admin rights
and no groups (`DEPLOY-INSTALLER`, `DEPLOY-SANDBOX`):

```bash
databricks auth login --host <workspace-url> --profile <name>   # once
scripts/install.sh
```

It asks for your CLI profile, a catalog you own, a name for your sandbox and a serverless SQL warehouse, checks the
workspace, and deploys a sandbox, a copy only you can use. It ends by running an example measure and printing the link to the welcome tour.
An agent runs `scripts/install.sh --yes --json` and asks you for any answer it lists as missing. If the workspace
needs an admin first, the check says what to ask for.

**For your organization.** A workspace admin fills `databricks.local.yml` from the template, groups included, and
deploys for everyone:

```bash
scripts/setup.sh
cp databricks.local.yml.example databricks.local.yml   # your workspace, catalog, SQL warehouse and groups
scripts/deploy/deploy.sh -t default
```

The [deploy guide](deploy.md) lists what each deploy needs, every setting, and how to uninstall.

## Develop locally

Work in a git worktree on a branch off `main`, one worktree per task, and leave the main checkout on `main`.
Several tasks can then run at once without sharing a working tree. Create each worktree in
`cql-on-databricks-worktrees`, the folder beside the main checkout that some agent tools also use for theirs.
An editor opened on the main checkout and that folder then shows every worktree.

```bash
git fetch origin
git worktree add --no-track -b feature/<task> ../cql-on-databricks-worktrees/<task> origin/main
cp databricks.local.yml .env ../cql-on-databricks-worktrees/<task>/   # gitignored, so a new worktree has neither
cd ../cql-on-databricks-worktrees/<task>
```

`--no-track` leaves the branch with no upstream, so it never tracks `main`. Push it with
`git push -u origin feature/<task>`. Copy `.env` only if the main checkout has one. Remove the worktree with `git worktree remove` when its branch is merged.

In each worktree:

```bash
scripts/setup.sh        # Python venv and npm packages
scripts/test.sh         # fast offline tests
./gradlew checkAll      # JVM build, tests and the conformance suite
```

The compiler's own build and test guide is [compiler/docs/getting-started.md](../compiler/docs/getting-started.md).
Read [coding-standards.md](coding-standards.md) before writing code.
