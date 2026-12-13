library FhirTaskRejected version '1.0.0'

// DATA-MODEL-SCHEMA, LANG-RETRIEVE-PROFILE: a QI-Core TaskRejected retrieve correlated to a medication request by
// the task's `focus`. QI-Core 6.0.0 profiles Task as TaskRejected, keyed to its patient by `for`.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`, `Task.ndjson`):
//   tr1: requests tr1-m1 (a rejected task with a refusal reason), tr1-m2 (a rejected task with another reason) and
//        tr1-m3 (no task)
//   tr2: request tr2-m1 with a rejected task with a refusal reason
//   Requests Without A Refusal:  tr1 {tr1-m2, tr1-m3}   tr2 {}
//   Rejected Task Count:         tr1 2                  tr2 1   others 0
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Refusal Reasons": 'http://example.org/fhir/ValueSet/cql-test-patient-refusal'

context Patient

define "Requests Without A Refusal":
  [MedicationRequest] M
    where not exists ([TaskRejected] T
      where T.focus.reference = 'MedicationRequest/' + M.id and T.statusReason in "Refusal Reasons")
    return M.id

define "Rejected Task Count":
  Count([TaskRejected] T where T.status = 'rejected')
