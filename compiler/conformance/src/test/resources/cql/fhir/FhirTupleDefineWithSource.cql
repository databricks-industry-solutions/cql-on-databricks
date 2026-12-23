library FhirTupleDefineWithSource version '1.0.0'

// LANG-QUERY-WITH, LANG-QUERY-SORT, LANG-QUERY: a `with` relationship whose related source is a define that gives one
// Tuple, the Last of a query that returns Tuples. A null or empty source has no related row. HL7 CQL 1.5.3 Reference,
// List Operators, Last: Last of an empty list is null. HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: `sort by` reads
// the element being sorted. HL7 CQL 1.5.3 Author's Guide, Queries, Relationships: a `with` keeps the row whose `such
// that` is true.
//
// DATA (`data/qicore-constructs/Observation.ndjson`, `Patient.ndjson`): the ps patients, screening assessments only
//   ps1: final screening 2026-02-01 (valueInteger 40) and final screening 2026-04-01 (valueInteger 22)
//   ps2: one entered-in-error screening 2026-03-01 (valueInteger 30)
//   ps3: one final screening 2026-03-01 with no value
//   ps4: no screenings
//   ps5: one final screening 2026-03-01 (valueInteger 10)
//   Score Assessment:              ps1 {2026-02-01 40, 2026-04-01 22}   ps2 {}   ps3 {}   ps4 {}   ps5 {2026-03-01 10}
//   Latest Score Assessment:       ps1 {2026-04-01 22}   ps2 null   ps3 null   ps4 null   ps5 {2026-03-01 10}
//   Observed On Or Before Latest Score Assessment:  ps1 true   ps2 false   ps3 false   ps4 false   ps5 true
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function window(c Choice<DateTime, Interval<DateTime>>):
  case
    when c is DateTime then Interval[c as DateTime, c as DateTime]
    when c is Interval<DateTime> then c as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function earliest(c Choice<DateTime, Interval<DateTime>>):
  start of c.window()

define "Score Assessment":
  [ObservationScreeningAssessment] O
    where O.status in { 'final', 'amended', 'corrected' }
      and O.value is not null
    return {
      effectiveDatetime: O.effective.earliest ( ),
      valueInteger: O.value as Integer
    }

define "Latest Score Assessment":
  Last("Score Assessment" S sort by effectiveDatetime)

define "Observed On Or Before Latest Score Assessment":
  exists ( [ObservationScreeningAssessment] O
      with "Latest Score Assessment" L
        such that O.effective.earliest ( ) on or before L.effectiveDatetime
  )
