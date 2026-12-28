# Compiler

The compiler translates Clinical Quality Language (CQL) into Spark SQL. Each CQL define is evaluated across the whole population at once, grouped by its context, and never one patient at a time. The compiler derives the SQL deterministically from the authored CQL and its ELM, with no person or agent involved.

The compiler only translates: CQL goes in, and a Spark SQL script and its metadata come out. Nothing in the compile path opens a Spark session. The caller runs the SQL in its own session, so the output can be read, diffed, and reviewed before it runs.

## Scope

In scope:

- **Batch Evaluation:** Evaluating authored CQL over a whole population, through ELM.
- **Data Model:** FHIR R4, abstracted so other models can be added.
- **Contexts:** The `Patient`, `Population`, and `Unfiltered` contexts. `Patient` gives one result per patient. `Population` and `Unfiltered` have no per-subject grouping, so each treats the whole population as one subject. `Unfiltered` is the default.
- **CQL Semantics:** Three-valued logic, ordered lists, intervals and temporal precision, UCUM quantities, terminology membership, and Choice types.
- **Target:** Spark SQL, the only target.

Out of scope:

- **Single-Patient Decisions:** Low-latency decision support for one patient. Evaluating one patient works, but nothing is tuned for it.
- **CQL Parsing:** Writing a CQL parser. The compiler uses the cqframework `cql-to-elm` translator in process (`TECH-ELM-INPUT`).
- **Other Backends:** Other SQL dialects and execution backends.
- **Other Models:** QDM and other data models. The compiler can take them, but only FHIR R4 is implemented.
- **Result Formats:** Building `MeasureReport` or QRDA output. The compiler emits each result in the CQL data model, traceable to the CQL define that produced it (`DATA-EXPORT`, [data-contract.md](docs/data-contract.md)).

## Verification

The compiler earns trust by matching a reference engine's results on conformance tests. The reference is the Java CQF engine (`org.cqframework:engine-jvm`), which the tests run in process, and nothing at run time depends on it. [conformance.md](docs/conformance.md) describes the gates.

## Rules

Every change follows four rules.

- **Faithfulness:** The answer must match the CQL specification (`CORE-FAITHFULNESS`). A fast wrong answer is a failure.
- **Loud Failure:** An unsupported construct fails at compile time (`CORE-NO-SILENT-MISLOWER`).
- **Determinism:** The same ELM, data, and compiler version give the same output (`CORE-DETERMINISM`).
- **Isolation:** One patient's bad data never fails the batch. A CQL-defined run-time condition becomes a per-row result, as the specification defines it (`CORE-ISOLATE-ANOMALY`).

## Components

| Directory | Language | Depends On | What It Does |
|---|---|---|---|
| `core` | Scala | cqframework `cql-to-elm`, Spark (compile only) | CQL to ELM to IR to Spark SQL text, with CQL semantics and the static FHIR R4 model |
| `service` | Scala | `core` | `CompileService`, the compile operations, and a local HTTP host |
| `server` | Scala | `core`, `service` | The Compiler Service App (`cql-databricks-compiler`), with authentication and a response cache |
| `cqf` | Scala | `core`, cqframework `engine-jvm` | The CQF reference engine, wired for in-memory evaluation as the conformance oracle |
| `conformance` | Scala | `core`, `service`, `cqf` | The CQL corpus, test data, golden snapshots, and the differential tests |
| `client` | Python | The compile service, over HTTP | The `cql-databricks` package, which runs the compiled SQL with `spark.sql`. See [its README](client/README.md) |

Inside `core`, `sema` holds the CQL semantics and the FHIR model, `plan` holds the relational lowering, and `transpiler` holds the call-site bindings, the materialization choice, and the SQL rendering.

`compiler/core` takes no Databricks dependency (`ARCH-PURITY`). `./gradlew checkNeutrality` fails the build if a Databricks SDK, Databricks Connect, Databricks JDBC, or Unity Catalog artifact resolves into it.

The compiler returns a pipeline plan from `/compile-pipeline`, and the caller runs it in its own execution model ([compiler-service.md](docs/compiler-service.md)). The client's `cql_databricks.result` package is one such caller.

## Build and Test

