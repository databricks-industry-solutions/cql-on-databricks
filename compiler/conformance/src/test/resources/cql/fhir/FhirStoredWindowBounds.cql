library FhirStoredWindowBounds version '1.0.0'

// LANG-INTERVAL, LANG-QUERY-DEFREF: the bounds of an interval read from a define. The define is a query over a
// `First(... with ... sort by ...)` singleton, with a `let`, that returns an interval around a date a year after the
// singleton's own date. HL7 CQL 1.5.3 Reference, Interval Operators, Start and End, and Timing Phrases (`during day of`,
// `occurs on or before day of`).
//
// DATA (`data/qicore-measure-forms/`), patients fw1 to fw5: an index assessment over 9 on 2025-03-08, within 7 days
// before a visit on 2025-03-10 (fw4 has no visit; fw5 has a second one on 2025-03-09), so the window is 2026-01-07 to
// 2026-05-07 by day. Follow-ups: fw1 3 on 2026-03-01, fw2 7 on 2026-03-01, fw5 6 on 2026-05-06, 2 on 2026-05-08 and a
// preliminary 1 on 2026-05-05. Deaths: fw2 2026-04-01, fw3 2026-06-01, fw4 a deceased flag, fw5 2026-05-07 23:00.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "PHQ": 'http://example.org/fhir/ValueSet/cql-test-mf-phq'
valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Timing then null as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "High Assessments":
  [ObservationScreeningAssessment: "PHQ"] A
    where A.value > 9 and A.status in { 'final', 'amended', 'corrected' }

define "Visits":
  [Encounter: "Visit"] E where E.status = 'finished'

define "Index Assessment":
  First("High Assessments" A
    with "Visits" V
      such that A.effective.toInterval() during day of Interval[start of V.period - 7 days, end of V.period]
    sort by start of effective.toInterval())

define "Window":
  "Index Assessment" I
    let YearAfter: date from start of I.effective.toInterval() + 12 months
    return Interval[YearAfter - 60 days, YearAfter + 60 days]

define "Numerator":
  Last([ObservationScreeningAssessment: "PHQ"] A
    where start of A.effective.toInterval() during day of "Window"
      and A.status in { 'final', 'amended', 'corrected' }
    sort by start of effective.toInterval()).value < 5

define "Window Start": start of "Window"

define "Patient Expired":
  Patient.deceased occurs on or before day of end of "Window"
