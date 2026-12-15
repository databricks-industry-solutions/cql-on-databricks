library FhirExceptSource version '1.0.0'

// LANG-QUERY, LANG-LIST: a query whose source is `except` of a union of two defines and a third define. HL7 CQL 1.5.3
// Author's Guide, Queries: a query source is any list expression; CQL Reference, List Operators, Except: the elements
// of the first list that are not in the second, by equality.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`): the xs* patients.
//   xs1: an emergency visit 2026-02-01 (finished), a counseling visit 2026-02-02 (cancelled), an emergency visit
//        2025-12-01 (finished); xs2: a counseling visit 2026-03-01 (finished)
//   Kept Visits: the emergency and counseling visits that are not cancelled and start in 2026 or later
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Emergency": 'http://example.org/fhir/ValueSet/cql-test-emergency-visit'
valueset "Counseling Visit": 'http://example.org/fhir/ValueSet/cql-test-counseling-visit'

context Patient

define "Emergency Visits": [Encounter: "Emergency"]

define "Counseling Visits": [Encounter: "Counseling Visit"]

define "Cancelled Visits": [Encounter] E where E.status = 'cancelled'

define "Kept Visits":
  ((("Emergency Visits" union "Counseling Visits") except "Cancelled Visits") X
    where X.period starts on or after @2026-01-01T00:00:00.000Z
    return X.id)
