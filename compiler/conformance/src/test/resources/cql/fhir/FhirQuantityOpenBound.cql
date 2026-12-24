library FhirQuantityOpenBound version '1.0.0'

// LANG-INTERVAL, LANG-QUANTITY: membership in a Quantity interval with an open bound. HL7 CQL 1.5.3 Reference,
// Interval Operators, In: a point is in an interval when it is at or after its start and at or before its end, an open
// bound counting as its successor or predecessor (Arithmetic Operators, Predecessor: a Quantity steps by its value).
//
// DATA (`data/qicore-measure-forms/Observation.ndjson`), one reading each, in mm[Hg]:
//   lr1 79.5   lr2 80   lr3 1   lr4 79.99999999   lr5 85   lr6 0.5   lr7 no value
//   Low Reading:        lr1 lr3 lr4 true; lr2 lr5 lr6 lr7 false
//   Above One:          lr1 lr2 lr4 true; lr3 lr5 lr6 lr7 false
//   Open Both:          lr1 lr4 true; others false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "BP": 'http://example.org/fhir/ValueSet/cql-test-mf-bp'

context Patient

define "Low Reading":
  exists ([ObservationClinicalResult: "BP"] O where O.value as Quantity in Interval[1 'mm[Hg]', 80 'mm[Hg]'))

define "Above One":
  exists ([ObservationClinicalResult: "BP"] O where O.value as Quantity in Interval(1 'mm[Hg]', 80 'mm[Hg]'])

define "Open Both":
  exists ([ObservationClinicalResult: "BP"] O where O.value as Quantity in Interval(1 'mm[Hg]', 80 'mm[Hg]'))

define "Reading Interval Ends":
  [ObservationClinicalResult: "BP"] O
    let I: Interval(O.value as Quantity, 100 'mm[Hg]')
    return Tuple { id: O.id, low: start of I, high: end of I }
