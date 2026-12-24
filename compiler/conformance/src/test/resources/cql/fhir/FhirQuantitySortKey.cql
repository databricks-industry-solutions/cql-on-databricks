library FhirQuantitySortKey version '1.0.0'

// LANG-QUERY-SORT, LANG-QUANTITY: a sort key of type Quantity. HL7 CQL 1.5.3 Reference, Comparison Operators: two
// quantities compare by their values in a common unit, and quantities whose units do not convert do not compare.
// A sort orders by that comparison (Author's Guide, Queries, Sorting). Units that do not convert are run by
// `QuantitySortUnitsSpec`, as CQF fails such a subject.
//
// DATA (`data/qicore-measure-forms/Observation.ndjson`), two or three labs per patient:
//   qs1: 1.2 g/L, 90 mg/dL      qs2: 2 g/dL, 150 mg/dL
//   qs4: 1 g, 500 mg            qs5: 80 mg/dL, no value    qs6: 80 mg/dL, a CodeableConcept value
//   qs7: 7, 3 and 5 mg/dL
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-mf-lab'

context Patient

define "Lowest Result":
  First([LaboratoryResultObservation: "Lab"] O
    return { V: O.value as Quantity, Obs: O }
    sort by V).Obs.id

define "Highest Result":
  First([LaboratoryResultObservation: "Lab"] O
    return { V: O.value as Quantity, Obs: O }
    sort by V desc).Obs.id

define "Ids By Value":
  ([LaboratoryResultObservation: "Lab"] O
    return { V: O.value as Quantity, Obs: O }
    sort by V) S
    return S.Obs.id

define "Values Ascending":
  [LaboratoryResultObservation: "Lab"] O
    return O.value as Quantity
    sort ascending

define "Ids By Value Expression":
  ([LaboratoryResultObservation: "Lab"] O
    sort by (value as Quantity) desc) O
    return O.id
