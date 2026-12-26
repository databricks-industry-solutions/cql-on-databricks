# examples — notebooks and content

An index page, `00_start_here`, and the example notebooks beside it, numbered in reading order: `01` to `06` for
learning the client, then the scenarios, `07_quality_measurement`, `08_clinical_research`, `09_sql_on_fhir_views` and `10_omop_from_sql_on_fhir`. They are published to
`/Shared/cql_databricks/examples` in your workspace under the same names, and the index page links to each.

The content directories are **your responsibility in a real deployment** — not part of the product:

```
measures/     the CQL — example measures, the helper libraries they include, and FHIRHelpers
valuesets/    the example value sets the measures use
data/         a FHIR NDJSON dataset of 10,000 synthetic patients
omop/         SQL on FHIR ViewDefinitions and a mapping from their tables to OMOP CDM tables
```

The deploy loads all three into the default environment, as tables and as files in its `files` volumes
(`CONTENT-EXAMPLE-PRELOAD`). Only the `.cql` libraries in `measures/` are also published beside the notebooks, which read them as a
workspace folder of libraries (`SVC-EXAMPLE-KNOWLEDGE`). The deploy loads OMOP CDM tables from the data through
`omop/`, into the `omop` schema, and copies `omop/` into that schema's `files` volume for notebook 10
(`BIND-VIEWDEF-OMOP`).

## measures/

Ten example quality measures in the shape of published FHIR quality measures (`CONTENT-EXAMPLE-STANDARDS`): QI-Core
6.0.0, a measurement period passed in at run time, exclusions and exceptions. Each has a `.cql` and a
`.measure.json`:

| Library | What it computes | Scoring and basis | Better |
|---|---|---|---|
| `HypertensionBPControl` | Adults 18–85 with hypertension whose most recent blood pressure in the period is below 140/90 mmHg | Proportion, patient | Higher |
| `DiabetesHighOrMissingA1c` | Adults 18–75 with diabetes whose most recent HbA1c is above 9%, has no result, or was not done | Proportion, patient | Lower |
| `AdultFluImmunization` | Adults seen in the flu season who were vaccinated in it; declined or contraindicated vaccines are exceptions | Proportion, patient | Higher |
| `ColorectalScreening` | Adults 45–75 current on colorectal cancer screening, each test with its own lookback | Proportion, patient | Higher |
| `DiabetesKidneyProtection` | Adults 18–80 with diabetes and chronic kidney disease covered by a renin-angiotensin blocker for 180 days, on an SGLT2 inhibitor, and monitored | Proportion, patient | Higher |
| `StatinAfterCardiacEvent` | Adults 21–85 after a heart attack, unstable angina or revascularization who started a statin within 30 days, stayed on it for 80% of the days, and had an LDL check | Proportion, patient | Higher |
| `OlderAdultPreventiveCare` | Adults 65 and older with vaccines current, cognition assessed and depression screened and followed up | Proportion, patient | Higher |
| `ChildAsthmaEmergencyFollowUp` | Emergency visits for asthma by patients 5–17 with a controller medication and a follow-up visit within 14 days | Proportion, encounter | Higher |
| `EmergencyReturnWithin72Hours` | Unplanned returns within 72 hours, per emergency visit that ended at home | Ratio, encounter | Lower |
| `EmergencyTimeToGlucose` | Minutes from arrival to the first blood glucose for adults with altered mental status, as a median | Continuous variable, encounter | Lower |

The first four include one helper library, `MeasureCommon.cql`: qualifying visits, age, condition and procedure
timing, hospice and palliative care. The other six share five:

| Library | What it holds |
|---|---|
| `ClinicalStatusHelpers` | Whether a condition, procedure, result, order or vaccine counts, and the span of time it applies to |
| `CommonExclusions` | Hospice, palliative care, frailty with advanced illness, end-stage kidney disease and pregnancy |
| `MedicationCoverage` | Days a medication order supplies, the dates it covers, days covered once over a window, and proportion of days covered |
| `EmergencyEncounters` | Emergency visits, admissions, arrival and departure, how a visit ended, returns and follow-up visits |
| `PayerCategory` | The patient's payer category in the period, for stratifiers |

