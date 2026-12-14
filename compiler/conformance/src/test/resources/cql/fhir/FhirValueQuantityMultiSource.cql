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
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'
valueset "Therapy": 'http://example.org/fhir/ValueSet/cql-test-therapy'

context Patient

define "Values During Therapy Visits":
  from [LaboratoryResultObservation: "Lab"] O, [Encounter] E
    with [Procedure: "Therapy"] P such that P.performed during E.period
    where O.effective during E.period
    return O.value as Quantity

define "Ratios":
  [LaboratoryResultObservation: "Lab"] O
    return Tuple { id: O.id, ratio: O.value as Ratio }
