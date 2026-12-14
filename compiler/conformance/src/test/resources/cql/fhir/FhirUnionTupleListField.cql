library FhirUnionTupleListField version '1.0.0'

// LANG-QUERY, LANG-LIST, LANG-TERMINOLOGY: a query over a field of a union of tuple-returning queries, where the field
// is a list of concepts in two arms and a list literal of one concept in the third. HL7 CQL 1.5.3 Author's Guide,
// Queries: a union of lists of tuples is a list of tuples whose fields have the types of the arms joined, so `reasons`
// is a list of concepts in every element; CQL Reference, Terminology Operators, In (ValueSet): a list of concepts is in
// a value set when any of its concepts is.
//
// DATA (`data/qicore-constructs/MedicationAdministration.ndjson`, `MedicationRequest.ndjson`):
//   ut1: an administration not done for a medical reason; a request not to perform for a patient refusal
//   ut2: a request cancelled for a patient refusal (statusReason, one concept)
//   ut3: a completed administration with a medical status reason; an active request with a refusal reason code
//   Not Given Ids:   ut1 {ut1-a, ut1-r}   ut2 {ut2-r}   ut3 {}
//   Medical Reason Ids: ut1 {ut1-a}          others {}
//   Has Patient Reason: ut1 true   ut2 true   ut3 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Medical Reason": 'http://example.org/fhir/ValueSet/cql-test-medical-reason'
valueset "Patient Reason": 'http://example.org/fhir/ValueSet/cql-test-patient-refusal'

context Patient

define "Not Given":
  ([MedicationAdministration] A where A.status = 'not-done'
     return Tuple { id: A.id, reasons: A.statusReason })
  union ([MedicationRequest] R where R.doNotPerform
     return Tuple { id: R.id, reasons: R.reasonCode })
  union ([MedicationRequest] R where R.status = 'cancelled'
     return Tuple { id: R.id, reasons: { R.statusReason } })

define "Not Given Ids":
  "Not Given" N return N.id

define "Medical Reason Ids":
  "Not Given" N where N.reasons in "Medical Reason" return N.id

define "Has Patient Reason":
  exists ("Not Given" N where exists (N.reasons Q where Q in "Patient Reason"))
