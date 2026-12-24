# Testing and conformance

The compiler is checked against ground truth, not assumed correct. Trust comes from matching the results
of a trusted reference.

The reference is the Java CQF engine (`org.cqframework:engine-jvm`), wired in `compiler/cqf` and run
in-process by `compiler/conformance` (`CONF-GROUND-TRUTH`).

## Gates — `CONF-GATES`

Four result gates. CI runs them with `-Dcqldatabricks.requireConnect=true`, so they fail rather than skip
if the Spark Connect server is missing.

| Gate | Test | What it checks |
|---|---|---|
| Per-operator (`CONF-GATE-OPERATOR`) | `OperatorTranslationSpec`, `OperatorConformanceSpec` | The vendored cqframework operator tests (`src/test/resources/cql-tests`) and hand cases, run as compiled SQL and compared with the reference |
| Property-based (`CONF-GATE-PROPERTY`) | `PropertyDifferentialSpec` | Generated expressions over nullable, interval and quantity values, with a fixed seed, compared with the reference |
| Whole-measure (`CONF-GATE-MEASURE`) | `SqlDifferentialSpec` and the corpus in `Corpus.scala` | Each fixture's compiled SQL, run with `spark.sql` on the optimized path, compared with the reference patient by patient |
| Scorekey (`CONF-GATE-SCOREKEY`) | `MeasureScoreSpec` | Each population define, per patient, reduced to 0 or 1 and compared with the measure's hand-written answer key |

`RefScoreSpec` (`CONF-REF-ANSWER-KEY`) runs the same answer-key comparison on the reference alone, with no
Spark, so a change to a measure's CQL, data or answer key is checked offline.

## Measure corpus

The measure gates discover the measures; none is listed in code (`CONF-MEASURE-DISCOVERY`). A measure is a
directory `src/test/resources/data/measures/<library>/` holding one `<Type>.ndjson` per FHIR resource type
and an `answer-key.json`. The answer key names the library, its version, its measurement period and its
populations (population define to population code), and gives, per patient, the value of each population
define and the reason. An optional `deviations` list declares the measure's differences from the reference, each a
define, its subjects and the reason (`CONF-REF-DEVIATION`), and optionally the `lowering` (`arrays` or `relational`) it
belongs to. The CQL lives under `src/test/resources/cql/measures/`, and the include closure is
read from the translated ELM. Adding a measure is adding its CQL and that directory.

The measures are written for this repository, with synthetic test patients. Their CQL is a copy of the example
measures in `examples/`, kept the same for now (`CONTENT-EXAMPLE-PRELOAD`). The hand-written patients are the
conformance corpus's own: `examples/` ships a synthesized population instead (`DATA-SYNTH-SMALL`). Their expected
results are worked out per patient and checked against the reference by `RefScoreSpec`.

| Measure | Includes | Patients |
|---|---|---|
| `HypertensionBPControl`: most recent blood pressure below 140/90 | `MeasureCommon` | 48 |
| `DiabetesHighOrMissingA1c`: most recent HbA1c above 9% or missing | `MeasureCommon` | 48 |
| `AdultFluImmunization`: vaccinated in the flu season, with exceptions | `MeasureCommon` | 48 |
| `ColorectalScreening`: current on screening, per-test lookbacks | `MeasureCommon` | 48 |
| `DiabetesKidneyProtection`: kidney-protective therapy days and monitoring | `ClinicalStatusHelpers`, `CommonExclusions`, `MedicationCoverage`, `PayerCategory` | 26 |
| `StatinAfterCardiacEvent`: statin start and proportion of days covered after an index event | `ClinicalStatusHelpers`, `CommonExclusions`, `MedicationCoverage`, `PayerCategory` | 21 |
| `OlderAdultPreventiveCare`: vaccines, cognition and depression follow-up, all or none | `ClinicalStatusHelpers`, `CommonExclusions`, `PayerCategory` | 23 |
| `ChildAsthmaEmergencyFollowUp`: per emergency visit, controller and follow-up | `ClinicalStatusHelpers`, `CommonExclusions`, `EmergencyEncounters`, `MedicationCoverage`, `PayerCategory` | 19 |
| `EmergencyReturnWithin72Hours`: returns per index visit, a ratio | `ClinicalStatusHelpers`, `CommonExclusions`, `EmergencyEncounters` | 12 |
| `EmergencyTimeToGlucose`: minutes to the first glucose, continuous variable | `ClinicalStatusHelpers`, `EmergencyEncounters` | 12 |

