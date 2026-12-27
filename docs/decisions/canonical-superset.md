# A canonical model that is a superset

Status: settled (`DEC-CANONICAL-SUPERSET`). It sets `DATA-CANONICAL-MODEL`, `DATA-CANONICAL-PROMOTE` and
`DATA-CANONICAL-PROJECTION`, in the [compiler registry](../../compiler/docs/requirements.md). How the example model
works is in [canonical-model.md](../../compiler/docs/canonical-model.md). The example model is a proof point, not a
proposed standard.

## Problem

Organizations receive some data as FHIR and some in other formats, and keep it in one store. Measures read FHIR,
research reads models like OMOP, and analysts want flat tables. If the store is one of those models, every other use
maps out of it, and back where a use needs what the store dropped. A mapping that can't be reversed loses facts,
and a measure that reads a lost fact gives a different answer.

## What the design respects

| Constraint | Answer |
|---|---|
| The engine reads the data contract, and the compiler doesn't change for a data model (`BIND-CONTRACT`) | The store's FHIR view is the contract as it is: `patient_id` and `resource` |
| A wrong answer is worse than no answer (`CORE-FAITHFULNESS`) | The store keeps every fact, so no use is answered from a copy that lost one |
| A mapping that loses a fact is refused, not trusted (`BIND-VIEWDEF-CHECK`) | Nothing reads a derived column back, so no derived column needs a reversal rule |
| Analysts query flat columns | The store promotes the columns they ask about, with one meaning per name across types |

## What was measured

Measured locally on the 10,000 synthetic example patients and the 10 example measures, for the period 2026, and
at 1,000,000 synthetic patients per measure on a SQL warehouse, where a row says so.

| Question | Result |
|---|---|
| How wide is a flat model that keeps what the 10 measures read, reversibly? | 557 columns over 10 ViewDefinitions. Every list needs its position and a presence column, every choice each form, every date its FHIR text. With them, all 10 measures run and give the FHIR answer for every patient |
| How much of that does OMOP CDM 5.4 hold? | 17 columns exactly, and 42 with a loss. Cut to OMOP's columns, 0 of 10 measures can run. With extension columns beside OMOP, all 10 run only when about 540 of the 557 columns are extensions |
| Does a store that keeps the resource give the FHIR answer? | Yes. Every stored resource equals its source in all 25 types the compiler models (14 of them from a few synthetic resources each, since the example data holds none), and all 10 measures give the same answer over the store's FHIR views alone as over FHIR, with 0 differences in every population. At 1,000,000 patients per measure on a SQL warehouse, every subject's answer in every population of all 10 measures equals the expected answer over the store's FHIR views, as it does over FHIR |
| Are its flat columns good enough for analytics? | Three of the measures' own questions in plain SQL over the flat columns ("Has Diabetes", "HbA1c Tests In Period", "Colonoscopy Within 10 Years") give the same patients as CQL: 1,825, 1,736 and 2,480 |
| Does OMOP derived from it work? | 14 CDM tables as views, with no required column empty, no duplicate key and no orphan row. Diabetes prevalence by sex over them totals 1,825, the CQL answer |
| What does the engine run over it? | The same plan as over FHIR: 337 plan lines and 12 aggregates for "Has Diabetes". Over the flat tables, rebuilt, the same define is 734 lines and 44 aggregates |
| What does it cost? | 1.86 times the space of the FHIR tables alone, in local Parquet, and the build takes 8 seconds. At 1,000,000 patients per measure: 2.40 times the space of the FHIR tables (934 MB against 390 MB over the 10 data sets), 65 to 126 seconds to build each on serverless compute, and the 10 measures take 1,381 seconds over the store against 1,336 over FHIR, 3 percent more, each measure run once |
| Do the analytics and OMOP views hold up at that size? | Over each 1,000,000-patient store, the 9 OMOP views have no required column empty, no duplicate key, no orphan person and no local concept id collision. An analytics query over the `event` view and a research query over the OMOP views each answer in 0.6 to 1.3 seconds |

## Options

| Option | For | Against |
|---|---|---|
| OMOP is the store, and FHIR is rebuilt from it | One research model | OMOP has no place for status, records of things that didn't happen, choice forms or codings beyond one. 0 of 10 measures run |
| OMOP plus extension columns | Research tools read the standard part | The extensions carry FHIR beside OMOP: about 540 of 557 columns |
| Flat ViewDefinition tables are the store, made reversible | Flat, and the client checks each measure | 557 columns for 10 measures, and each new measure can widen them. The engine regroups each list at run time |
| A superset: keep the resource, derive flat columns, and project every use as a view | Lossless by construction. The engine reads it as FHIR. Flat columns can be as simple as analytics wants | Facts are stored twice, the resource and the flat columns |

## Decision

The store is a superset (`DATA-CANONICAL-MODEL`): each row keeps its source record, the FHIR resource, beside the
columns ViewDefinitions derive from it one way (`DATA-CANONICAL-PROMOTE`). Every use is a view over it
(`DATA-CANONICAL-PROJECTION`): FHIR for the engine, an `event` view for analysts, OMOP for research. The store drops
no row, and a projection filters what its use doesn't count.

The architecture still takes any store. A customer's own tables work when their view onto the contract meets the
measures' data requirements, and flat tables bind through their ViewDefinitions when those are reversible for the
measure (`DEC-VIEWDEF-BINDING`). The example shows why a store that keeps the original is the simplest way to meet
every use at once.

## What this doesn't cover

- Sources other than FHIR. Such a source would keep its own record, build `resource` where it can, and leave a fact
  it never had null; a check per measure that the rows hold what it reads is not built.
- The OMOP standard vocabulary, which is licensed. The example's OMOP views hold local concept ids.
- A Medication resource read through `medicationReference`. Four measures retrieve Medication, and the store has a
  `medication` table for it, but no data set measured holds a Medication.
- Repeated timings. Each measure ran once over each source, and a warm warehouse can move a run by several
  seconds.
