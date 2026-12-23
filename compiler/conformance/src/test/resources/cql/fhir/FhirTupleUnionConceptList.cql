library FhirTupleUnionConceptList version '1.0.0'

// LANG-CHOICE, LANG-LIST, BUILD-MODEL-VALUE-TYPES: a union of two lists of tuples whose element names differ, one a
// list of Concepts and one a QI-Core DoNotPerformReason, both with a DateTime, each arm filtered by its own reason. HL7
// CQL 1.5.3 Reference, List Operators, Union: the distinct elements of both lists. The union is a list of the choice
// of the two tuple types.
//
// DATA (`data/qicore-constructs/ServiceRequest.ndjson`, `Patient.ndjson`):
//   sn1: sn1-r1 (a not requested therapy with the reason medical-reason) and sn1-r2 (the same therapy, no reason)
//   sn2: sn2-s1, a request for the therapy with the reasons other-reason and medical-reason
//   sn3: sn3-r1, a not requested request for another code, outside the value set
//   Medical Reason Either Ids:    sn1 {sn1-r1}   sn2 {sn2-s1}   sn3 {}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Not Requested Therapy": 'http://example.org/fhir/ValueSet/cql-test-not-requested-therapy'
valueset "Medical Reason": 'http://example.org/fhir/ValueSet/cql-test-medical-reason'

context Patient

define "Not Requested Reasons":
  [ServiceNotRequested: "Not Requested Therapy"] N
    return Tuple { id: N.id, requestStatusReason: N.reasonRefused, authoredOn: N.authoredOn }

define "Requested Reasons":
  [ServiceRequest: "Not Requested Therapy"] S
    where S.doNotPerform is not true
    return Tuple { id: S.id, reasonCodes: S.reasonCode, authoredOn: S.authoredOn }

define "Medical Reason Either":
  ("Requested Reasons" R where exists (R.reasonCodes C where C in "Medical Reason"))
    union ("Not Requested Reasons" N where N.requestStatusReason in "Medical Reason")

define "Medical Reason Either Ids":
  "Medical Reason Either" X return X.id

