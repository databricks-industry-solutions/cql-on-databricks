# Runtime UC

`compiler/runtime/uc` is the Databricks wrapper around the runtime functions in `compiler/runtime/udf`. Only the arrays lowering calls these functions. The relational lowering calls none.

| File | What it does |
|---|---|
| `CqlDatabricks.scala` | `CqlDatabricks.init(spark)` registers the `cql_*` functions the arrays lowering calls (`EXEC-UDF-LIBRARY`) on the current session. It calls `CqlRuntimeUdfs.registerAll`. |
| `UcCatalog.scala`, `UcCatalogTool.scala` | Generate the `CREATE FUNCTION` DDL that registers the functions as Unity Catalog Scala functions (`SVC-RUNTIME-UDF-UC`). |

## How a session gets the functions

A session running the default relational lowering needs none of these functions.

- Unity Catalog, the deploy's default: the deploy registers the functions in Unity Catalog, and the client qualifies every emitted call
  against that schema (`SVC-NOTEBOOK-RUNTIME-BIND`). This works on serverless. The notebooks in
  `examples/` use it and have no `%scala` cell.
- Single-user classic cluster: the client registers the functions over py4j.
- Shared classic cluster with no Unity Catalog functions: run one `%scala` cell first. `init` is
  idempotent.

```scala
%scala
com.databricks.cql.platform.CqlDatabricks.init(spark)
```

## Build and test

```bash
./gradlew :compiler:runtime:uc:jar          # the jar
./gradlew :compiler:runtime:uc:test         # CqlDatabricksSpec, UcCatalogSpec
./gradlew -q :compiler:runtime:uc:printUcDdl --args="--catalog <c> --schema <s> --jar <path>"   # the DDL, as JSON
```

`scripts/release/build.sh` writes the release's `runtime/uc-ddl.json` with `printUcDdl`, with placeholders for the catalog,
the schema and the jar. `scripts/deploy/deploy.sh` runs `scripts/deploy/deploy-runtime-artifacts.sh`, which uploads this
jar and the runtime jar to the runtime Volume, then `scripts/deploy/register-uc-udfs.sh`, which fills the template in and
registers the functions (`scripts/deploy/register_uc_udfs.py`). See the [deploy guide](../../../docs/deploy.md).
