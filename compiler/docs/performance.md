# Performance notes

The size and run time of the SQL the compiler emits for the ten example measures, and how to measure them again. The
numbers are measurements at the commits named. Each section says how to rerun it.

## 1. Size of the SQL

Each measure's script lowered and not run (`StructureCensusSpec`, `CONF-GATE-STRUCTURE`), at `097b939a`. "Stored" is
the stored statements, "Bytes" the script's text, "Largest" its largest statement. The relational lowering writes no
lambda and calls no `cql_*` function, but for the fold that takes the Min or Max of Dates or DateTimes
(`EMIT-SQL-RELATIONAL`).

| Measure | Relational stored | Relational bytes | Relational largest | Arrays stored | Arrays bytes | Arrays largest | Arrays lambdas | Arrays UDF calls |
|---|---|---|---|---|---|---|---|---|
| `AdultFluImmunization` | 14 | 58,853 | 8,919 | 7 | 58,410 | 31,465 | 9 | 54 |
| `ChildAsthmaEmergencyFollowUp` | 50 | 313,145 | 42,277 | 20 | 373,261 | 134,001 | 250 | 70 |
| `ColorectalScreening` | 26 | 128,271 | 15,068 | 15 | 97,212 | 12,411 | 18 | 89 |
| `DiabetesHighOrMissingA1c` | 21 | 86,995 | 15,068 | 14 | 58,176 | 12,411 | 14 | 45 |
| `DiabetesKidneyProtection` | 103 | 897,517 | 45,857 | 57 | 1,458,039 | 155,042 | 209 | 1,098 |
| `EmergencyReturnWithin72Hours` | 42 | 208,090 | 26,697 | 17 | 201,151 | 82,828 | 214 | 57 |
| `EmergencyTimeToGlucose` | 26 | 204,407 | 42,515 | 10 | 153,831 | 85,392 | 281 | 17 |
| `HypertensionBPControl` | 32 | 140,336 | 15,921 | 17 | 91,251 | 16,106 | 39 | 67 |
| `OlderAdultPreventiveCare` | 92 | 601,605 | 45,721 | 55 | 799,123 | 97,722 | 89 | 575 |
| `StatinAfterCardiacEvent` | 94 | 778,696 | 46,591 | 53 | 1,029,332 | 107,319 | 165 | 930 |

The relational lowering stores more statements: each cut is one (`ARCH-STMT-CUT`). Its largest statement is smaller
in every measure but `ColorectalScreening` and `DiabetesHighOrMissingA1c`.

To rerun: `./gradlew :compiler:conformance:test --tests com.databricks.cql.it.StructureCensusSpec
-Dcqldatabricks.structureGate=true` writes `compiler/conformance/build/structure-census.txt`. Add
`-Dcqldatabricks.lowering=arrays` for the array lowering. The run needs the local Spark Connect server
(`testing-and-conformance.md`).

## 2. Growth

Each generated family of size N lowers and runs inside the analyzer bound and the time limit up to N = 32
(`GrowthSpec`, `CONF-GATE-GROWTH`). At N = 32 under the relational lowering, at `097b939a`:

| Family | Statements | Bytes | Largest |
|---|---|---|---|
| `let-chain` | 3 | 1,810 | 1,271 |
| `shared-where` | 6 | 9,156 | 3,955 |
| `shared-with` | 7 | 11,668 | 4,266 |
| `nested-first` | 65 | 57,196 | 2,490 |
| `function-calls` | 3 | 21,623 | 21,084 |
| `choice-reads` | 4 | 3,630 | 2,409 |
| `nested-lists` | 3 | 7,288 | 3,828 |
| `nested-single-value` | 6 | 8,027 | 3,427 |

To rerun: `GrowthSpec` with `-Dcqldatabricks.growthGate=true` writes `build/growth-report.txt`.

## 3. Run time on local Spark

Each measure on the local Spark Connect server (Spark 4.1.2, one laptop), its synthetic patients replicated with new
ids (`ScaleData`, `CONF-SCALE-FIXTURE-DATA`), at `9bc6eb25`. "Run" executes every statement and counts each stored
one. Two runs of one measure vary by up to 18 s on this machine.

