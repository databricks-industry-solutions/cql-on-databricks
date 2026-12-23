library FhirNotRequestedReasonTuple version '1.0.0'

// LANG-RETRIEVE-PROFILE, LANG-QUERY-RETURN, LANG-TERMINOLOGY, BUILD-MODEL-EXTENSIONS: a QI-Core ServiceNotRequested
// retrieve returns a tuple whose field is the profile's reasonRefused. That field is a QI-Core DoNotPerformReason,
// read from the qicore-doNotPerformReason extension. HL7 CQL 1.5.3 Author's Guide, Queries, Return: a query returns
// one tuple per row, with each field as given.
//
// DATA (`data/qicore-constructs/ServiceRequest.ndjson`, `Patient.ndjson`):
//   sn1: sn1-r1 (a not requested therapy with the reason medical-reason) and sn1-r2 (the same therapy, no reason)
//   sn2: no requests
//   sn3: sn3-r1, a request for another code, outside the value set
//   Not Requested Reasons:        sn1 {(sn1-r1, medical-reason, 2026-02-02), (sn1-r2, null, 2026-03-02)}   sn2 {}   sn3 {}
//   Not Requested Ids:            sn1 {sn1-r1, sn1-r2}   sn2 {}   sn3 {}
//   Not Requested Without Reason: sn1 {sn1-r2}           sn2 {}   sn3 {}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Not Requested Therapy": 'http://example.org/fhir/ValueSet/cql-test-not-requested-therapy'

context Patient

define "Not Requested Reasons":
  [ServiceNotRequested: "Not Requested Therapy"] N
    return Tuple { id: N.id, requestStatusReason: N.reasonRefused, authoredOn: N.authoredOn }

define "Not Requested Ids":
  "Not Requested Reasons" R
    return R.id

define "Not Requested Without Reason":
  "Not Requested Reasons" R
    where R.requestStatusReason is null
    return R.id
