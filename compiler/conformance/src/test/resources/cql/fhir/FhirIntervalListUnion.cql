library FhirIntervalListUnion version '1.0.0'

// LANG-LIST, LANG-INTERVAL, LANG-QUERY-WHERE, LANG-AGGREGATE-FUNCTIONS: a union of two lists of Interval<Date>, each a
// query over one value set of MedicationRequests. HL7 CQL 1.5.3 Reference, List Operators, Union: the union holds the
// distinct elements of both lists, so two equal intervals count once. HL7 CQL 1.5.3 Reference, Aggregate Operators,
// Count: a count gives the number of elements that are not null.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`, `Patient.ndjson`):
//   ui1: ui1-a1 (Course A, authored 2026-02-01), ui1-b1 (Course B, authored 2026-02-01, the same interval as ui1-a1)
//        and ui1-b2 (Course B, authored 2026-05-10)
//   ui2: ui2-a1 (Course A, no authored date) and ui2-b1 (Course B, authored 2026-05-10)
//   ui3: no requests
//   Course A Intervals:     ui1 {[2026-02-01, 2026-03-02]}   ui2 {}                      ui3 {}
//   Course B Intervals:     ui1 {[2026-02-01, 2026-03-02], [2026-05-10, 2026-06-08]}   ui2 {[2026-05-10, 2026-06-08]}   ui3 {}
//   Course Intervals:       ui1 {[2026-02-01, 2026-03-02], [2026-05-10, 2026-06-08]}   ui2 {[2026-05-10, 2026-06-08]}   ui3 {}
//   Course Interval Count:  ui1 2   ui2 1   ui3 0
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Course A": 'http://example.org/fhir/ValueSet/cql-test-interval-course-a'
valueset "Course B": 'http://example.org/fhir/ValueSet/cql-test-interval-course-b'

context Patient

define "Course A Intervals":
  [MedicationRequest: "Course A"] M
    where M.authoredOn is not null
    return Interval[date from M.authoredOn, (date from M.authoredOn) + 29 days]

define "Course B Intervals":
  [MedicationRequest: "Course B"] M
    where M.authoredOn is not null
    return Interval[date from M.authoredOn, (date from M.authoredOn) + 29 days]

define "Course Intervals":
  "Course A Intervals" union "Course B Intervals"

define "Course Interval Count":
  Count("Course Intervals")
