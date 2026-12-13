library FhirQueryOverFluentValue version '1.0.0'

// LANG-QUERY: a query whose source is the single value a fluent function returns. HL7 CQL 1.5.3 Author's Guide,
// Queries: a query over a single value binds its alias to that value and returns a single value, null when the
// source is null.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   rk1-a: one diagnosis, rank 1, use billing
//   rk1-b: a diagnosis of rank 1 with use admission, and one of rank 2 with use billing
//   rk1-c: no diagnosis
//   Ranked:                rk1-a, rk1-b
//   Billing Ranked First:  rk1-a
//   Billing Ranks:         {1, 2, null}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "CqlTest": 'http://example.org/fhir/CodeSystem/cql-test'

code "Billing": 'billing' from "CqlTest"

context Patient

define fluent function firstDiagnosis(E Encounter):
  singleton from ((E.diagnosis) D where D.rank = 1)

define fluent function billingDiagnosis(E Encounter):
  singleton from ((E.diagnosis) D where D.use ~ "Billing")

define "Ranked":
  [Encounter] E where (E.firstDiagnosis()) P return P.rank = 1
    return E.id

define "Billing Ranked First":
  [Encounter] E where (E.billingDiagnosis()) P return P.rank = 1
    return E.id

define "Billing Ranks":
  [Encounter] E return (E.billingDiagnosis()) P return P.rank
