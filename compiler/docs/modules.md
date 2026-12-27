# Components

The compiler system's components (`BUILD-TAXONOMY`, `BUILD-MODULES`). A *module* is a file.

The compiler is pure lowering: CQL in, a Spark SQL script and metadata out, with no execution. Everything
that touches Spark is in the test components and the Python client. `ARCH-PURITY` is
enforced by the build: `./gradlew checkNeutrality` fails if a Databricks or platform artifact resolves
into `compiler/core`.

```mermaid
flowchart TD
  CORE["compiler/core<br/>CQL→ELM, IR, passes, SQL back end"]
  SERVICE["compiler/service<br/>CompileService + local HTTP host"]
  SERVER["compiler/server<br/>Compiler Service App + UC compiler function"]
  CQF["compiler/cqf<br/>CQF engine wiring"]
  CONF["compiler/conformance<br/>corpus + differential tests"]
  CLIENT["compiler/client<br/>cql-databricks (Python)"]

  CORE --> SERVICE --> SERVER
  CORE --> CQF
  CORE --> CONF
  SERVICE --> CONF
  CQF --> CONF
  SERVER -->|HTTP| CLIENT
```

## `compiler/core`

The CQL to ELM front end (`translate`, on cqframework `cql-to-elm`, in-process, `TECH-ELM-INPUT`), the IR
(`ir`), the passes (`passes`), CQL semantics (`sema`: `Bool3`, intervals, UCUM, the static `FhirModel` and
`FhirSchema`), and the SQL back end. `plan` is the relational lowering. `transpiler` holds the SQL rendering and the shared scalar forms. Output is SQL text and the `LibraryGraph` metadata. No
`SparkSession`. Spark is `compileOnly`, for the retrieve-adapter traits and Spark data types.

## `compiler/service`

`CompileService`, the compile operations (`/compile-sql`, `/compile-pipeline`, `/describe`), and
`OssCompileHostMain`, a JDK `HttpServer` host for local development and tests. No Spark.

## `compiler/server`

The Compiler Service App (`CompilerServiceApp`, `SVC-API-HOST`), with auth and a response cache. Deploy files
are in `compiler/server/deploy/`. See [compiler-service.md](compiler-service.md).

## `compiler/cqf`

The CQF reference engine wired for in-memory evaluation (`CONF-GROUND-TRUTH`). Used by the conformance suite as
the oracle.

## `compiler/conformance`

The CQL corpus (`src/test/resources/cql`), the corpus translator (`translateCorpus`), test data, golden
snapshots and every differential and integration test. The SQL tests run the compiled script with
`spark.sql` against a Spark Connect server. See [testing-and-conformance.md](testing-and-conformance.md).

## `compiler/client`

The `cql-databricks` Python package. It reaches the compiler over HTTP and runs the compiled SQL with
`spark.sql`. See the [client README](../client/README.md).

## Dependencies

| Component | Language | Depends on |
|---|---|---|
| `compiler/core` | Scala | cqframework `cql-to-elm`, Spark `compileOnly` |
| `compiler/service` | Scala | `compiler/core` |
| `compiler/server` | Scala | `compiler/core`, `compiler/service` |
| `compiler/cqf` | Scala | `compiler/core`, cqframework `engine-jvm` |
| `compiler/conformance` | Scala | `compiler/core`, `compiler/service`, `compiler/cqf` (tests) |
| `compiler/client` | Python | the compile service, over HTTP |

The compiler ships no pipeline runtime. Callers run the `/compile-pipeline` plan in their own execution
model ([pipeline-runtime.md](pipeline-runtime.md)).