`RefScoreSpec` checks every answer key against the reference, and the engine gates check the compiler against both.
An encounter-based population is a list per patient, which the answer key reduces to 1 when it is not empty.

The measurement period is declared with no default. Both engines get it at run time as a parameter, from
the answer key (`LANG-PARAMETER`); no library's CQL is edited for a run.

The patterns a compiler fix or a plan shape depends on are small fixtures, not measures, so a measure can
change without losing them. The QICore fixtures over `src/test/resources/data/qicore/` cover a profile-only
retrieve (`FhirProfileOnlyRetrieve`), negation rationale (`FhirNegationRationale`), day-precision `during` of
an interval and of a point (`FhirDayPrecisionDuring`), age-coded onsets on the period boundaries
(`FhirAgeIntervalBoundaries`, with `AgeIntervalOracleSpec`), `low` and `high` read off an uncast choice in an `if`
chain or a `case` (`FhirChoiceIntervalBounds`, `FhirChoiceCaseDispatch`), a choice element passed to a choice
parameter and used whole (`FhirChoiceArgumentWide`), `value[x]` read off a define that holds one
resource (`FhirChoiceValueOffDefine`) and resources keyed by `beneficiary` or `patient`
(`FhirSubjectReferenceFields`). The six-arm disjunctive exclusion is `FhirDisjunctiveTemporalExists`, and the
decimal `aggregate` fold is `AggregateFold`. The aggregate functions are `AggregateFunctions`, and `Max` over a
retrieve query (the "most recent" shape) is `FhirAggregateMostRecent`. The value-set expansions the QICore
fixtures use are in `src/test/resources/data/valuesets/`.

The QICore construct fixtures over `src/test/resources/data/qicore-constructs/` cover forms published QI-Core measures
use: a timing phrase against a `let` point and a query over a fluent function's value (`FhirFluentLetTimingPoint`,
`FhirQueryOverFluentValue`, `FhirLetListReturnQuery`), a reference follow inside a nested query
(`FhirRelatedElementFluentCall`), a union define as a related source (`FhirUnionRelatedSource`), unions of two
Condition profiles (`FhirUnionProfileElement`, `FhirProfileElementInFluent`), choice elements in `sort by` and passed
to choice parameters (`FhirChoiceSortKey`, `FhirPlainToChoiceParam`), a property of a union of lists
(`FhirUnionListProperty`), uncertain durations and ages (`FhirUncertaintySingleValue`, `FhirAgeInMonths`), Task
(`FhirTaskRejected`), overloads across a linked library (`FhirOverloadPrune`), `Sum` of Decimals (`FhirSumDecimal`),
`expand` (`FhirExpandPerDay`, `FhirExpandNestedList`), an episode from the earliest dispense and supply from quantity and dosage
(`FhirEarliestDispenseEpisode`), Claim (`FhirClaimForStay`), function results in timing phrases and hour arithmetic
(`FhirFunctionResultTiming`, `FhirIncludedFunctionResults`, `FhirLetChainSize`), choices in fluent functions
(`FhirChoiceIsInFluent`, `FhirChoiceParamProfiles`), list fields of unions and of an included define
(`FhirUnionTupleListField`, `FhirCrossLibraryUnionField`), related sources that are no relation or read the enclosing
alias (`FhirNonRelationRelatedSource`, `FhirRelatedSourceOuterAlias`, `FhirWithArrayList`, `FhirHetUnionRelatedSource`),
ages added to a birth date (`FhirAgeOnsetPrevalence`), a picked resource's value (`FhirLastResourceValue`,
`FhirSingletonUnionCode`), Quantity and Ratio choices (`FhirValueQuantityMultiSource`) and `convert` and `Message` in
helpers (`FhirMessageNullBranch`). Their patients are apart from `data/qicore/`, so they move no other fixture's
answers.

