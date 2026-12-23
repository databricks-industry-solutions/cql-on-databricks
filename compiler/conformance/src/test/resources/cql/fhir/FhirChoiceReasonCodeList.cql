library FhirChoiceReasonCodeList version '1.0.0'

// LANG-CHOICE-RESOURCE, LANG-TERMINOLOGY, LANG-QUERY-WHERE, LANG-LIST: a `where` over a union of a ServiceRequest and a
// MedicationRequest reads `reasonCode`, a list of CodeableConcepts, off the union element. A request with no reason
// codes reads a null list. HL7 CQL 1.5.3 Author's Guide, Queries: a `where` keeps the row whose condition is true.
// HL7 CQL 1.5.3 CQL Reference, Terminology Operators, In: a list of codes is in a value set when one of its codes is.
//
// DATA (`data/qicore-constructs/ServiceRequest.ndjson`, `MedicationRequest.ndjson`, `Patient.ndjson`): the hb patients
//   hb1: ServiceRequest hb1-s with reasonCode patient-refusal
//   hb2: ServiceRequest hb2-s with no reasonCode (a null list)
//   hb3: ServiceRequest hb3-s with reasonCode dx-b, not in the value set
//   hb4: MedicationRequest hb4-m with reasonCode patient-refusal
//   hb5: MedicationRequest hb5-m with no reasonCode (a null list)
//   Refused Interventions:       hb1 {hb1-s}   hb2 {}   hb3 {}   hb4 {hb4-m}   hb5 {}
//   Has Refused Intervention:    hb1 true      hb2 false   hb3 false   hb4 true   hb5 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Patient Refusal": 'http://example.org/fhir/ValueSet/cql-test-patient-refusal'

context Patient

define "Refused Interventions":
  ( ( [ServiceRequest] union [MedicationRequest] ) Intervention
      where Intervention.reasonCode in "Patient Refusal"
  )

define "Has Refused Intervention":
  exists "Refused Interventions"
