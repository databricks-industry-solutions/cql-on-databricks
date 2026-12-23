library FhirSortKeyCallBinders version '1.0.0'

// ARCH-RESOLVED-NAMES, LANG-QUERY-SORT, LANG-FUNCTION: one define sorts two queries by the same call to a fluent
// function whose body is a query. Each sort key names its own query's element (HL7 CQL 1.5.3 Author's Guide, Queries,
// Sorting: a sort expression reads the properties of the element being sorted), so the two calls read different
// values and their inlined bodies are different queries.
//
// DATA (`data/qicore-constructs/Observation.ndjson`):
//   cs1: final screenings at 2026-03-01 (dateTime), 2026-05-01 to 05-02 (period) and 2026-02-01 (dateTime), an
//        amended one at 2026-07-01
//   cs2: one final screening over 2026-04-01 to 04-03 (period)
//   cs3: none
//   Latest Final And Amended:  cs1 {final: cs1-o2, amended: cs1-o4}   cs2 {final: cs2-o1, amended: null}
//                              cs3 {final: null, amended: null}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function window(c Choice<DateTime, Interval<DateTime>>):
  case
    when c is DateTime then Interval[c as DateTime, c as DateTime]
    when c is Interval<DateTime> then c as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function startPoint(c Choice<DateTime, Interval<DateTime>>):
  (c.window()) period return start of period

define "Latest Final And Amended":
  Tuple {
    final: Last([ObservationScreeningAssessment] O where O.status = 'final' sort by effective.startPoint()).id,
    amended: Last([ObservationScreeningAssessment] O where O.status = 'amended' sort by effective.startPoint()).id
  }
