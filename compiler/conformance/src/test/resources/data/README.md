# The Conformance Corpus

This directory holds the ground truth for whether a measure computes the right population. Every file here is synthetic. There are no real patients and no PHI.

## Provenance

Every file here is written for this repository: the patients, the value-set expansions, and the expected results. None is taken from published measure content. The patients follow the data contract that the retrieve path reads ([data-contract.md](../../../../../../docs/data-contract.md)).

`measures/` holds one directory per measure, named for its library. The measure gates find them there (`CONF-MEASURE-DISCOVERY`), as [conformance.md](../../../../../docs/conformance.md) describes.

| Directory | Measure | Patients |
|---|---|---|
| `measures/HypertensionBPControl/` | Adults with hypertension whose most recent blood pressure is below 140/90 | 48 |
| `measures/DiabetesHighOrMissingA1c/` | Adults with diabetes whose most recent HbA1c is above 9% or missing | 48 |
| `measures/AdultFluImmunization/` | Adults seen in the flu season who were vaccinated in it | 48 |
| `measures/ColorectalScreening/` | Adults 45 to 75 current on colorectal cancer screening | 48 |
| `measures/DiabetesKidneyProtection/` | Adults with diabetes and kidney disease on kidney-protective therapy and monitored | 26 |
| `measures/StatinAfterCardiacEvent/` | Adults on a statin after a heart attack, unstable angina, or revascularization | 21 |
| `measures/OlderAdultPreventiveCare/` | Adults 65 and older with preventive care complete | 23 |
| `measures/ChildAsthmaEmergencyFollowUp/` | Asthma emergency visits by patients 5 to 17 with a controller and a follow-up | 19 |
| `measures/EmergencyReturnWithin72Hours/` | Returns within 72 hours of an emergency visit that ended at home | 12 |
| `measures/EmergencyTimeToGlucose/` | Minutes to the first glucose for altered mental status | 12 |
| `measures/StressPatterns/` | Stress shapes for the lowering, not a published measure | 12 |

Each measure has an `answer-key.json`. It names the measure, its version, its measurement period, and its populations. For each patient, it gives the value of each population define (1 for true, 0 for false or null) and the reason. An optional `deviations` list declares where the SQL differential accepts a value that differs from the reference (`CONF-REF-DEVIATION`). `RefScoreSpec` checks each key against the Java CQF reference (`CONF-REF-ANSWER-KEY`), and `MeasureScoreSpec` checks it against the engine (`CONF-GATE-SCOREKEY`).

The CQL for the ten example measures, and their `valueset-*.ndjson` expansions, are copies of the measures in `examples/` (`CONTENT-EXAMPLE-PRELOAD`). The copies are changed in step by hand, and nothing reads one copy from the other, so they can diverge. The hand-written patients and answer keys here are this corpus's own. `examples/` ships a synthesized population with no expected results instead (`DATA-SYNTH-EXAMPLE`).

## Layout

| Path | What it holds |
|---|---|
| `measures/<library>/` | One `<Type>.ndjson` per FHIR resource type, and the measure's `answer-key.json` |
| `valuesets/valueset-cql-test-<name>.ndjson` | The expansion of one value set that a fixture uses, as `{valueset_id, system, code, display}` rows in the synthetic code system |
| `valuesets/valueset-<name>.ndjson` | The expansion of one example value set, copied from `examples/valuesets/` |
| `qicore/` | The patients of the small QI-Core fixtures |
| `qicore-constructs/` | The patients of the construct fixtures: fluent functions written as queries, reference follows, union defines, and choice elements in `sort by`. Kept apart from `qicore/` so that they move no other fixture's answers |
| `qicore-prevalence/` | The patients of `FhirPrevalenceOrEffective`. Kept apart from `qicore-constructs/` because the CQF reference raises on a Range onset that another fixture's choice helper reads |
| `qicore-shapes/` | The patients of the fixtures that pin the stress measure's shapes: a Period with no end, a Period with no start that overlaps another, and a CodeableConcept compared with a Code |
| `qicore-measure-forms/` | The patients of the QI-Core measure-form fixtures, one resource per line in id order. CQF returns an unsorted retrieve in file order, and the engine returns it in id order |
| `qicore-us-core/` | The patients of `FhirUsCoreChoiceInValueSet`. Kept apart because CQF raises on an observation with no profile there |
| `quantity-sort-units/` | The patients of `QuantitySortUnitsSpec`, whose units don't convert. CQF refuses to compare them, so the engine reads them alone |
| `fhir/` | A small general-purpose data set for operator and language tests |

## Terminology

The `qicore/` and `qicore-constructs/` data and the `valueset-cql-test-*` expansions use the synthetic code system `http://example.org/fhir/CodeSystem/cql-test` for every clinical code. The QI-Core patients' encounter classes, condition statuses, categories, observation categories, and units use HL7 terminology and UCUM codes. The example measure copies use codes from ICD-10-CM, ICD-10-PCS, HCPCS Level II, RxNorm, CVX, the Source of Payment Typology, HL7 terminology, LOINC, and SNOMED CT, under their licenses (see [NOTICE.md](../../../../../../NOTICE.md)). They also use local codes in `http://example.org/fhir/CodeSystem/local-codes` (`CONTENT-EXAMPLE-STANDARDS`).

The `fhir/` data refers to a few standard codes (SNOMED CT, LOINC, RxNorm, UCUM, and HL7 code systems), used solely to exercise logic against synthetic patients. This directory is not a terminology distribution. No code system is reproduced in whole or in part. Value-set definitions are not vendored. Only the expansions that each test needs are here.
