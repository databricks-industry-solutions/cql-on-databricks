library FhirChoiceSortKey version '1.0.0'

// LANG-QUERY-SORT, LANG-CHOICE: a FHIR choice element passed to a fluent function in `sort by`, in a relationship's
// `such that`, and in a query used as one value. HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: a sort expression
// reads the element's own properties, and Libraries, Functions: a choice argument binds to a choice parameter.
//
// DATA (`data/qicore-constructs/Observation.ndjson`, `Condition.ndjson`, `Encounter.ndjson`):
//   cs1: final screenings at 2026-03-01 (dateTime), 2026-05-01 to 05-02 (period) and 2026-02-01 (dateTime), an
//        amended one at 2026-07-01; problems with onset 2026-01-10 (dateTime) and 2025-12-01 (period start), and
//        one with no onset; a visit cs1-v on 2026-02-01
//   cs2: one final screening over 2026-04-01 to 04-03 (period); a problem with an onset age of 40 years; a visit
//   cs3: neither
//   Latest Screening:          cs1 cs1-o2   cs2 cs2-o1   cs3 null
//   Earliest Onset Problem:    cs1 cs1-c3 (null onset sorts first)   cs2 cs2-c1   cs3 null
//   Visits After An Onset:     cs1 {cs1-v}   cs2 {}
//   Onset Of Latest Onset:     cs1 2026-01-10   cs2 null
//   Onset Starts Off A Union Define: cs1 {2026-01-10, 2025-12-01, null}   cs2 {null}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function window(c Choice<DateTime, Interval<DateTime>>):
  case
    when c is DateTime then Interval[c as DateTime, c as DateTime]
    when c is Interval<DateTime> then c as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function onsetStart(c Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
  case
    when c is DateTime then c as DateTime
    when c is Interval<DateTime> then start of (c as Interval<DateTime>)
    else null as DateTime
  end

define "Latest Screening":
  Last([ObservationScreeningAssessment] O where O.status = 'final' sort by start of effective.window())

define "Latest Screening Id":
  "Latest Screening".id

define "Earliest Onset Problem Id":
  First([ConditionProblemsHealthConcerns] C sort by onset.onsetStart()).id

define "Visits After An Onset":
  [Encounter] E
    with [ConditionProblemsHealthConcerns] C such that C.onset.onsetStart() before start of E.period
    return E.id

define "Latest Onset Problem":
  Last([ConditionProblemsHealthConcerns] C where C.onset.onsetStart() is not null sort by onset.onsetStart())

define "Onset Of Latest Onset":
  ("Latest Onset Problem") L return L.onset.onsetStart()

define "Problems And Diagnoses":
  [ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]

define "Onset Starts Off A Union Define":
  "Problems And Diagnoses" C return C.onset.onsetStart()
