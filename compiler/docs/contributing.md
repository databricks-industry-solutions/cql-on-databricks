# Contributing to the Compiler

This page covers how to build the compiler, run its tests, and pass each gate. Run the commands from the repository root. The coding rules and the commit rules are in [CONTRIBUTING.md](../../CONTRIBUTING.md).

## Toolchain

The versions are pinned in `gradle.properties`, and the build uses the Gradle wrapper, `./gradlew`, which runs Gradle 9.7.0.

- **JDK 17:** Set `JAVA_HOME` to a JDK 17. The build targets Java 17 bytecode.
- **Scala 2.13.16:** Spark 4.1 has no Scala 2.12 build.
- **Apache Spark 4.1.2:** A `compileOnly` dependency. It matches Databricks Runtime 18.
- **cqframework 4.8.0:** The CQL-to-ELM translator and the Java CQL engine, which is the test-only reference. The `cql-bom` manages both.
- **ScalaTest 3.2.19:** The test framework.
- **Python client:** The `clientTest` task runs the Python client's unit tests from `.venv`. `scripts/setup.sh` creates that virtual environment (`BUILD-CLIENT`).

## Build and Test

Run these commands for the most common tasks:

```bash
./gradlew :compiler:core:test           # compiler unit tests, no Spark server
./gradlew :compiler:conformance:test    # conformance suite, after translating the CQL corpus to ELM
./gradlew checkNeutrality               # the platform-neutral wall (ARCH-PURITY)
./gradlew checkAll                      # everything: neutrality, every project's tests, client tests, and shipped schemas
```

`:compiler:conformance:test` runs `translateCorpus` first, so the ELM is always current.

Gradle's continuous mode re-runs tests as you edit, and `--tests` narrows a run to one spec:

```bash
./gradlew -t :compiler:core:test
./gradlew -t :compiler:core:test --tests "*Bool3Spec*"
```

Test reports are at `<project>/build/reports/tests/test/index.html`. API docs come from `./gradlew aggregateScaladoc` for every Scala project, or from `./gradlew :compiler:core:scaladoc` for one project. The output is at `<project>/build/docs/scaladoc/index.html`.

## Spark Connect Server

Tests that run SQL need a Spark Connect server at `sc://localhost:15002`. Start one in another shell:

```bash
./gradlew :compiler:conformance:connectServer
```

`connectServer` stops whatever listens on its port before it starts.

Without a server, the plan-executing tests cancel rather than fail, so the rest of the suite runs offline. `checkAll` doesn't start the server. So start `:compiler:conformance:connectServer` first, or the differential specs cancel instead of running. To make a missing server fail the run, pass `-Dcqldatabricks.requireConnect=true`. CI runs every gate this way. `-Dcqldatabricks.sparkRemote=<url>` points the suite at another Spark Connect endpoint.

When two checkouts or sessions share a machine, give each its own port, on both commands (`CONF-CONNECT-PORT`):

```bash
./gradlew :compiler:conformance:connectServer -Dcqldatabricks.connectPort=15012
./gradlew :compiler:conformance:test -Dcqldatabricks.connectPort=15012
```

Behind a Maven mirror, pass `-PmavenRepoUrl=<mirror-url>` to every Gradle command, or set `mavenRepoUrl` in `~/.gradle/gradle.properties`.

## The Gates

The compiler is checked against ground truth. The reference is the Java CQF engine, which `compiler/cqf` wires in and `compiler/conformance` runs in process (`CONF-GROUND-TRUTH`). The four result gates (`CONF-GATES`) run in CI with `-Dcqldatabricks.requireConnect=true`.

