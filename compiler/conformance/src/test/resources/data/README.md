# The conformance corpus — what this data is and where it came from

Ground truth for "does this measure compute the right population." Every file here is **synthetic**.
There are no real patients and no PHI.

## Provenance

Every file here is written for this repository: the patients, the value-set expansions and the expected
results. None is taken from published measure content. The patients are on the on-disk contract this
repository's retrieve path reads (see [data-format.md](../../../../../docs/data-format.md)).

`measures/` holds one directory per measure written for this repository, named for its library. The
measure gates find them there (`CONF-MEASURE-DISCOVERY`):

| Directory | Measure | Patients |
|---|---|---|
| `measures/HypertensionBPControl/` | Adults with hypertension whose most recent blood pressure is below 140/90 | 48 |
| `measures/DiabetesHighOrMissingA1c/` | Adults with diabetes whose most recent HbA1c is above 9% or missing | 48 |
| `measures/AdultFluImmunization/` | Adults seen in the flu season who were vaccinated in it | 48 |
| `measures/ColorectalScreening/` | Adults 45 to 75 current on colorectal cancer screening | 48 |
| `measures/DiabetesKidneyProtection/` | Adults with diabetes and kidney disease on kidney-protective therapy and monitored | 26 |
| `measures/StatinAfterCardiacEvent/` | Adults on a statin after a heart attack, unstable angina or revascularization | 21 |
| `measures/OlderAdultPreventiveCare/` | Adults 65 and older with preventive care complete | 23 |
| `measures/ChildAsthmaEmergencyFollowUp/` | Asthma emergency visits by patients 5 to 17 with a controller and follow-up | 19 |
| `measures/EmergencyReturnWithin72Hours/` | Returns within 72 hours of an emergency visit that ended at home | 12 |
| `measures/EmergencyTimeToGlucose/` | Minutes to the first glucose for altered mental status | 12 |

Their CQL (and the libraries they include) in `cql/measures/` and the
`valueset-*.ndjson` expansions are copies of the example measures in `examples/` (`CONTENT-EXAMPLE-PRELOAD`),
kept the same for now and changed in lock step, by hand. Nothing reads one copy from the other, so they can
diverge later. The hand-written patients in each directory and their answer keys are the corpus's own:
`examples/` ships a synthesized population with no expected results instead (`DATA-SYNTH-SMALL`).

Each has an `answer-key.json`. It names the measure, its version, its measurement period
and its populations (population define to population code), and gives, for each patient, the value of each
population define (1 true, 0 false or null) and why. An optional `deviations` list declares where the SQL differential
accepts a different value from the reference: a define, its subjects and the reason (`CONF-REF-DEVIATION`). `RefScoreSpec` checks each key against the Java CQF
reference (`CONF-REF-ANSWER-KEY`) and `MeasureScoreSpec` against the engine (`CONF-GATE-SCOREKEY`).

## Layout

| Path | What it is |
|---|---|
| `measures/<library>/` | One `<Type>.ndjson` per FHIR resource type, and the measure's `answer-key.json`. |
| `valuesets/valueset-cql-test-<name>.ndjson` | The expansion of one value set used by a fixture: `{valueset_id, system, code, display}` rows in the synthetic code system. |
| `valuesets/valueset-<name>.ndjson` | The expansion of one example measure value set, copied from `examples/valuesets/`. |
| `qicore/` | The small QICore fixtures' patients (profile-only retrieve, negation rationale, day-precision `during`, age-coded onsets, abatements of each `abatement[x]` type, `value[x]` off a define, `Coverage` and `Immunization` keyed by `beneficiary` and `patient`, visits for a measure observation). |
| `qicore-constructs/` | The QICore construct fixtures' patients (fluent functions written as queries over one value, reference follows to `Location`, union defines and unions of two Condition profiles, choice elements in `sort by`, Task keyed by `for`, partial birth dates for ages in months and hours, stays to `expand`, medication dispenses and Claims), apart from `qicore/` so they move no other fixture's answers. |
| `qicore-prevalence/` | The patients of `FhirPrevalenceOrEffective` (conditions with onset and abatement members of every kind, a Range onset among them, and observations with effective members), apart from `qicore-constructs/` because the CQF reference raises on a Range onset read by another fixture's choice helper. |
| `qicore-shapes/` | The patients of the fixtures that pin the stress measure's shapes (a Period with no end, a Period with no start that overlaps another, a CodeableConcept compared with a Code), apart from `qicore/` so they move no other fixture's answers. |
| `qicore-measure-forms/` | The patients of the QICore measure-form fixtures (visits, orders, screening results, conditions of two profiles, medication requests and administrations, deaths), one resource per line in id order, since CQF returns an unsorted retrieve in file order and the engine in id order. |
| `qicore-us-core/` | The patients of `FhirUsCoreChoiceInValueSet` (pregnancy status observations of the US Core profile only), apart from `qicore-measure-forms/` because CQF raises on an observation of no profile there. |
| `quantity-sort-units/` | The patients of `QuantitySortUnitsSpec`: results whose units do not convert, which CQF refuses to compare, read by the engine alone. |
| `fhir/` | A small general-purpose data set for operator and language tests, not tied to one measure. |

## Terminology

The `qicore/` and `qicore-constructs/` data and the `valueset-cql-test-*` expansions use the synthetic code system `http://example.org/fhir/CodeSystem/cql-test` for every clinical code. The QICore patients' encounter classes, condition statuses and categories, observation categories and units use HL7 terminology and UCUM codes. The example measure copies use codes
from ICD-10-CM, ICD-10-PCS, HCPCS Level II, RxNorm, CVX, the Source of Payment Typology, HL7 terminology, and LOINC
and SNOMED CT under their licenses (`NOTICE.md`), and
local codes in `http://example.org/fhir/CodeSystem/local-codes` (`CONTENT-EXAMPLE-STANDARDS`). The `fhir/` data references a few standard codes (SNOMED CT, LOINC, RxNorm, UCUM and HL7 code systems),
used **solely to exercise logic against synthetic patients**. This directory is **not a terminology
distribution**: no code system is reproduced in whole or in part.

**Value set definitions are not vendored.** Only the expansions each test needs are here.