The compiler compiles these six. Their results match the Java CQF reference engine on the conformance patients,
apart from the deviations each answer key declares. The example patients in `data/` were synthesized for all ten.

`FHIRHelpers.cql` is FHIRHelpers 4.0.1, unmodified, from the cqframework `quick` 4.8.0 artifact (Apache License
2.0). Every library includes it. The compiler bundles no FHIRHelpers, so an include of it resolves from this
copy, like any other library (`LANG-FHIRHELPERS-FROM-CONTENT`).

These are examples written for this repository, not published measures.

In a real deployment, this is a **Databricks Git Folder** (your measures repo) or a **Unity Catalog Volume**. The client resolves `include` statements by name:

```python
client.cql(library="HypertensionBPControl").exec()
```

Over the example patients, for 2026-01-01 to 2026-12-31, `HypertensionBPControl` gives:
- `Initial Population` and `Denominator`: 600 of 10,000 patients
- after `Denominator Exclusions`: 552 patients
- `Numerator` among those 552: 342, a rate of 62%

## valuesets/

One NDJSON file per value set, one row per code: `{valueset_id, system, code, display}`. The value sets are
the repository's own (`http://example.org/fhir/ValueSet/*`), not published value sets. Their codes come
only from these code systems:

| Code system | Used for | Terms |
|---|---|---|
| ICD-10-CM, ICD-10-PCS | Diagnoses; dialysis, transplant, colectomy, colonoscopy | Free to use |
| HCPCS Level II | Wellness visits, hospice care, colonoscopy, sigmoidoscopy, mobility and bed devices | Free to use |
| LOINC | Blood pressure, laboratory results, screening scores | Free, under the LOINC license (`NOTICE.md`) |
| SNOMED CT | Encounter types, referrals, procedures, some diagnoses | Free in the United States under the NLM license; elsewhere it may need a license (`NOTICE.md`) |
| RxNorm | Medications | Free to use |
| CVX | Vaccines | Free to use |
| Source of Payment Typology | Payer category of a coverage | Free to use |
| HL7 terminology | Reasons a vaccine or medication was not given, discharge dispositions, coverage type | CC0 |
| `http://example.org/fhir/CodeSystem/local-codes` | Office, telehealth and preventive visits; CT colonography | Written for this repository |

No CPT code is used: it needs a license. Visit types and CT colonography use local codes instead.

## data/

The synthetic population small (`DATA-SYNTH-SMALL`): FHIR NDJSON, one file per resource type. `mount()` reads it
against the compiler's FHIR model, and the deploy lands it as the data source `synthetic-population-small`.
- `Patient.ndjson`: 10,000 synthetic patients
- `Observation.ndjson`: 16,975 blood pressure readings, laboratory results and screening scores
- `Immunization.ndjson`: 16,919 immunizations, given or not given
- `Encounter.ndjson`: 12,180 encounters
- `Condition.ndjson`: 6,783 conditions
- `MedicationRequest.ndjson`: 3,935 medication orders, placed or not placed
- `Procedure.ndjson`: 3,598 procedures
- `Coverage.ndjson`: 2,010 coverages, for the payer stratifiers
- `ServiceRequest.ndjson`: 212 service orders
- `DeviceRequest.ndjson`: 188 device orders

It is generated outside this repository from the example measures: 1,000 patients for each example measure,
about 600 of them in its initial population, at realistic rates, with opaque patient ids. Patients built for one
measure who fall in another's initial population get that measure's care at a realistic rate too. Every resource
claims its QI-Core profile in `meta.profile` and carries synthetic markers. It ships with no expected results: the answer keys are the conformance tests'
(`compiler/conformance`). A change to an example measure replaces it in the same pull request (`DATA-SYNTH-SMALL`).