| Measure | Patients | Arrays run | Relational run | Ratio |
|---|---|---|---|---|
| `AdultFluImmunization` | 96,000 | 20.0 s | 28.9 s | 1.45 |
| `ChildAsthmaEmergencyFollowUp` | 95,000 | 62.0 s | 78.9 s | 1.27 |
| `ColorectalScreening` | 96,000 | 27.9 s | 45.3 s | 1.63 |
| `DiabetesHighOrMissingA1c` | 96,000 | 29.8 s | 40.3 s | 1.35 |
| `DiabetesKidneyProtection` | 98,800 | 135.8 s | 169.9 s | 1.25 |
| `EmergencyReturnWithin72Hours` | 96,000 | 62.2 s | 93.5 s | 1.50 |
| `EmergencyTimeToGlucose` | 96,000 | 38.5 s | 55.0 s | 1.43 |
| `HypertensionBPControl` | 96,000 | 31.8 s | 49.8 s | 1.57 |
| `OlderAdultPreventiveCare` | 98,900 | 104.3 s | 143.7 s | 1.38 |
| `StatinAfterCardiacEvent` | 105,000 | 119.7 s | 135.8 s | 1.13 |

The two lowerings agree on every population of every measure, the members' checksum included.

To rerun: `MeasureScaleSpec` with `-Dcqldatabricks.scale=true`, `-Dcqldatabricks.scaleMeasure=<measure>` and
`-Dcqldatabricks.scaleFactors=<factor>`. It appends each run to `build/measure-scale.txt`.

## 4. Run time on a SQL warehouse

A Large serverless Pro SQL warehouse, one cluster, at `53849113` (`EmergencyReturnWithin72Hours` relational again at
`097b939a`). Each measure's base rows were replicated in a scratch schema to about 1,000,000 patients, with the
relabel `ScaleData` uses, and checked against it by row count and checksum at factor 3. The statements ran as the
client runs them on a warehouse, at most four at a time (`RUN-CLIENT-PARALLEL-DEFINES`), under a 300 s statement
limit and a 300 s run limit.

| Measure | Patients | Arrays run | Relational run | Ratio |
|---|---|---|---|---|
| `AdultFluImmunization` | 960,000 | 48.0 s | 37.9 s | 0.79 |
| `ChildAsthmaEmergencyFollowUp` | 950,000 | 200.5 s | failed once, see below | |
| `ColorectalScreening` | 960,000 | 44.8 s | 57.3 s | 1.28 |
| `DiabetesHighOrMissingA1c` | 960,000 | 54.6 s | 64.5 s | 1.18 |
| `DiabetesKidneyProtection` | 988,000 | 301.9 s | 296.7 s | 0.98 |
| `EmergencyReturnWithin72Hours` | 960,000 | 202.6 s | over the limit, 303.5 s | |
| `EmergencyTimeToGlucose` | 960,000 | 171.9 s | 182.4 s | 1.06 |
| `HypertensionBPControl` | 960,000 | 52.8 s | 118.1 s | 2.24 |
| `OlderAdultPreventiveCare` | 989,000 | 197.2 s | 299.5 s | 1.52 |
| `StatinAfterCardiacEvent` | 1,050,000 | 175.8 s | 222.5 s | 1.27 |

"Run" is the statements and the population counts. The run limit applies to the statements.

- `ChildAsthmaEmergencyFollowUp` relational failed once on a lost temporary view of the patients. The same export ran
  at factor 3 in 82.1 s.
- `EmergencyReturnWithin72Hours` relational passes the run limit by 3.5 s. Its longest chain of statements is 265 s
  before its last three. The depth cut (`ARCH-STMT-CUT`) splits `Initial Population` into four statements, which adds
  about 30 s to that chain at this size.

The warehouse runs are not scripted in this repository. They used the statements of `SqlDifferential.runThroughput`
exported from a local run.

## 5. Notebook run time

The example notebooks run on serverless in the deployed workspace (`scripts/test.sh integration`). At `53849113`,
`05_data_and_knowledge_resolution` took 335 s and `08_clinical_research` 411 s, the longest. Most of notebook 08's time
is its 500 bootstrap fits in Python, 150 s to 215 s under either lowering. Its CQL result is read four times, and each
read runs the define's plan again, about twice as slow under the relational lowering.
