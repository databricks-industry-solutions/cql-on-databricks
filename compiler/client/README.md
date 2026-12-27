# cql-databricks

The `cql-databricks` package runs CQL from a notebook or Job. It compiles the CQL through the Compiler Service App and returns lazy Spark DataFrames. The SQL runs on your cluster or SQL warehouse, as you, and results go where you put them.

It needs Python 3.10 or later and the bundle deployed (see the [deploy guide](../../docs/deploy.md)).

## Install

On serverless, select the **CQL on Databricks** base environment in a notebook's Environment pane. The deploy builds it with the client in it (`DEPLOY-BASE-ENVIRONMENT`). On other compute, install the wheel the deploy put in the runtime Volume:

```python
%pip install /Volumes/<catalog>/runtime/artifacts/wheels/cql_databricks-*.whl
```

## Run CQL

`cql()` returns a lazy query, and `exec()` runs it. `exec()` is the only terminal. `exec("X")` returns one DataFrame, and `exec()` or `exec("X", "Y")` returns a dict of define name to DataFrame.

```python
from cql_databricks.compiler import cql

cql('define "Two": 2 + 2').exec("Two").display()
```

In a notebook this needs no settings. The client finds the compiler App, signs in as you, and runs in the default environment (see [Environments](#environments)). `describe()` returns a library's defines, their shapes and their dependencies.

To run a library from a folder of `.cql` files, mount the folder with `connect()`:

```python
from cql_databricks.compiler import connect

client = connect(spark, library_path="/Workspace/Users/me/measure-content/input/cql")
result = client.cql(library="HypertensionBPControl").with_measurement_period("2026-01-01", "2026-12-31").exec("Initial Population")
```

An earlier `library_path` root wins over a later one. Each root is scanned in the layouts `flat`, `ig`, `fhir-library`, `nested` and `tree`, and `library_layout()` picks them. A custom `LibraryProvider` can replace the folder source (`BUILD-LIBRARY-PROVIDER`).

A library's `exec()` reads kept results where they match, yours first and then the environment's official ones (`CLIENT-QUERY-REUSE`). It computes only the defines with no kept result, and it writes nothing. A kept result is as fresh as when it was computed. Pass `recompute=True` to `connect()` or `cql()`, or call `.with_recompute()`, to compute from the data as it is now. CQL with no `library` header, and data from a DataFrame, is always computed.

## The Session Library

CQL with no `library` header joins one library per Spark session (`SVC-NOTEBOOK-SESSION-SCOPE`), whether it comes from a `%%cql` cell or a `cql("...")` string. A later fragment sees earlier defines by name, and redeclaring a name replaces it.

```python
cql('define "Two": 2').exec("Two")
cql('define "Four": "Two" * 2').exec("Four")   # sees Two
cql('define "Two": 3').exec("Two")             # replaces Two; Four is now 6
```

- **Running:** `exec()` with no targets runs only the new fragment's defines. `cql().exec("Four")` runs what `%%cql` cells declared.
- **Cells:** A `%%cql` cell declares and never runs (`SVC-NOTEBOOK-CQL-MAGIC`). An error shows in that cell.
- **Failure:** A fragment joins only if the whole library still compiles. Otherwise it fails, and the session library stays as it was.
- **Context:** Once any fragment declares `context Patient`, every define in the session library runs per patient.
- **Reset:** `reset(spark)` clears the session library, its cells and the client's temporary views, and returns the session's resolvers to the environment's (`CLIENT-SESSION-RESET`).

## Environments

Every run is in one environment (`CLIENT-ENVIRONMENT`). The deploy sets the default one, and `connect(spark, environment="...")` or `CQL_DATABRICKS_ENVIRONMENT` picks another. The client finds environments from the catalog, schema and table tags, as you, so you see only what you can read. [Environments](../../docs/getting-started.md#environments) explains environments, their roles and their tags. Two defaults, no default, or an environment whose tags break a rule each fail and name what was found (`CLIENT-ENVIRONMENT-RESOLVER`).

## Your Own Data, Value Sets, and Libraries

Each role can be replaced for one client (`CLIENT-RESOLVERS`) by passing a resolver to `connect()`, such as `TableDataResolver`, `FolderTerminologyResolver` or `CellsKnowledgeResolver`. Other shipped resolvers cover volumes, DataFrames and schemas.

```python
from cql_databricks.compiler import use_resolvers
from cql_databricks.resolvers import FolderTerminologyResolver, VolumeDataResolver

use_resolvers(data=VolumeDataResolver("/Volumes/acme/dev/tests/fhir"),
              terminology=FolderTerminologyResolver("/Volumes/acme/dev/tests/valuesets"))
```

`use_resolvers()` sets the resolvers that `%%cql` cells and `cql()` calls use in this notebook (`CLIENT-SESSION-RESOLVERS`).

- **Lifetime:** `use_resolvers()` lasts only for the Python process, so restarting Python drops it. A role you don't pass is the environment's. A call sets every role, so `use_resolvers()` with no arguments returns to the environment. A client from `connect()` is not affected.
- **Overlay:** `Overlay(dev, base)` serves each type, value set or library from `dev` when it has it, and from `base` otherwise (`CLIENT-RESOLVER-OVERLAY`).
- **DataFrames:** A DataFrame resolver is never reused or kept, and a SQL warehouse can't read it.
- **Call Sites:** A resolver that binds per call site costs a second compiler call (`BIND-CALL-SITE`).

## Publish Data and the FHIR Model

`publish_data_source()` plans an environment's data views over your tables (`BIND-PUBLISH`). It writes nothing until `plan.run()`, and `plan.run()` refuses on any ERROR. `client.resource_schema("Observation")` returns the `resource` struct the compiler expects for a FHIR type, as `.struct` (a PySpark `StructType`) or `.ddl` (`CLIENT-RESOURCE-SCHEMA`).

## Durable Results and Scoring

`exec()` reads kept results but writes none. `materialize()` writes each define to a Delta table you own, and reuses a table when the define computes the same thing (`RUN-CLIENT-DURABLE`). [Durable calculations](docs/calculation-architecture.md) covers its stores, its reuse rules, inline runs on a SQL warehouse, and scoring.

## The Explicit Client

The package has two layers. The core reaches the compiler over plain HTTP with standard OAuth, and it imports no platform SDK. The Databricks layer adds App discovery, ambient sign-in and the environment. `cql()` picks the layer. Given `client=` or `endpoint=`, it uses the core and runs no discovery.

Ambient sign-in exchanges the notebook's or Job's token for one scoped to the compiler App. In a Job, that exchange sometimes fails with `invalid_grant` for a minute or two and then succeeds. The Databricks layer therefore retries that error for up to 3 minutes, logging a warning for each retry (`SVC-EXCHANGE-RETRY`). Other errors fail at once.

For local development and tests, build the core client against a named endpoint:

```python
from cql_databricks.compiler import CqlClient

client = (CqlClient.builder()
          .endpoint("http://localhost:8080").auth_bearer(token)
          .library_source("cql/").spark(spark).data_binder(binder).build())
```

Without a `ResolverBinder` (`binder`), only CQL that retrieves nothing compiles (`BIND-CALL-SITE`).

## Compatibility

- Published names keep their meaning. New behaviour gets a new name.
- Public dataclasses are keyword-only.
- Nothing is removed within a major version.
- The emitted SQL is internal. The public surface is the API, `describe()` and the DataFrames.

## Install for Development

```bash
pip install -e compiler/client                 # the client
pip install -e 'compiler/client[spark]'        # + pyspark, for local Spark
```

`pyspark` comes from either the `spark` extra or `databricks-connect`. Don't install both.

## Tests

```bash
./gradlew clientTest
```

`clientTest` runs `unittest` in the root venv that `scripts/setup.sh` creates, and it fails if the venv is missing. The tests need no workspace. `tests/` covers the core, `tests/data_bindings/` covers the bindings, and `tests/databricks_client/` covers the Databricks layer with fakes.