The QICore measure-form fixtures over `src/test/resources/data/qicore-measure-forms/` cover forms published QI-Core
measures use: a correlated `with` whose condition has several single-alias terms (`FhirCorrelatedMultiTerm`), a sort by
a Quantity (`FhirQuantitySortKey`, with `QuantitySortUnitsSpec` over `data/quantity-sort-units/` for units that do not
convert), `same day as` on two intervals (`FhirIntervalSameAs`), an open Quantity bound (`FhirQuantityOpenBound`),
`Min` of a union as a related source (`FhirMinUnionRelated`), choice elements read as values or returned in tuples
(`FhirChoiceConceptValue`, `FhirTupleChoiceElement`, `FhirChoiceInTuple`), a list of interval tuples inside a tuple
(`FhirTupleIntervalList`), a static `is Timing` (`FhirStaticIsTiming`), the bounds of a stored interval define
(`FhirStoredWindowBounds`, `FhirPrevalenceWindowChain`), a DateTime list define as a source
(`FhirLetDateTimeUnionSource`), `exists` over a query that returns tuples (`FhirExistsTupleQuery`) and a list selector
of mixed types (`FhirMixedListSelector`). `FhirUsCoreChoiceInValueSet` reads the US Core pregnancy profile over
`data/qicore-us-core/`. `FhirRatioObservation` runs a ratio measure's observations over `data/qicore/`.
`EmptyRunSpec` runs two of these fixtures over no patients, with adaptive query execution off in its session only.

`-Dcqldatabricks.skipMeasures=true` drops the measures from the executing gates for a fast focused run.

The vendored operator tests are five files: aggregate functions, arithmetic functions, comparison
operators, logical operators and null operators. Their source and licence are in `cql-tests/attribution.md`.

A time limit fails a run when one of its statements, or the read of one define, takes longer than
`-Dcqldatabricks.maxStatementMs` (default 10,000) at corpus size (`CONF-PERF-STATEMENT-LIMIT`). With tens of patients,
Spark's planning and job overhead is most of a statement's time. A larger measure's statement that reads several value
sets takes up to about 6 s, about 4 s of it planning. A statement over the limit is planning or running far more than
its rows need. The failure names the statement. `StatementLimitSpec` covers it.

## Run time limit — `CONF-RUN-TIME-LIMIT`

No statement and no run of the harness takes longer than five minutes. `CONF-PERF-STATEMENT-LIMIT` is checked when a
statement returns, so a statement that never returns would stall the run. `RunTimeLimit.bounded` stops it instead:
when five minutes pass, it interrupts every operation of the Connect session (`interruptAll`) and the thread that
waits, and fails with what ran, how long it ran, and the cancellation it got back. A block that returns after the
limit fails the same way. The cancel stops execution, but Spark's optimizer and planner do not check for an
interrupt: a statement still planning keeps its server thread, and no client call shows when it stops. So a limit hit
also marks the session unusable, and every later statement on it fails at once (`RunTimeLimit.Unusable`), which stops
the spec. Start a fresh server before the next spec: a server whose optimizer spins may ignore `SIGTERM` and need
`SIGKILL`. Each run (`SqlDifferential.run`, `failures`, `engineResults`, `pipelineResults`,
`runGenerated`, `runThroughput`) is bounded, and first checks that the server answers. Each statement and each define
read inside it is bounded too.

A limit hit is a result, not a retry. Record the shape and the size where it stopped, and find the cause. The limit is
never raised to get a pass: `-Dcqldatabricks.runTimeLimitMs` may only lower it, which `RunTimeLimitSpec` does to show
a statement is cancelled, a statement that plans past the limit fails at it, and the server still answers on another
session. The harness never starts or stops the Connect server, since it
did not start it. The CI job has its own timeout (`timeout-minutes` in `.github/workflows/ci.yml`).

## Structure census — `CONF-GATE-STRUCTURE`

`StructureCensusSpec` lowers every corpus fixture and measure, and runs none. For each it writes one line to
`build/structure-census.txt`: stored statements, views, bytes, the largest statement, lambdas (`->`), higher-order
function calls, `cql_` UDF calls and folds. An `array_sort` with no comparator sorts natively and does not count. A fold
is one of the two lambdas the relational lowering may write, each an `aggregate` over the values in list order whose
lambda reads the running value and the next one (`StructureCensus.isFold`): Min and Max of Dates or DateTimes whose
precision can vary, CQF's left fold, and Product, the exact product from one of the operand's type. The census reports and does not assert, because the array lowering is built on lambdas and
UDFs. `-Dcqldatabricks.structureGate=true` makes an entry with a UDF call, or with a lambda or a higher-order function
call that is not a fold, fail. The census also counts regular expression calls and the `split` calls of CQL Splits
(`regex=`, `split=`). An entry with a regular expression call that is not a Split's `split` fails under either
lowering, with the flag or not (`EMIT-SQL-NO-REGEX`). CI's build job runs the census with
it under the default lowering, relational, so every entry the relational lowering lowers is checked. An entry that stores two statements with the same SQL
is listed in `build/structure-duplicates.txt`, a report: sharing them is an optimization (`ARCH-OPT-EQUAL-CUTS`). An entry it does not lower yet is reported as not lowered. A statement may take at most 25 analyzer
iterations, the bound the growth families run under.

