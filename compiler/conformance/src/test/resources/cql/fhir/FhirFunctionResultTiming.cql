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
//   ss1: a visit 2026-07-01T10:00 to 07-02T10:00 after an emergency visit that ended at 09:30 (started 07:00), labs at
//        07-01T06:30 and 07-02T08:00
//   ss2: a visit 2026-07-01T10:00 to 07-02T10:00 after an observation stay that ended at 09:15 (started 03:00), a lab
//        at 07-01T02:30
//   ss3: a visit 2026-07-01T10:00 to 07-02T10:00 after an emergency visit that ended at 08:00, too early to count, a
//        lab at 07-01T07:30
//   ss4: an emergency visit 2026-07-01T07:00 to 08:30 and an observation stay 08:45 to 09:30 before a visit at 10:00;
//        the emergency visit's start counts first; a lab at 07-01T06:30
//   Labs Near Stay Start:             each visit with a lab from an hour before its stay's start to 24 hours after
//                                     it, the stay starting at an emergency visit or observation stay that ends 1 hour
//                                     or less before the visit, the emergency visit first (ss1, ss2 and ss4 by their
//                                     earlier visits; ss3's emergency visit ends too early)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Skin Finding": 'http://example.org/fhir/ValueSet/cql-test-skin-finding'
valueset "Surgery": 'http://example.org/fhir/ValueSet/cql-test-surgery'
valueset "Emergency": 'http://example.org/fhir/ValueSet/cql-test-emergency-visit'
valueset "Observation Stay": 'http://example.org/fhir/ValueSet/cql-test-observation-stay'
valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'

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

// The stay's start point, built by `Coalesce` of `start of` values read through lets that hold `Last(...)` queries.
define fluent function stayStart(E Encounter):
  E X
    let Prior: Last([Encounter: "Emergency"] P
          where P.period ends 1 hour or less before start of X.period
          sort by end of period),
      Obs: Last([Encounter: "Observation Stay"] O
          where O.period ends 1 hour or less before start of X.period
          sort by end of period)
    return Coalesce(start of Prior.period, start of Obs.period, start of X.period)

define "Labs Near Stay Start":
  [Encounter] E
    with [LaboratoryResultObservation: "Lab"] L
      such that L.issued during Interval[E.stayStart() - 1 hour, E.stayStart() + 24 hours]
    return E.id
