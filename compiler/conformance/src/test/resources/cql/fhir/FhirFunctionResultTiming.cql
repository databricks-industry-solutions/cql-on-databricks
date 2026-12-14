library FhirFunctionResultTiming version '1.0.0'

// LANG-QUERY-LET, LANG-INTERVAL, LANG-QUANTITY: a timing phrase, and date-time arithmetic in hours, on a point read off
// a fluent function's result: directly, through a `let`, and inside a fluent function whose `let`s hold a `Last` and
// a `Coalesce`. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: a function's result has its body's type, so
// `start of E.stay()` is a DateTime and `+ 72 hours` adds hours to it (CQL Reference, Date and Time Operators, Add).
//
// DATA (`data/qicore-constructs/Encounter.ndjson`, `Observation.ndjson`, `Procedure.ndjson`):
//   ft1: a visit 2026-03-01T10:00 to 03-03T10:00 (stay from 03-01T04:00), after an emergency visit that ended at
//        03-01T09:30; a skin finding at 03-03T12:00 and a surgery at 03-03T09:00
//   ft2: a visit 2026-05-01T10:00 to 05-02T10:00 (stay from 05-01T04:00); a finding over 05-04T08:00 to 09:00 and a
//        surgery from 05-05T03:00
//   ft3: a visit 2026-06-01T10:00 to 06-01T12:00 (stay from 06-01T04:00); a finding at 06-01T05:00 and a surgery at
//        05-31T20:00
//   Early Findings:                   ft1 {ft1-v} ft3 {ft3-v}   (a finding that starts in the 72 hours from the stay's start)
//   Soon After:                       ft1 {ft1-v}               (a surgery 3 days or less after the stay's start)
//   Stay Ends:                        each visit's end plus 2 hours
//   Findings During Hospitalization:  ft1 {ft1-v}  ft3 {ft3-v}  (the hospitalization of ft1-v starts at 03-01T09:00)
//   Surgeries During Hospitalization: ft1 {ft1-v}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Skin Finding": 'http://example.org/fhir/ValueSet/cql-test-skin-finding'
valueset "Surgery": 'http://example.org/fhir/ValueSet/cql-test-surgery'

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function stay(E Encounter):
  Interval[start of E.period - 6 hours, end of E.period]

define fluent function hospitalization(X Encounter):
  X V
    let Prior: Last([Encounter] Q
          where Q.period ends 1 hour or less on or before start of V.period
          sort by end of period),
      Begin: Coalesce(start of Prior.period, start of V.period)
    return Interval[Begin, end of V.period]

define "Early Findings":
  [Encounter] E
    let S: E.stay()
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() starts during Interval[start of S, start of S + 72 hours]
    return E.id

define "Soon After":
  [Encounter] E
    with [Procedure: "Surgery"] P
      such that start of P.performed.asInterval() 3 days or less after start of E.stay()
    return E.id

define "Stay Ends":
  [Encounter] E return end of E.stay() + 2 hours

define "Findings During Hospitalization":
  [Encounter] E
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() starts during E.hospitalization()
    return E.id

define "Surgeries During Hospitalization":
  [Encounter] E
    with [Procedure: "Surgery"] P
      such that P.performed.asInterval() during E.hospitalization()
    return E.id
