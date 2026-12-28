# Conformance Tests

The conformance suite (`compiler/conformance`) checks the compiler against the Java CQF engine. This page covers the Spark Connect server the tests run on, each gate, and the rules the gates follow. Run the commands from the repository root. The toolchain and the build commands are in the [compiler README](../README.md#build-and-test), and the coding and commit rules are in [CONTRIBUTING.md](../../CONTRIBUTING.md).

## Spark Connect Server

Tests that run SQL need a Spark Connect server at `sc://localhost:15002`. Start one in another shell:

```bash
./gradlew :compiler:conformance:connectServer
```

`connectServer` stops whatever listens on its port before it starts.

Without a server, the plan-executing tests cancel rather than fail, so the rest of the suite runs offline. `checkAll` doesn't start the server either, so start it first or the differential suites cancel. To make a missing server fail the run, pass `-Dcqldatabricks.requireConnect=true`. `-Dcqldatabricks.sparkRemote=<url>` points the suite at another Spark Connect endpoint.

When two checkouts or sessions share a machine, give each its own port, on both commands (`CONF-CONNECT-PORT`):

```bash
./gradlew :compiler:conformance:connectServer -Dcqldatabricks.connectPort=15012
./gradlew :compiler:conformance:test -Dcqldatabricks.connectPort=15012
```

Behind a Maven mirror, pass `-PmavenRepoUrl=<mirror-url>` to every Gradle command, or set `mavenRepoUrl` in `~/.gradle/gradle.properties`.

## The Gates

The reference is the Java CQF engine, which `compiler/cqf` wires in and `compiler/conformance` runs in process (`CONF-GROUND-TRUTH`). CI starts a Connect server and runs `:compiler:conformance:test` with `-Dcqldatabricks.requireConnect=true` and the structure and growth gates on. That run includes the four required gates (`CONF-GATES`): per-operator, property-based, whole-measure, and scorekey. A separate CI job runs `NoOptimizationsDifferentialSpec` with `-Dcqldatabricks.noOptimizationsGate=true`.

| Gate | Test | What It Checks |
|---|---|---|
| Per-operator (`CONF-GATE-OPERATOR`) | `OperatorTranslationSpec`, `OperatorConformanceSpec` | The vendored cqframework operator tests and the hand cases, run as compiled SQL and compared with the reference |
| Property-based (`CONF-GATE-PROPERTY`) | `PropertyDifferentialSpec` | Generated expressions over nullable, interval, and quantity values, with a fixed seed, compared with the reference |
| Whole-measure (`CONF-GATE-MEASURE`) | `SqlDifferentialSpec`, and the corpus in `Corpus.scala` | Each fixture's compiled SQL, run through `spark.sql` on the optimized path and compared with the reference patient by patient |
| Scorekey (`CONF-GATE-SCOREKEY`) | `MeasureScoreSpec` | Each population define, per patient, reduced to 0 or 1 and compared with the measure's answer key |
| Reference answer keys (`CONF-REF-ANSWER-KEY`) | `RefScoreSpec` | The same answer-key comparison, on the reference alone with no Spark, so a change to a measure's CQL, data, or key is checked offline |
| No optimizations (`CONF-GATE-NO-OPTIMIZATIONS`) | `NoOptimizationsDifferentialSpec` | Every corpus entry under the relational lowering with the optimization list empty (`ARCH-OPTIMIZATION-OPTIONAL`) |
| Structure (`CONF-GATE-STRUCTURE`) | `StructureCensusSpec` | Every fixture and measure, lowered and not run, with a report of each entry's size and shape |
| Growth (`CONF-GATE-GROWTH`) | `GrowthSpec` | Generated CQL whose size grows with N, lowered and run with no data |
| Reference SQL (`CONF-REFERENCE-SQL`) | `ReferenceSqlSpec` | Hand-written SQL for four defines of `StressPatterns`, compared with the reference. The compiler's statements and bytes for the same define are reported against twice the file's, as a budget and not a gate |
| Warehouse planning (`CONF-GATE-WAREHOUSE-PLAN`) | `WarehousePlanTimeSpec`, run by `warehousePlanGate` | `EXPLAIN` of each statement on a Databricks SQL warehouse. The default test task leaves it out |

A few gates run only when asked for. `-Dcqldatabricks.scale=true` starts the fixture scale sweep (`CONF-SCALE-FIXTURE-DATA`). `./gradlew :compiler:conformance:warehousePlanGate` runs the warehouse gate, which needs the workspace that `databricks.local.yml` configures. The gate runs through the Databricks CLI, so the test handles no credential. `-Dcqldatabricks.skipMeasures=true` drops the measures from the executing gates for a fast, focused run.

The structure census (`CONF-GATE-STRUCTURE`) lowers every corpus fixture and measure without running it. It writes `build/structure-census.txt`. For each entry, it reports the stored statements, the views, the bytes, the largest statement, the lambdas, the higher-order calls (an `array_sort` without a comparator is not counted), the `cql_` UDF calls, and the folds. A fold is one of the two lambdas the relational lowering may write (for Min and Max of Dates or DateTimes, and for Product over its operand's type), each an `aggregate` over the values in list order whose lambda reads the running value and the next one (`LANG-AGGREGATE-FUNCTIONS`). The census also counts regular expression calls and the Splits' `split` calls. With `-Dcqldatabricks.structureGate=true`, an entry fails when it has a UDF call, a lambda or higher-order call that is not a fold, or a regular expression call that is not a Split's `split` (`EMIT-SQL-NO-REGEX`). Two statements with the same SQL, once the numbered names are folded out, are listed in `build/structure-duplicates.txt`. That list is a report, since sharing the SQL is an optimization (`ARCH-OPT-EQUAL-CUTS`).

The growth gate (`CONF-GATE-GROWTH`) lowers and runs generated CQL families of size N, for N = 1, 2, 4, 8, 16, and 32. The families are a let chain, lets read several times under a `where` and under a `with`, a nested correlated `First`, a list function called N times, a choice read N times, tuples holding lists N deep, and queries over one value nested N deep. A family stops at the first N that reaches the analyzer bound (25 iterations), the statement limit, or the run limit, and that N is its result. With `-Dcqldatabricks.growthGate=true`, a family that stops fails. The gate writes `build/growth-report.txt`, where statements or bytes that grow more than 2.5 times when N doubles appear as a report line. A family reads back only values that Spark Connect can return, so `nested-lists` writes its tuple inside the define that reads it.

On a Databricks SQL warehouse, the warehouse-plan gate (`CONF-GATE-WAREHOUSE-PLAN`) checks the let-chain fixture (`LetChainDepth`, a chain of 12 lets). Each statement the relational lowering emits for it must plan within 1 minute, and no statement may run past the 5-minute limit. The gate also plans a plain-SQL chain 8, 10, and 12 levels deep, stores each, and plans a `GROUP BY` over each stored chain. The warehouse, its catalog, and the CLI profile are those that `databricks.local.yml` names.

The reference evaluates every subject that a run gives it. A subject that it can't evaluate fails the run, and the error includes the subject, so a fixture can't pass while checking fewer patients than it claims (`CONF-REF-EVERY-SUBJECT`).

## Failures and Refusals

In the differential, operator, measure-score, included-reuse, and pipeline gates, a failing case fails the run, and a construct the lowering refuses counts as a failure, not a skip.

## Measure Discovery

The measure gates discover measures from disk. No measure is listed in code (`CONF-MEASURE-DISCOVERY`). A measure is a directory, `src/test/resources/data/measures/<library>/`, that holds one `<Type>.ndjson` per FHIR resource type and an `answer-key.json`. Its CQL is under `src/test/resources/cql/measures/`, and the gates read its include closure from the translated ELM. So adding a measure means adding its CQL and that directory. The [data README](../conformance/src/test/resources/data/README.md) lists the measures and their patients.

The answer key names the library, its version, its measurement period, and its populations, which map each population define to a population code. For each patient, it gives the value of each population define and the reason. One field is optional: `deviations` lists the measure's differences from the reference. The measurement period has no default. Both engines receive it at run time as a parameter, taken from the answer key (`LANG-PARAMETER`), so no library's CQL is edited for a run.

Ten of the measures are copies of the example measures in `examples/`, kept in step by hand (`CONTENT-EXAMPLE-PRELOAD`). `StressPatterns` is a stress measure written for the lowering. It has one define for each pattern that grew in the measures, and a composite that reads them all.

A pattern that a compiler fix depends on is a fixture, not a measure. Fixtures sit under `src/test/resources/cql/operators/` and `src/test/resources/cql/fhir/`, and their patients under `src/test/resources/data/`. Per [CONTRIBUTING.md](../../CONTRIBUTING.md), a compiler gap ships with a conformance test that is the smallest CQL causing and checking it.

## Declared Deviations

The reference is the oracle. A difference from it is allowed only when it is declared with a reason. A fixture declares it in `Differential.Case.deviations`, and a measure declares it in its `answer-key.json` (`CONF-REF-DEVIATION`). A fixture's declaration is a `Differential.ValueFor(define, subject, reason)`, which accepts a different value for one define and one subject only, so the same define's difference on another subject still fails. A declaration that no longer fires fails the gate, so a deviation can't outlive the behavior it describes.

For example, string equivalence treats a tab as a space, as the CQL specification says, and CQF 4.8.0 does not ([Equality and Equivalence](transforms.md#equality-and-equivalence)). The fixture declares that one value.

## Time Limits

Each statement may run for at most `-Dcqldatabricks.maxStatementMs`, which defaults to 10,000 ms. A statement over the limit fails the run, and the error includes the statement (`CONF-PERF-STATEMENT-LIMIT`). A statement that plans or runs far more than its rows need is the usual cause.

No statement and no run takes longer than 5 minutes (`CONF-RUN-TIME-LIMIT`). `RunTimeLimit.bounded` enforces that limit. When 5 minutes pass, it interrupts every operation of the Connect session and fails with what ran, how long it ran, and the cancellation it received. The Spark optimizer and planner don't check for interrupts, so a limit hit also marks the session unusable, and every later statement on it fails at once (`RunTimeLimit.Unusable`). Start a fresh server before the next test suite. A server whose optimizer spins may ignore `SIGTERM`, and then it needs `SIGKILL`. The CI job has its own timeout, which `.github/workflows/ci.yml` sets.

A limit hit is a result, not a retry. Record the shape and the size where the run stopped, and find the cause. Never raise the limit to get a pass. `-Dcqldatabricks.runTimeLimitMs` may only lower it. Each run first checks that the Connect server answers (`CONF-RUN-TIME-LIMIT`).

Each differential run removes the tables and views it creates once it has collected their results, whether it passed or failed (`CONF-RUN-CLEANUP`).

## Golden Snapshots

The golden snapshots check the structure of a plan, not the emitted SQL (`CONF-GOLDEN-PLAN`). The golden files are in `src/test/resources/golden/<fixture>/`, and they hold IR trees. `-Dcqldatabricks.blessPlans=true` writes a new artifact to the dump directory, never to `src/`. The dump directory is where the conformance tests write their per-fixture artifacts, set by the `-Dcqldatabricks.dumpDir` system property and `build/dump` by default (`DEBUG-PLAN-DUMP`). Review the artifact and move it into the golden directory by hand.
