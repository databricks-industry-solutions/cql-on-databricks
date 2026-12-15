library FhirHetUnionRelatedSource version '1.0.0'

// LANG-QUERY-WITH, LANG-CHOICE-MODEL: a union of three resource types (ServiceRequest, MedicationRequest, Procedure) as
// a related source, with `Coalesce(X.performed.asInterval(), X.authoredOn.asInterval())` in `such that`. HL7 CQL 1.5.3
// Author's Guide, Queries: an element of a union of lists of different types is one of those types, so `performed`
// reads only on a Procedure and `authoredOn` only on the requests (null on the others).
//
// DATA (`data/qicore-constructs/ServiceRequest.ndjson`, `MedicationRequest.ndjson`, `Procedure.ndjson`, `Encounter.ndjson`):
//   hu1: a therapy service request authored 2026-02-02; a visit 2026-02-01 to 02-05
//   hu2: a therapy medication request authored 2026-03-03; a therapy procedure 2026-03-10; a visit 2026-03-09 to 03-11
//   hu3: a therapy procedure 2026-04-04; a visit 2026-05-05
//   Visits With Therapy:     hu1 {hu1-v}   hu2 {hu2-v}   hu3 {}
//   Therapy Ids:             hu1 {hu1-s}   hu2 {hu2-m, hu2-p}   hu3 {hu3-p}
//   Therapy Counts:          each visit with the number of therapy orders and procedures during it, the union of the
//                            three types written inline in a nested query
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy": 'http://example.org/fhir/ValueSet/cql-test-therapy'
valueset "Therapy Medication": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>, Quantity, Interval<Quantity>, String>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Therapy Orders And Procedures":
  [ServiceRequest: "Therapy"] union [MedicationRequest: "Therapy Medication"] union [Procedure: "Therapy"]

define "Therapy Ids":
  "Therapy Orders And Procedures" X return X.id

define "Visits With Therapy":
  [Encounter] E
    with "Therapy Orders And Procedures" X
      such that Coalesce(X.performed.asInterval(), X.authoredOn.asInterval()) during E.period
    return E.id

define "Therapy Counts":
  [Encounter] E
    return Tuple { id: E.id, n: Count(([ServiceRequest: "Therapy"] union [MedicationRequest: "Therapy Medication"]
      union [Procedure: "Therapy"]) X
        where Coalesce(X.performed.asInterval(), X.authoredOn.asInterval()) during E.period) }
