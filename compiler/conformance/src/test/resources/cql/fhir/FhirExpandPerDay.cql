library FhirExpandPerDay version '1.0.0'

// LANG-INTERVAL: `expand` of a list of intervals per day. HL7 CQL 1.5.3 Reference, Interval Operators, Expand: the
// unit intervals of size `per` covering the ranges of the input, once each.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   ex1: stays 2026-03-01 to 03-04 and 2026-03-03 to 03-05 (they overlap on 03-03 and 03-04)
//   ex2: one stay 2026-04-10T22:00 to 2026-04-11T02:00
//   Hospital Days:            ex1 5   ex2 2
//   Days Per Stay:            ex1 {4, 3}   ex2 {2}
//   Stay Points:              ex1 {2026-03-01, 2026-03-02, 2026-03-03, 2026-03-04} for the first stay
//   Integer Units, Integer Points: {[1, 1], [2, 2], [3, 3]} and {1, 2, 3}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Stay Dates":
  [Encounter] E where E.status = 'finished'
    return Interval[date from start of E.period, date from end of E.period]

define "Hospital Days":
  Count(expand "Stay Dates" per day)

define "Days Per Stay":
  "Stay Dates" S return Count(expand { S } per day)

define "Expanded Dates":
  expand "Stay Dates" per day

define "Stay Points":
  "Stay Dates" S return expand S per day

define "Integer Units":
  expand { Interval[1, 3], Interval[2, 3], null } per 1

define "Integer Points":
  expand Interval[1, 3]