| Gate | Test | What it checks |
|---|---|---|
| Per-operator (`CONF-GATE-OPERATOR`) | `OperatorTranslationSpec`, `OperatorConformanceSpec` | The vendored cqframework operator tests and the hand cases, run as compiled SQL and compared with the reference |
| Property-based (`CONF-GATE-PROPERTY`) | `PropertyDifferentialSpec` | Generated expressions over nullable, interval, and quantity values, with a fixed seed, compared with the reference |
| Whole-measure (`CONF-GATE-MEASURE`) | `SqlDifferentialSpec`, and the corpus in `Corpus.scala` | Each fixture's compiled SQL, run through `spark.sql` on the optimized path and compared with the reference patient by patient |
| Scorekey (`CONF-GATE-SCOREKEY`) | `MeasureScoreSpec` | Each population define, per patient, reduced to 0 or 1 and compared with the measure's answer key |
| Reference answer keys (`CONF-REF-ANSWER-KEY`) | `RefScoreSpec` | The same answer-key comparison, on the reference alone with no Spark, so a change to a measure's CQL, data, or key is checked offline |
| No optimizations (`CONF-GATE-NO-OPTIMIZATIONS`) | `NoOptimizationsDifferentialSpec` | Every corpus entry under the relational lowering with the optimization list empty (`ARCH-OPTIMIZATION-OPTIONAL`) |
| Structure (`CONF-GATE-STRUCTURE`) | `StructureCensusSpec` | Lowers every fixture and runs none. It writes `build/structure-census.txt`, and `-Dcqldatabricks.structureGate=true` fails an entry with a UDF call, or with a lambda or higher-order call that is not a fold. A regular expression call that is not a CQL `Split`'s split fails (`EMIT-SQL-NO-REGEX`). Two statements with the same SQL are listed in `build/structure-duplicates.txt`, a report, since sharing them is an optimization (`ARCH-OPT-EQUAL-CUTS`) |
| Growth (`CONF-GATE-GROWTH`) | `GrowthSpec` | CQL whose size grows with N, run with no data for N = 1, 2, 4, 8, 16, and 32. It writes `build/growth-report.txt`, and `-Dcqldatabricks.growthGate=true` fails a family that stops early |
| Reference SQL (`CONF-REFERENCE-SQL`) | `ReferenceSqlSpec` | Hand-written SQL for four defines of `StressPatterns`, compared with the reference. The compiler's statements and bytes for the same define are reported against twice the file's, as a budget and not a gate |
| Warehouse planning (`CONF-GATE-WAREHOUSE-PLAN`) | `WarehousePlanTimeSpec`, run by `warehousePlanGate` | `EXPLAIN` of each statement on a Databricks SQL warehouse. The default test task leaves it out |

A few gates run only when asked for. `-Dcqldatabricks.scale=true` starts the fixture scale sweep (`CONF-SCALE-FIXTURE-DATA`). `./gradlew :compiler:conformance:warehousePlanGate` runs the warehouse gate, which needs the workspace that `databricks.local.yml` configures. The gate runs through the Databricks CLI, so the test handles no credential. `-Dcqldatabricks.skipMeasures=true` drops the measures from the executing gates for a fast, focused run.

The structure census (`CONF-GATE-STRUCTURE`) lowers every corpus fixture and measure without running it. For each entry, it reports the stored statements, the views, the bytes, the largest statement, the lambdas, the higher-order calls (an `array_sort` without a comparator is not counted), the `cql_` UDF calls, and the folds. A fold is one of the two lambdas that the relational lowering may write. Those are the Min and Max of Dates or DateTimes, and Product over its operand's type, each an `aggregate` over the values in list order whose lambda reads the running value and the next one (`LANG-AGGREGATE-FUNCTIONS`). The census also counts regular expression calls and the Splits' `split` calls, and a regular expression call that is not a Split's `split` fails (`EMIT-SQL-NO-REGEX`). A statement may take at most 25 analyzer iterations. Two statements with the same SQL, once the numbered names are folded out, are listed in `build/structure-duplicates.txt`. That list is a report, since sharing the SQL is an optimization (`ARCH-OPT-EQUAL-CUTS`).

