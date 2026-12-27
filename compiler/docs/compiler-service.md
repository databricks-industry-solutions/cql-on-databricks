# Compiler Service

The compiler runs as an HTTP service, separate from any UI. It is stateless, holds no data, and compiles but never runs SQL.

## Hosts

| Host | Code | Use |
|---|---|---|
| The Compiler Service App | `compiler/server` (`CompilerServiceApp`) | The deployed service on Databricks, with bearer-token auth (`SVC-DEPLOY-BUNDLE`, `SVC-API-HOST`) |
| The local compile host | `compiler/service` (`OssCompileHostMain`) | Local development and tests only. A JDK `HttpServer` with no auth, bound to `127.0.0.1`. It has no terminology, so it rejects value-set membership |

Run the local host with `./gradlew :compiler:service:runCompileHost -Dcqldatabricks.hostPort=<port>`.

The App starts from `compiler/server/deploy/bootstrap.py`. Its Java runtime is the `jdk4py` package, it reads the three jars too large for App source from the runtime Volume, and then it starts the JVM. Both hosts call the same `CompileService`.

## Endpoints

Paths are lowercase kebab-case (`BUILD-URL-KEBAB`).

| Endpoint | Request | Response | Hosts |
|---|---|---|---|
| `POST /compile-sql` | `{elm or cql, knowledge?, target? or targets?, boundaries?, context?, overrides?, parameters?, data?, terminology?, …}` | `{statements: [{name, kind, sql}], target, defines, shapes}` (`EMIT-SQL-EXECUTE`) | Both |
| `POST /compile-pipeline` | The same, plus `durable?` | `{compilerVersion, batchProtocol, datasets: [...]}`, and `engineVersion` from the App (see [pipeline plans](#pipeline-plans)) | Both |
| `POST /describe` | `{elm or cql, knowledge?, context?, …}` | The `LibraryGraph`: defines, dependencies, boundaries, versions, and every retrieved resource type (`EMIT-DESCRIBE-RETRIEVE-TYPES`) | Both |
| `GET /capabilities` | | The compiler version. The App adds its name, protocol, engine version, and methods | Both |
| `GET /health` | | `{status: "ok"}` | Both |
| `POST /merge-cql` | `{fragments: [cql, ...]}`, header-less, in order | `{cql, defines}`: one library, with the latest declaration of each name winning, and the defines of the last fragment (`SVC-NOTEBOOK-SESSION-SCOPE`) | Both |
| `POST /translate` | `{cql, includes?}` | `{elm, diagnostics, ok}` | App |
| `POST /resource-schema` | `{types: [...]}` or `{}` | The mount DDL for each type and the same struct as Spark's JSON schema (`CLIENT-RESOURCE-SCHEMA`), or the list of modeled resource types (`SVC-RESOURCE-SCHEMA`) | App |

The caller resolves the CQL include closure and sends it in `knowledge` (`BUILD-COMPILE-LINK`). The service links what it is given and does no library lookup. `LibraryLinker` flattens the root and its dependencies into one library, and it drops what no root needs. A missing dependency fails the compile.

A retired request key is refused with a 400 that names it: `sources`, `dataSource`, `libraries` (`BIND-CALL-SITE`), and `runtime`. A retired override key is refused the same way, an unknown override key is ignored, and a known override whose value does not parse is refused with a 400 that names the key and the value (`SVC-PROTOCOL`, `CORE-NO-SILENT-MISLOWER`). [configuration.md](configuration.md) lists the override keys, live and retired. The App checks its own settings at start, and a `PORT` or `CQL_COMPILER_THREADS` that is not an integer stops it.

`data` and `terminology` bind each retrieve and value-set call site ([data-contract.md](data-contract.md)). The Python client builds the request in `CompileRequest.to_json` (`compiler/client/src/cql_databricks/compiler/providers.py`).

## Properties

- **Stateless:** No session, no workspace, no catalog query, and no SQL execution. Schema comes from the static FHIR model (`SVC-STATELESS`).
- **Deterministic:** The same request gives the same output (`CORE-DETERMINISM`).
- **Cached:** The App keeps an in-process LRU of successful `/compile-sql` and `/compile-pipeline` responses, at most 128 entries and 64 MiB. The key is the compiler version, the operation, and the request body with its object keys sorted (`SVC-COMPILE-CACHE`).

A compile response depends on the bound relations and their shapes but never on their rows, so a client can reuse it across runs.

## Pipeline Plans

`/compile-pipeline` compiles a measure into a `PipelinePlan`, one SQL recipe per materialized define. The caller builds and runs its own dataset graph from the plan. The compiler describes the plan and never runs it (`BUILD-COMPILE-SERVICE`, `PIPE-RUNTIME-COMPILE`). In this repository, the caller is the client's `cql_databricks.result` package, which runs each recipe on a SQL warehouse or a cluster.

A caller works in four steps:

1. Describe once with `/describe`, which returns the `LibraryGraph`.
2. Compile once with `/compile-pipeline`, which returns the plan.
3. Check the compiler version in the response against the version the caller expects (`CORE-DETERMINISM`).
4. Build one dataset per recipe, wired by `recipe.reads`.

`CompileService.compilePipeline` lowers the measure once and cuts the define graph at each materialized define (`CompileService.cutPlan`). A reference to a materialized sibling becomes a read of that sibling's published dataset, which the recipe records in `reads`. The results match the fully inlined script (`PIPE-SQL-DAG-REUSE`).

Each recipe (`DatasetRecipe`, and its Python twin in `providers.py`) has these fields:

| Field | Meaning |
|---|---|
| `name` | The published dataset name |
| `target` | The define that the recipe computes |
| `reads` | The published siblings that it reads, sorted (`PIPE-READS-SORTED`) |
| `statements` | The DDL script for the interactive path, with a temporary view and a temporary table or table per barrier |
| `query` | The same logic as one `WITH … SELECT * FROM <target>`, with no DDL, for a declarative orchestrator |
| `library`, `libraryVersion`, `define` | The ELM coordinates, with the define's raw name |
| `sqlFile` | A deploy-ready `CREATE OR REFRESH MATERIALIZED VIEW` (or `VIEW`) statement (`PIPE-EMIT-SQL`) |
| `kind`, `valueColumn` | The row shape (`scalar`, `relation`, or `cut`) and its payload column |
| `durable` | The durable identity, when the request asks for it (see [durable identity](#durable-identity)) |

The row shape travels with the recipe, so a reader never probes the schema (`ARCH-NO-RUNTIME-SCHEMA`). A scalar publishes `(__subject_id, __val)`, and a relation publishes `(__subject_id, __ordinal, __val)` (`EMIT-SQL-VALUE-COLUMN`).

Each cut on the pipeline is a recipe of its own, of kind `cut`, so it is stored before its readers run (`EMIT-SQL-CUT-RECIPE`). Folded into its reader's `WITH` query, a cut would do nothing, because Spark inlines a common table expression.

### Dataset Names

`SqlNames.datasetName` builds the published name as `{library}_{version}[_{paramHash}]__{define}`, all lowercase and sanitized. `paramHash` is the first 8 hex digits of a SHA-256 over the parameters, so the same measure with different parameters publishes different datasets.

The define's emitted SQL, its recipe name, and whether it is materialized are the same whichever library is the root. So a library that includes another reuses the included library's stored results (`EMIT-ROOT-INDEPENDENT`). No root library name appears in the SQL, because measure selection is the data-source binding, and no retrieve request field names a library. The pipeline compile names the root's own defines by their owning library, as `LibraryLinker.ownerQualified` does. So every object and alias is `<library>_<define>`, and each recipe is named `<owner>_<owner version>__<define>`, with that owner as its origin. Parameter claims use each define's own library's parameter names (`ParameterScope`). An included library's parameter takes the root's value when the root declares the same name, and its own default otherwise (HL7 CQL Library, Parameters). `IncludedReuseSpec` checks this rule.

### String Literals

Spark reads backslash escapes inside a SQL string literal, and it reads `'it''s'` as two adjacent literals, `'it'` and `'s'`, which join into `its`. So a string goes into SQL as one literal, with each backslash written `\\` and each quote written `\'` (`SqlExpr.quote` in the compiler, `relation.literal` in the client, `EMIT-SQL-LITERAL`). A CQL string arrives unescaped from the translator, so `'kg\'m'` in CQL is the four characters `kg'm`, and it reaches SQL as `'kg\'m'`. The fixture `QuotedLiteral` covers each CQL escape, and a code, a display, a parameter, and a tuple element name.

### Durable Identity

With `durable: true`, each recipe has a `durable` object with five fields: `format` (`cql-result-identity-v1`), `fingerprint`, `reusable`, `parameters`, and `valueSets` (`service/DurablePlan.scala`, `PIPE-DURABLE-IDENTITY`).

- **Fingerprint:** The fingerprint is a SHA-256 over the format, the recipe's query, the typed values of the parameters in the define's dependency closure, the `[read, fingerprint]` pairs of its upstream recipes, the identities of the bound data and terminology resolvers, and the shape of each retrieved type.
- **Excluded Inputs:** The destination, the caller, and the compiler version are not part of it (`DEC-RESULT-IDENTITY`).
- **Bindings:** A durable compile that retrieves data needs a `data` binding for each retrieve call site, and each bound relation needs an identity (`BIND-CALL-SITE`, `CLIENT-RESOLVER-IDENTITY`). A retrieve that the request does not bind fails and names its site, because the result would have no source address.
- **Reusable:** `reusable` is false for a define that uses `Now`, `Today`, `TimeOfDay`, or `Random`, and for every define that reads one.

`valueSets` lists every value set that the recipe's define, or a define it reads, uses. The client completes each fingerprint with the digests of those value sets' codes, upstream recipes first, because the compiler reads no catalog (`PIPE-DURABLE-IDENTITY`). A view that changes its shape gives a new fingerprint, and one that keeps its shape and changes its rows keeps it (`DATA-MODEL-SUBSET`).

The client reads each sibling through an outer common table expression over its current Delta table, and it embeds the compiler query unchanged. No compiler SQL is parsed or rewritten.

## Session Requirements

The client's `exec()` runs the compiled statements only on a session with ANSI mode on (`EMIT-SQL-ANSI-MODE`). It reads `spark.sql.ansi.enabled` before the first statement, and it refuses with an error that names the setting when the value is not `true`. Without ANSI mode, Spark turns an integer overflow or a failed cast into a wrong value with no error. Spark 4 and Databricks turn ANSI mode on by default. A pipeline's recipes run on the pipeline's own session, which the client does not check.

## Clients

The Python client reaches the service through a `CompileProvider`, and `RemoteProvider` is the one that speaks HTTP. The client picks the endpoint from explicit arguments, Spark conf, or the environment, or it discovers the App in a notebook. See the [client README](../client/README.md) and [calculation-architecture.md](../client/docs/calculation-architecture.md).

The client and the service tolerate added and omitted optional fields in both directions. The Python surface is append-only (`BUILD-CLIENT-COMPAT`). A compile result without the per-define shapes that the client reads (`EMIT-SQL-VALUE-COLUMN`) is refused, and the error names the upgrade. The App and the client are upgraded together.

## Notebook Authoring

A notebook declares CQL in `%%cql` cells and in `cql("...")` strings. CQL with no `library` header joins one library per Spark session, and the client merges the fragments with `/merge-cql` (`SVC-NOTEBOOK-SESSION-SCOPE`). The [client README](../client/README.md#the-session-library) describes the session library, the cell magic, `reset(spark)`, and `use_resolvers()`.