## Growth families — `CONF-GATE-GROWTH`

`GrowthSpec` writes CQL whose size grows with N and runs it with no data, in the Unfiltered context, for N = 1, 2, 4,
8, 16 and 32: a `let` chain, lets read several times under a `where` and under a `with`, nested correlated `First`, a
list function called N times, a choice read N times, tuples holding lists N deep, and queries over one value nested N
deep. Each run sets the session's
`spark.sql.analyzer.maxIterations` to the bound. A family stops at the first N that reaches the bound, the statement
limit or the run limit, and that N is its result. Each N's statements, bytes, largest statement and times, and the
stopping N, go to `build/growth-report.txt`. The families report and do not assert, because today's lowering stops
early on several by design. `-Dcqldatabricks.growthGate=true` makes a family that stops fail. Statements or bytes that
grow more than 2.5 times when N doubles are a report line.

Under the relational lowering every family reaches N = 32 and passes the gate.

`nested-lists` and `nested-single-value` are each a column one SELECT level below the next, so a statement would be N
levels deep. The depth cut (`ARCH-STMT-CUT`) stores the levels below once a frame would pass 16 analyzer iterations.
At N = 32 `nested-lists` is 3 statements and 7,288 bytes, and `nested-single-value` is 6 statements and 8,027 bytes.
`nested-single-value` reads each level's source twice, in its null test and in its return (`LANG-QUERY`). The IR keeps
that source one node (`ARCH-IR`), so its SQL grows linearly. The array lowering writes the source as text at each
read, so its SQL doubles at each level and it stops at N = 16 on the statement limit.

`nested-lists` writes its tuple inside the define that reads it. A define's result is read back over Spark Connect,
and a value whose type is 2N levels deep fails the transport's protobuf nesting limit from N = 24 on, whatever SQL
computes it. A view of that value and a read of its path pass at N = 32.

## Warehouse planning time — `CONF-GATE-WAREHOUSE-PLAN`

A Databricks SQL warehouse can take a time to plan a statement that grows with the depth of a shape that OSS Spark plans
in a fraction of a second. A GROUP BY over a chain of levels, each reading the level below several times, is one:
in plain SQL the warehouse planned it in 3 s at 8 levels, 79 s at 10 and did not finish in five minutes at 12, while the
chain alone planned in under a second at each depth. The local gates do not show this.
`WarehousePlanTimeSpec` lowers the fixture `LetChainDepth` with the relational lowering, loads the harness's views as
tables of a scratch schema in the catalog `databricks.local.yml` names, and on that warehouse runs `EXPLAIN EXTENDED`
of each emitted statement's query, then the statement. A query that takes more than a minute to plan, or whose plan is an
error, fails. Its plain-SQL test stores the chain at 8, 10 and 12 levels and plans a GROUP BY over each stored chain. A warehouse keeps planning a statement the run
cancelled, and the statements after it wait, so the run first checks that `SELECT 1` answers within 30 s. The
run drops the scratch schema. The Databricks CLI runs each statement, so the run handles no credential.
`./gradlew :compiler:conformance:warehousePlanGate` runs it against the local Connect server; the default test task
leaves it out.

## Reference SQL — `CONF-REFERENCE-SQL`

`src/test/resources/reference-sql/` holds hand-written Spark SQL for four defines of the stress measure
`StressPatterns`: a correlated `Last`, a per-visit fourteen-step `let` chain, a function called twelve times and a tuple of nested lists. Each
file is written from the measure's CQL and the CQL, FHIR and QI-Core specifications. None copies or adapts SQL either
lowering emits. `ReferenceSqlSpec` runs each file over the measure's data, compares its value for each patient with
the CQF reference, and writes its statements and bytes to `build/reference-sql.txt`. The compiler's statements and
bytes for the same define are reported against twice the file's, a budget and not a gate. The spec records the numbers.
Its Spark tests skip without a Connect server. Its offline check, that no file holds a lambda, a higher-order call or a
UDF call, runs on every build.

