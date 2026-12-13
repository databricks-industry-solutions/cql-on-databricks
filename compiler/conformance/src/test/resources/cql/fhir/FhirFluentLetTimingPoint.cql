library FhirFluentLetTimingPoint version '1.0.0'

// LANG-QUERY-LET, LANG-INTERVAL: a timing phrase against a point held by a `let` inside a fluent function of one
// resource, written as a query over that single value. HL7 CQL 1.5.3 Author's Guide, Queries: a `let` binds an
// expression for the rest of the query, and `ends 1 hour or less on or before` compares the end of an interval
// with a point offset by a quantity in hours (Timing Phrases).
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   lt1: an emergency visit 2026-12-31T22:30 to 23:45, then a stay from 2027-01-01T00:30 (45 minutes later)
//   lt2: an emergency visit 2026-12-31T20:00 to 21:00, then a stay from 2027-01-01T00:30 (3.5 hours later)
//   lt3: one visit wholly in 2025
//   Stay Starts:  lt1 {2026-12-31T22:30} (a return is distinct)   lt2 {2026-12-31T20:00, 2027-01-01T00:30}
//                 lt3 {2025-05-01T08:00}
//   Stays:        lt1 both visits   lt2 the emergency visit only   lt3 none
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function stayStart(V Encounter):
  V X
    let Begin: start of X.period,
      Earlier: Last([Encounter] Q where Q.period ends 1 hour or less on or before Begin sort by end of period)
    return Interval[Coalesce(start of Earlier.period, Begin), end of X.period]

define "Stay Starts":
  [Encounter] E return start of E.stayStart()

define "Stays":
  [Encounter] E where E.stayStart() overlaps "Measurement Period" return E.id
