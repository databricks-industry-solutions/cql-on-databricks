library FhirStaticIsTiming version '1.0.0'

// LANG-CHOICE, LANG-FUNCTION: `is Timing` inside a helper over a choice, called with a value whose static type already
// decides it. HL7 CQL 1.5.3 Reference, Type Operators, Is: a DateTime or an Interval<DateTime> is never a FHIR Timing,
// so that branch is never taken. The helpers follow the shape of QI-Core common helpers: `toInterval` tests each member
// of its choice, a Timing included, and `earliest` reads the start of its interval.
//
// DATA (`data/qicore-measure-forms/`): screening assessments issued md1-s 2026-03-01 10:00 (inside visit md1-w,
// 08:00 to 12:00), md2-s 2026-03-01 10:00 (no visit then); medication requests authored md1-m 2026-02-01,
// md3-m 2026-04-01, md5-m and md6-m 2026-05-01, the cc and ch ones 2026-03-01.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Screen": 'http://example.org/fhir/ValueSet/cql-test-mf-screen'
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

define fluent function earliest(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  (choice.toInterval()) period
    return if period.low is not null then start of period else end of period

define fluent function requestPeriod(R MedicationRequest):
  Interval[R.authoredOn, R.authoredOn + 30 days]

define "Issued Earliest":
  [ObservationScreeningAssessment: "Screen"] S return S.issued.earliest()

define "First Screen In Visit":
  [Encounter: "Visit"] E
    let FirstScreen: First([ObservationScreeningAssessment: "Screen"] S
      where S.issued.earliest() during E.period
      sort by issued.earliest())
    return Tuple { visit: E.id, screen: FirstScreen.id }

define "Request Starts":
  [MedicationRequest] M return start of M.requestPeriod().toInterval()

define "Requests In March":
  [MedicationRequest] M
    where M.requestPeriod().toInterval() overlaps Interval[@2026-03-01, @2026-03-31]
    return M.id
