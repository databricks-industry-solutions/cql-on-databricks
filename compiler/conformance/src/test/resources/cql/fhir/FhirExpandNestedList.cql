library FhirExpandNestedList version '1.0.0'

// LANG-INTERVAL: `expand` of one interval per row of a query, a list of lists of points. HL7 CQL 1.5.3 Reference,
// Interval Operators, Expand: the points of an interval of Dates, one day apart from its start to its end.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   ex1: stays 2026-03-01 to 03-04 and 2026-03-03 to 03-05
//   ex2: one stay 2026-04-10T22:00 to 2026-04-11T02:00
//   Stay Points: ex1 {{2026-03-01, 2026-03-02, 2026-03-03, 2026-03-04}, {2026-03-03, 2026-03-04, 2026-03-05}}
//                ex2 {{2026-04-10, 2026-04-11}}

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Stay Dates":
  [Encounter] E where E.status = 'finished'
    return Interval[date from start of E.period, date from end of E.period]

define "Stay Points":
  "Stay Dates" S return expand S per day