The growth gate (`CONF-GATE-GROWTH`) lowers and runs generated CQL families of size N, for N = 1, 2, 4, 8, 16, and 32. The families are a let chain, lets read several times under a `where` and under a `with`, a nested correlated `First`, a list function called N times, a choice read N times, tuples holding lists N deep, and queries over one value nested N deep. A family stops at the first N that reaches the analyzer bound, the statement limit, or the run limit, and that N is its result. With `-Dcqldatabricks.growthGate=true`, a family that stops fails. Statements or bytes that grow more than 2.5 times when N doubles appear as a report line. A family reads back only values that Spark Connect can return, so `nested-lists` writes its tuple inside the define that reads it.

On a Databricks SQL warehouse, the warehouse-plan gate (`CONF-GATE-WAREHOUSE-PLAN`) checks the let-chain fixture (`LetChainDepth`, with 8, 10, 12, and 16 lets). Each statement the relational lowering emits for it must plan within one minute, and no statement may run past the five-minute limit. A plain-SQL let chain stored at 8, 10, and 12 levels must plan, and so must a `GROUP BY` over each stored chain. The warehouse, its catalog, and the CLI profile are those that `databricks.local.yml` names.

The reference evaluates every subject that a run gives it. A subject that it can't evaluate fails the run, and the error names the subject. So a fixture can't pass while it checks fewer patients than it claims (`CONF-REF-EVERY-SUBJECT`).

## The Relational Ratchet

The differential, operator, measure-score, included-reuse, and pipeline gates read `relational-ratchet.txt`. That file lists the gate cases expected to fail, one key per line. A listed case that passes fails the run. An unlisted case that fails also fails the run, and a construct the lowering refuses is a failure, not a skip. Each run writes the cases that failed to `build/relational-ratchet-observed.txt` (`CONF-RELATIONAL-RATCHET`).

## Measure Discovery

The measure gates discover measures from disk. No measure is listed in code (`CONF-MEASURE-DISCOVERY`). A measure is a directory, `src/test/resources/data/measures/<library>/`, that holds one `<Type>.ndjson` per FHIR resource type and an `answer-key.json`. Its CQL is under `src/test/resources/cql/measures/`, and the gates read its include closure from the translated ELM. So adding a measure means adding its CQL and that directory. The [data README](../conformance/src/test/resources/data/README.md) lists the measures and their patients.

The answer key names the library, its version, its measurement period, and its populations, which map each population define to a population code. For each patient, it gives the value of each population define and the reason. One field is optional: `deviations` lists the measure's differences from the reference. The measurement period has no default. Both engines receive it at run time as a parameter, taken from the answer key (`LANG-PARAMETER`), so no library's CQL is edited for a run.

Ten of the measures are copies of the example measures in `examples/`, kept in step by hand (`CONTENT-EXAMPLE-PRELOAD`). `StressPatterns` is a stress measure written for the lowering. It has one define for each pattern that grew in the measures, and a composite that reads them all.

A pattern that a compiler fix depends on is a fixture, not a measure. Fixtures sit under `src/test/resources/cql/operators/` and `src/test/resources/cql/fhir/`, and their patients under `src/test/resources/data/`. Per [CONTRIBUTING.md](../../CONTRIBUTING.md), a compiler gap ships with a conformance test that is the smallest CQL causing and checking it.

## Declared Deviations

The reference is the oracle. A difference from it is allowed only when it is declared with a reason. A fixture declares it in `Differential.Case.deviations`, and a measure declares it in its `answer-key.json` (`CONF-REF-DEVIATION`). Two examples:

- **Whitespace:** String equivalence normalizes whitespace, as the spec says. CQF 4.8.0 does not ([language-semantics.md](language-semantics.md), section 1).
- **Order:** The order of an unsorted query result is one that neither engine owes. `Differential.OrderOnly(define)` accepts only a permutation of the same elements, so a real change in value still fails.

## Time Limits

Each statement may run for at most `-Dcqldatabricks.maxStatementMs`, which defaults to 10,000 ms. A statement over the limit fails the run and names the statement (`CONF-PERF-STATEMENT-LIMIT`). A statement that plans or runs far more than its rows need is the usual cause.

