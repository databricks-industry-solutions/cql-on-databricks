library FhirValueQuantityMultiSource version '1.0.0'

// LANG-QUERY-MULTISOURCE, LANG-CHOICE-MODEL, LANG-QUANTITY: `O.value as Quantity` in the `return` of a multi-source query
// that has a `with` clause, and a Ratio-typed choice (`O.value as Ratio`) in a supplemental-data style `return`. HL7
// CQL 1.5.3 Author's Guide, Queries: `as Quantity` reads the value[x] choice's Quantity member once (FHIRHelpers
// ToQuantity), and `as Ratio` its Ratio member (FHIRHelpers ToRatio).
//
// DATA (`data/qicore-constructs/Observation.ndjson`, `Encounter.ndjson`, `Procedure.ndjson`):
//   vq1: a lab of 5.5 mg/dL at 2026-02-02T08:00 during a visit with a therapy; a lab with ratio 1:4
//   vq2: a lab of 7 mg/dL at 2026-03-03T08:00 during a visit with no therapy
//   Values During Therapy Visits:  vq1 {5.5 'mg/dL'}   vq2 {}
//   Ratios:                        vq1 {{id: vq1-r, ratio: 1 '1' : 4 '1'}} and the quantity lab with a null ratio
//   wq1: weights 85 kg (2026-01-01) and 79.5 kg (2026-02-01); wq2: a weight of 70000 g
//   Weights:                       each weight as a Quantity, a define read again below
//   Weights In Grams, Heavy, Heavy Grams, First Weight Grams, Sum Grams: the define's quantities converted to grams and
//                                  compared, the first one converted, and the grams summed
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'
valueset "Therapy": 'http://example.org/fhir/ValueSet/cql-test-therapy'
valueset "Weight": 'http://example.org/fhir/ValueSet/cql-test-weight'

context Patient

define "Values During Therapy Visits":
  from [LaboratoryResultObservation: "Lab"] O, [Encounter] E
    with [Procedure: "Therapy"] P such that P.performed during E.period
    where O.effective during E.period
    return O.value as Quantity

define "Ratios":
  [LaboratoryResultObservation: "Lab"] O
    return Tuple { id: O.id, ratio: O.value as Ratio }

define "Weights": [ObservationClinicalResult: "Weight"] O return O.value as Quantity

define "Weights In Grams": "Weights" W return convert W to 'g'

define "Heavy": "Weights" W where W > 80 'kg' return W

define "Heavy Grams": "Weights" W where (convert W to 'g') > 80000 'g' return W.value

define "First Weight Grams": convert First("Weights") to 'g'

define "Sum Grams": Sum("Weights" W return (convert W to 'g').value)