## No optimizations — `CONF-GATE-NO-OPTIMIZATIONS`

`NoOptimizationsDifferentialSpec` runs every corpus entry as `SqlDifferentialSpec` does, under the relational lowering
with the optimization list empty (`ARCH-OPTIMIZATION-OPTIONAL`). Every entry must give the reference's answers and stay
within every limit. A failure is counted under its own ratchet key, `no-optimizations:<library>`. The spec cancels
under the array lowering, which has no optimization list.

## Run cleanup — `CONF-RUN-CLEANUP`

The tests store barriers as tables (`DATA-MATERIALIZE-STORAGE`, `materialize.as = table`), in a schema of the test
JVM's own (`SparkConnect.barrierSchema`). A table outlives the session that made it. So every differential run
removes the objects it creates once it has collected and dumped them, whether it passed or failed
(`SqlDifferential.withCleanup`): it drops each table and view, last first. When the JVM exits it drops its schema and
releases its Connect session. Without this, one measure run left about 8 GB of query plans on a local server with the
default 12 GB heap, and the next run spent its time in garbage collection. `RunCleanupSpec` covers it.

## Golden snapshots — `CONF-GOLDEN-PLAN`

Golden snapshots catch structural changes that keep results the same. `harness/Golden.scala` parses the
golden and the actual into `(depth, label)` lines and compares them. Whitespace and line endings don't
matter. Labels are case-sensitive.

The golden files are in `src/test/resources/golden/<fixture>/`. Today there are two, both IR trees:
`FhirNumerator.optimized.ir.txt` and `TrivialBoolean.ir.txt`. The emitted SQL is not snapshot-tested.

`-Dcqldatabricks.blessPlans=true` writes the new artifact to the dump directory, never to `src/`. Review it
and move it into the golden directory by hand.

## Every subject — `CONF-REF-EVERY-SUBJECT`

The reference evaluates every subject a run gives it. A subject it cannot evaluate fails the run, naming the subject
and the error (`GroundTruthRunner.ReferenceSubjectsFailed`). So a fixture cannot pass while it checks fewer patients
than it claims. Every caller of the reference applies this rule, the scale harnesses included.
`ReferenceEverySubjectSpec` covers it.

## Fixture scale data — `CONF-SCALE-FIXTURE-DATA`

`FixtureScaleSpec` runs each fixture over its own data directory, `data/fhir`, `data/qicore` or
`data/qicore-constructs`, replicated with new
ids (`ScaleData`). It takes the directory from the fixture's data provider and rebuilds that provider over the copy,
so the data views keep their shapes and root columns. The terminology and the reference's expansions are the
fixture's own, since value sets hold no patient ids. A declared deviation (`CONF-REF-DEVIATION`) for a subject is
given to every replica of that subject, and the scale run compares results as the differential does. A fixture at
scale differs from its differential run only in the number of patients. One test in `FixtureScaleSpec` checks this
at factor 2 on every run. The sweep itself runs only with `-Dcqldatabricks.scale=true`.

## Comparing a FHIR Quantity

The reference returns a choice `as Quantity` under the FHIR model as a FHIR Quantity. The compiler publishes the
System Quantity FHIRHelpers 4.0.1 ToQuantity makes of it (`LANG-CHOICE-MODEL`). The differential compares the
reference's value in that form, `{value, unit}`, with the unit its `code`, else its `unit`, as ToCalendarUnit maps it
(`JsonNormalize`). A FHIR Quantity ToQuantity does not read, one with a comparator or another system, renders as before
and does not compare equal.

## Declared deviations — `CONF-REF-DEVIATION`

The reference is the oracle. A difference from it is allowed only when declared on the fixture with a
reason (`Differential.Case.deviations`). A measure declares its own in its `answer-key.json`. Examples:

- String equivalence normalizes whitespace, as the spec says. CQF 4.8.0 does not
  ([language-semantics.md](language-semantics.md) section 1.1).
- The order of an unsorted query result. Neither engine owes an order. `Differential.OrderOnly(define)`
  accepts only a permutation of the same elements, so a real value change still fails.
