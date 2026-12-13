library FhirAdverseEventCommunication version '1.0.0'

// DATA-MODEL-SCHEMA, LANG-RETRIEVE-PROFILE: QI-Core AdverseEvent, Communication and CommunicationNotDone retrieves,
// filtered by value set, status and date. QI-Core 6.0.0 profiles both resources; a patient's events are keyed by
// `subject`.
//
// DATA (`data/qicore/`): ae1 has an actual adverse event code-a on 2026-03-10 and a potential one code-b in 2025,
// and a completed communication code-a sent 2026-04-01. ae2 has a communication not done.
//   Adverse Events In 2026:        ae1 1   others 0
//   Has Code A Adverse Event:      ae1 true   others false
//   Adverse Event Dates:           ae1 {2025-11-02T09:00:00, 2026-03-10T09:00:00}
//   Communication Sent In 2026:    ae1 true   others false
//   Communication Not Done:        ae2 true   others false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Code A Set": 'http://example.org/fhir/ValueSet/cql-test-code-a'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define "Adverse Events In 2026":
  Count([AdverseEvent] A where A.date during "Measurement Period")

define "Has Code A Adverse Event":
  exists [AdverseEvent: "Code A Set"]

define "Adverse Event Dates":
  ([AdverseEvent] A return A.date) D sort asc

define "Communication Sent In 2026":
  exists ([Communication: category in "Code A Set"] C where C.status = 'completed' and C.sent during "Measurement Period")

define "Communication Not Done":
  exists ([CommunicationNotDone] C where C.status = 'not-done')
