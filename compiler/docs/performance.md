# Performance notes

The size and run time of the SQL the compiler emits for the ten example measures, and how to measure them again. The
numbers are measurements at the commits named. Each section says how to rerun it.

## 1. Size of the SQL

Each measure's script lowered and not run (`StructureCensusSpec`, `CONF-GATE-STRUCTURE`), at `097b939a`. "Stored" is
the stored statements, "Bytes" the script's text, "Largest" its largest statement. The lowering writes no lambda, but
for the two folds (`EMIT-SQL-RELATIONAL`).

| Measure | Stored | Bytes | Largest |
| --- | --- | --- | --- |
| `AdultFluImmunization` | 14 | 58,853 | 8,919 |
| `ChildAsthmaEmergencyFollowUp` | 50 | 313,145 | 42,277 |
| `ColorectalScreening` | 26 | 128,271 | 15,068 |
| `DiabetesHighOrMissingA1c` | 21 | 86,995 | 15,068 |
| `DiabetesKidneyProtection` | 103 | 897,517 | 45,857 |
| `EmergencyReturnWithin72Hours` | 42 | 208,090 | 26,697 |
| `EmergencyTimeToGlucose` | 26 | 204,407 | 42,515 |
| `HypertensionBPControl` | 32 | 140,336 | 15,921 |
| `OlderAdultPreventiveCare` | 92 | 601,605 | 45,721 |
| `StatinAfterCardiacEvent` | 94 | 778,696 | 46,591 |

Each cut is one stored statement (`ARCH-STMT-CUT`).

To rerun: `./gradlew :compiler:conformance:test --tests com.databricks.cql.it.StructureCensusSpec
-Dcqldatabricks.structureGate=true` writes `compiler/conformance/build/structure-census.txt`. The run needs the local Spark Connect server
(`testing-and-conformance.md`).

## 2. Growth

Each generated family of size N lowers and runs inside the analyzer bound and the time limit up to N = 32
(`GrowthSpec`, `CONF-GATE-GROWTH`). At N = 32, at `097b939a`:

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

| Measure | Patients | Run |
| --- | --- | --- |
| `AdultFluImmunization` | 96,000 | 28.9 s |
| `ChildAsthmaEmergencyFollowUp` | 95,000 | 78.9 s |
| `ColorectalScreening` | 96,000 | 45.3 s |
| `DiabetesHighOrMissingA1c` | 96,000 | 40.3 s |
| `DiabetesKidneyProtection` | 98,800 | 169.9 s |
| `EmergencyReturnWithin72Hours` | 96,000 | 93.5 s |
| `EmergencyTimeToGlucose` | 96,000 | 55.0 s |
| `HypertensionBPControl` | 96,000 | 49.8 s |
| `OlderAdultPreventiveCare` | 98,900 | 143.7 s |
| `StatinAfterCardiacEvent` | 105,000 | 135.8 s |

To rerun: `MeasureScaleSpec` with `-Dcqldatabricks.scale=true`, `-Dcqldatabricks.scaleMeasure=<measure>` and
`-Dcqldatabricks.scaleFactors=<factor>`. It appends each run to `build/measure-scale.txt`.

## 4. Run time on a SQL warehouse

A Large serverless Pro SQL warehouse, one cluster, at `53849113` (`EmergencyReturnWithin72Hours` again at
`097b939a`). Each measure's base rows were replicated in a scratch schema to about 1,000,000 patients, with the
relabel `ScaleData` uses, and checked against it by row count and checksum at factor 3. The statements ran as the
client runs them on a warehouse, at most four at a time (`RUN-CLIENT-PARALLEL-DEFINES`), under a 300 s statement
limit and a 300 s run limit.

| Measure | Patients | Run |
| --- | --- | --- |
| `AdultFluImmunization` | 960,000 | 37.9 s |
| `ChildAsthmaEmergencyFollowUp` | 950,000 | failed once, see below |
| `ColorectalScreening` | 960,000 | 57.3 s |
| `DiabetesHighOrMissingA1c` | 960,000 | 64.5 s |
| `DiabetesKidneyProtection` | 988,000 | 296.7 s |
| `EmergencyReturnWithin72Hours` | 960,000 | over the limit, 303.5 s |
| `EmergencyTimeToGlucose` | 960,000 | 182.4 s |
| `HypertensionBPControl` | 960,000 | 118.1 s |
| `OlderAdultPreventiveCare` | 989,000 | 299.5 s |
| `StatinAfterCardiacEvent` | 1,050,000 | 222.5 s |

"Run" is the statements and the population counts. The run limit applies to the statements.

- `ChildAsthmaEmergencyFollowUp` failed once on a lost temporary view of the patients. The same export ran
  at factor 3 in 82.1 s.
- `EmergencyReturnWithin72Hours` passes the run limit by 3.5 s. Its longest chain of statements is 265 s
  before its last three. The depth cut (`ARCH-STMT-CUT`) splits `Initial Population` into four statements, which adds
  about 30 s to that chain at this size.

The warehouse runs are not scripted in this repository. They used the statements of `SqlDifferential.runThroughput`
exported from a local run.

## 5. Notebook run time

The example notebooks run on serverless in the deployed workspace (`scripts/test.sh integration`). At `53849113`,
`05_data_and_knowledge_resolution` took 335 s and `08_clinical_research` 411 s, the longest. Most of notebook 08's time
is its 500 bootstrap fits in Python, 150 s to 215 s. Its CQL result is read four times, and each read runs the
define's plan again.