No statement and no run takes longer than five minutes (`CONF-RUN-TIME-LIMIT`). `RunTimeLimit.bounded` enforces that limit. When five minutes pass, it interrupts every operation of the Connect session and fails with what ran, how long it ran, and the cancellation it received. The Spark optimizer and planner don't check for interrupts, though. So a limit hit also marks the session unusable, and every later statement on it fails at once (`RunTimeLimit.Unusable`). Start a fresh server before the next spec. A server whose optimizer spins may ignore `SIGTERM`, and then it needs `SIGKILL`. The CI job has its own timeout, which `.github/workflows/ci.yml` sets.

A limit hit is a result, not a retry. Record the shape and the size where the run stopped, and find the cause. Never raise the limit to get a pass. `-Dcqldatabricks.runTimeLimitMs` may only lower it. Each run first checks that the Connect server answers (`CONF-RUN-TIME-LIMIT`).

Each differential run removes the tables and views it creates once it has collected their results, whether it passed or failed (`CONF-RUN-CLEANUP`). Without that cleanup, one measure run left about 8 GB of query plans on a local server with the default 12 GB heap.

## Golden Snapshots

`CONF-GOLDEN-PLAN` checks the structure of a plan, and the emitted SQL is not snapshot-tested. The golden files are in `src/test/resources/golden/<fixture>/`, and they hold IR trees. `-Dcqldatabricks.blessPlans=true` writes a new artifact to the dump directory, never to `src/`. Review the artifact and move it into the golden directory by hand.

## Design Principles

The compiler's code-quality rules are `PROC-DRY`, `PROC-SOLID`, and `PROC-TDD`. They constrain how the compiler is built, not what CQL means. The cheapest way to get a wrong answer is to write the same rule twice and let the copies drift.

`PROC-DRY` asks for one representation of each fact. A semantic rule, a physical convention, a value normalization, or an evaluation path is written once, and callers reference it. Two lines that only look alike but encode separate decisions stay separate.

- **One Lowering Path:** An Unfiltered library and a Patient measure both go through [`SqlFrameLowering`](../core/src/main/scala/com/databricks/cql/transpiler/lower/SqlFrameLowering.scala). Only the [`SqlEvalEnv`](../core/src/main/scala/com/databricks/cql/transpiler/lower/SqlEvalEnv.scala) differs. An Unfiltered library is the one-subject case, keyed by `SystemColumns.UnfilteredSubject` (`ARCH-SET-EVAL`).
- **One Differential Driver:** [`Differential`](../conformance/src/test/scala/com/databricks/cql/it/Differential.scala) runs every case. Scalar, measure, and FHIR fixtures are rows of data (`Differential.Case`).
- **One Value Normalization:** The compiler's results and the reference's results both pass through [`JsonNormalize`](../conformance/src/main/scala/com/databricks/cql/harness/JsonNormalize.scala).
- **One Home for Semantics:** Three-valued logic lives in [`Bool3`](../core/src/main/scala/com/databricks/cql/sema/Bool3.scala) (`LANG-3VL`, `TECH-SEMANTIC-LIB`), and lowering follows it.

`PROC-SOLID` applies with plain Scala: sealed ADTs, immutable case classes, and small traits and functions. The compile-time [`Env`](../core/src/main/scala/com/databricks/cql/env/Env.scala) holds pure inherited attributes (scope, parameters, terminology handles) and no session (`ARCH-ENV`, `ARCH-PURITY`). A new data model or terminology source is a new binding behind a seam, not an edit to the passes (`ARCH-SEAMS`). The seam traits are small (`DataProvider` has one method, `retrieve`, and `TerminologyProvider` has one, `expand`), and the core depends on them, never on a storage layout or a terminology service. Dependencies are passed in explicitly, so a test can wire in-memory adapters (`CONF-GROUND-TRUTH`).

`PROC-TDD`: Each new kernel primitive ships with operator-level tests and desugaring or lowering tests before it is done. A new operator is a new IR case and its lowering, behind a conformance test.
