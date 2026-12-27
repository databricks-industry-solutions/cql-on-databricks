# Runtime UC

`compiler/runtime/uc` is the Databricks wrapper around the runtime functions in `compiler/runtime/udf`. Only the arrays lowering calls these functions. The relational lowering calls none.

| File | What It Does |
|---|---|
| `CqlDatabricks.scala` | `CqlDatabricks.init(spark)` registers the `cql_*` functions that the arrays lowering calls (`EXEC-UDF-LIBRARY`) on the current session. It calls `CqlRuntimeUdfs.registerAll`. |
| `UcCatalog.scala`, `UcCatalogTool.scala` | Generate the `CREATE FUNCTION` DDL that registers the functions as Unity Catalog Scala functions (`SVC-RUNTIME-UDF-UC`). |

## How a Session Gets the Functions

A session that runs the default relational lowering needs none of these functions.

- **Unity Catalog:** The deploy's default. The deploy registers the functions in Unity Catalog, and the client qualifies every emitted call against that schema (`SVC-NOTEBOOK-RUNTIME-BIND`). This works on serverless compute. The notebooks in `examples/` use it and have no `%scala` cell.
- **Single-user classic cluster:** The client registers the functions over py4j.
- **Shared classic cluster with no Unity Catalog functions:** Run one `%scala` cell first. `init` is idempotent.

```scala
%scala
com.databricks.cql.platform.CqlDatabricks.init(spark)
```

## Build and Test

```bash
./gradlew :compiler:runtime:uc:jar          # the jar
./gradlew :compiler:runtime:uc:test         # CqlDatabricksSpec, UcCatalogSpec
./gradlew -q :compiler:runtime:uc:printUcDdl --args="--catalog <c> --schema <s> --jar <path>"   # the DDL, as JSON
```

`scripts/release/build.sh` writes the release's `runtime/uc-ddl.json` with `printUcDdl`, using placeholders for the catalog, the schema, and the jar. `scripts/deploy/deploy.sh` runs `scripts/deploy/deploy-runtime-artifacts.sh`, which uploads this jar and the runtime jar to the runtime Volume. It then runs `scripts/deploy/register-uc-udfs.sh`, which fills in the template and registers the functions through `scripts/deploy/register_uc_udfs.py`. See the [deploy guide](../../../docs/deploy.md).
