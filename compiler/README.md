# Compiler

The compiler translates Clinical Quality Language (CQL) into a Spark SQL script. Each CQL define is evaluated across the whole population at once, grouped by its context, and the compiler never walks the data one patient at a time. Nobody reimplements the clinical logic in SQL by hand. The authored CQL and its ELM are the source of truth.

The compiler is pure lowering: CQL in, a Spark SQL script and its metadata out, with no execution. It emits SQL text only, and no Spark session exists in the compile path. The caller runs the SQL in its own session, so the output can be read, diffed, and reviewed before it runs.

## Scope

In scope:

- **Batch Evaluation:** Batch population evaluation of authored CQL, through ELM.
- **Data Model:** The FHIR R4 data model, behind a seam so that other models can be added.
- **Contexts:** The `Patient`, `Practitioner`, and `Population` contexts. `Patient` and `Practitioner` group subjects by resource id. `Population` and `Unfiltered` have no per-subject grouping, so the whole population is one synthetic subject. `Unfiltered` is the context a library gets when it declares none.
- **CQL Semantics:** Three-valued logic, ordered lists, intervals and temporal precision, UCUM quantities, terminology membership, and Choice types.
- **Target:** Spark SQL as the only target.

Out of scope:

- **Single-Patient Decisions:** Low-latency single-patient decision support. A single-patient evaluation works, but it is not optimized.
- **CQL Parsing:** Writing a CQL parser. The compiler uses the cqframework `cql-to-elm` translator in process (`TECH-ELM-INPUT`).
- **Other Backends:** Other SQL dialects and execution backends.
- **Other Models:** QDM and other data models. The seams exist, but no bindings do.
- **Result Formats:** Building `MeasureReport` or QRDA output. The compiler emits each result in the CQL data model, with the data needed to trace it (`DATA-EXPORT`, [data-contract.md](docs/data-contract.md)).

## Trust Model

Trust comes from matching results on conformance tests. The differential reference is the Java CQF engine (`org.cqframework:engine-jvm`), which the tests run in process. The compiler does not depend on a reference interpreter at run time. See [contributing.md](docs/contributing.md) for the gates.

## Rules

Every change is held to four rules.

1. **Faithfulness:** The answer must match the CQL specification (`CORE-FAITHFULNESS`). A fast wrong answer is a failure.
2. **No Silent Mis-Lowering:** An unsupported construct fails at compile time and names its define (`CORE-NO-SILENT-MISLOWER`).
3. **Determinism:** The same ELM, data, and compiler version give the same output (`CORE-DETERMINISM`).
4. **Isolation:** One patient's bad data never fails the batch. A CQL-defined run-time condition becomes a per-row result, as the specification says (`CORE-ISOLATE-ANOMALY`).

## Components

| Directory | Language | Depends on | What It Does |
|---|---|---|---|
| `core` | Scala | cqframework `cql-to-elm`, Spark (compile only) | CQL to ELM to IR to Spark SQL text, with CQL semantics and the static FHIR R4 model |
| `service` | Scala | `core` | `CompileService`, the compile operations, and a local HTTP host |
| `server` | Scala | `core`, `service` | The Compiler Service App (`cql-databricks-compiler`), with auth and a response cache |
| `cqf` | Scala | `core`, cqframework `engine-jvm` | The CQF reference engine, wired for in-memory evaluation as the conformance oracle |
| `conformance` | Scala | `core`, `service`, `cqf` (tests) | The CQL corpus, test data, golden snapshots, and the differential tests |
| `client` | Python | The compile service, over HTTP | The `cql-databricks` package, which runs the compiled SQL with `spark.sql`. See [its README](client/README.md) |

Inside `core`, `sema` holds the CQL semantics, `plan` holds the relational lowering, and `transpiler` holds the scalar forms and the SQL rendering.

`compiler/core` takes no Databricks dependency (`ARCH-PURITY`). `./gradlew checkNeutrality` fails the build if a Databricks or platform artifact resolves into it.

The compiler ships no pipeline runtime. A caller runs the plan that `/compile-pipeline` returns in its own execution model ([compiler-service.md](docs/compiler-service.md)). The client's `cql_databricks.result` package is one such caller.

## Build and Test

```bash
./gradlew checkAll                           # neutrality check, every JVM test, and the client tests
./gradlew checkNeutrality                    # the no-Databricks-dependency rule only
./gradlew :compiler:conformance:test         # the conformance suite
./gradlew :compiler:service:runCompileHost   # the local compile host
./gradlew clientTest                         # the Python client tests (needs scripts/setup.sh)
```

The conformance suite runs the compiled SQL on a local Spark Connect server that the build starts.

## Docs

Read these in the order that suits the question.

| File | Read It For |
|---|---|
| [architecture.md](docs/architecture.md) | How one define becomes SQL, pass by pass |
| [cql-to-sql-guide.md](docs/cql-to-sql-guide.md) | One CQL library, traced to the SQL it produces |
| [language-semantics.md](docs/language-semantics.md) | What each CQL construct means in this engine |
| [data-contract.md](docs/data-contract.md) | What the bound tables must look like, and how the compiler binds them |
| [configuration.md](docs/configuration.md) | Every configuration key, its default, and its effect |
| [compiler-service.md](docs/compiler-service.md) | The HTTP endpoints, the hosts, and pipeline plans |
| [contributing.md](docs/contributing.md) | Building, testing, and passing each gate |
| [glossary.md](docs/glossary.md) | The terms the compiler docs use |
| [requirements.md](docs/requirements.md) | The compiler's requirement IDs |
| [client/docs/calculation-architecture.md](client/docs/calculation-architecture.md) | How a run decides what to reuse and keep |

## Known Gaps

- **Vendored Tests:** Five upstream test files are vendored under `conformance/src/test/resources/cql-tests/`: aggregate functions, arithmetic, comparison, logical, and nullological operators. Operator coverage is partial.
- **Measure Corpus:** The measure corpus has 11 directories under `conformance/src/test/resources/data/measures/`. Ten are the example measures in `examples/`, each with its own hand-written synthetic patients and expected results per patient. They run under the differential (`CONF-GATE-MEASURE`) and the scorekey (`CONF-GATE-SCOREKEY`). Four are small proportion measures, and six are larger, with shared libraries and encounter-based, ratio, and continuous-variable scoring. The eleventh, `StressPatterns`, exists only in the conformance suite. It holds the compiler's stress patterns, such as fourteen-step let chains and nested tuple lists.
- **Small Fixtures:** The compiler's harder patterns also have small fixtures, so a measure can change without losing them.
- **Reference Deviations:** Where the compiler differs from the reference engine, the difference is documented and declared as a deviation on its fixture (`CONF-REF-DEVIATION`).
- **Refusals:** The relational lowering refuses a construct it does not plan, and it names the construct.