Run the commands from the repository root. The build uses the Gradle wrapper, `./gradlew`, which runs Gradle 9.7.0, and `gradle.properties` pins the other versions (`TECH-TOOLCHAIN`).

- **JDK 17:** Set `JAVA_HOME` to a JDK 17. The build targets Java 17 bytecode.
- **Scala 2.13.16:** Spark 4.1 is built only for Scala 2.13.
- **Apache Spark 4.1.2:** A `compileOnly` dependency. It matches Databricks Runtime 18.
- **cqframework 4.8.0:** The CQL-to-ELM translator and the Java CQL engine, which is the test-only reference. The `cql-bom` manages both.
- **ScalaTest 3.2.19:** The test framework.
- **Python Client:** The `clientTest` task runs the Python client's unit tests from `.venv`. `scripts/setup.sh` creates that virtual environment (`BUILD-CLIENT`).

```bash
./gradlew checkAll                           # neutrality, every project's tests, the client tests, and the shipped schemas
./gradlew checkNeutrality                    # the no-Databricks-dependency rule only (ARCH-PURITY)
./gradlew :compiler:core:test                # the compiler unit tests, with no Spark server
./gradlew :compiler:conformance:test         # the conformance suite, after translating the CQL corpus to ELM
./gradlew :compiler:service:runCompileHost   # the local compile host
./gradlew clientTest                         # the Python client tests (needs scripts/setup.sh)
```

`:compiler:conformance:test` runs `translateCorpus` first, so the ELM is always current. Tests that run SQL need a local Spark Connect server, which the build doesn't start. Start one with the command in [Spark Connect Server](docs/conformance.md#spark-connect-server).

Gradle's continuous mode reruns tests as the source changes, and `--tests` narrows a run to one test suite:

```bash
./gradlew -t :compiler:core:test
./gradlew -t :compiler:core:test --tests "*Bool3Spec*"
```

Test reports are at `<project>/build/reports/tests/test/index.html`. API documentation comes from `./gradlew aggregateScaladoc` for every Scala project, or from `./gradlew :compiler:core:scaladoc` for one project. The output is at `<project>/build/docs/scaladoc/index.html`.

## Documentation

### Using the Compiler

| File | Read It For |
|---|---|
| [data-contract.md](docs/data-contract.md) | What the bound tables must look like, and how the compiler binds them |
| [compiler-service.md](docs/compiler-service.md) | The HTTP endpoints, the hosts, and pipeline plans |
| [configuration.md](docs/configuration.md) | Every configuration key, its default, and its effect |
| [client/docs/calculation-architecture.md](client/docs/calculation-architecture.md) | How a run decides what to reuse and keep |

### How It Works

Read these in order. The guide shows the SQL for one library, and the pages after it explain the stages, the algebra, and the semantics behind that SQL.

| File | Read It For |
|---|---|
| [cql-to-sql-guide.md](docs/cql-to-sql-guide.md) | One CQL library, traced to the SQL it produces |
| [compiler-internals.md](docs/compiler-internals.md) | How one define becomes SQL, stage by stage |
| [relational-algebra.md](docs/relational-algebra.md) | The algebra the plan uses, the CQL constructs that need its extensions, and the Spark SQL features that implement them |
| [language-semantics.md](docs/language-semantics.md) | What each CQL construct means in this engine |

### Changing the Compiler

| File | Read It For |
|---|---|
| [conformance.md](docs/conformance.md) | The test gates, what each checks, and how to run them |

### Reference

| File | Read It For |
|---|---|
| [glossary.md](docs/glossary.md) | Terms used in the compiler documentation |
| [requirements.md](docs/requirements.md) | The compiler's requirement IDs |

## Known Gaps

- **Operator Coverage:** Only five upstream test files are vendored, under `conformance/src/test/resources/cql-tests/` (aggregate functions, arithmetic, comparison, logical, and nullological operators), so the upstream tests cover part of CQL's operators.
- **Unsupported Constructs:** The relational lowering refuses any construct it does not plan, and the error names the construct and its define.
- **Reference Deviations:** Where the compiler differs from the reference engine, the difference is declared on its fixture with a reason (`CONF-REF-DEVIATION`).
- **Other Contexts:** The compiler accepts a `Practitioner` context, but a Practitioner row has a null subject key, so the context doesn't group by practitioner.
