library FhirLetChainSize version '1.0.0'

// LANG-QUERY-LET, LANG-QUANTITY, LANG-INTERVAL: hour arithmetic on a chain of lets, each reading the two before it,
// inside a fluent function whose result is compared with `during` three times, and on a relation query. HL7 CQL 1.5.3
// Author's Guide, Queries, Let: a let has its expression's type, so `A + 1 hour` with `A` a start of a period adds
// an hour to a DateTime (CQL Reference, Date and Time Operators, Add).
//
// ARCH-SQL-CSE, LANG-FUNCTION: a per-encounter define reads a first-of-kind singleton, which a fluent function picks
// with `First(... sort by)`, from several `where` and `with` predicates, against a stay helper with a `Last(...)` let;
// and a let chain twelve deep, each let reading the two before it. Each reference reads the one value its let or
// call names, so the SQL holds each value once.
//
// DATA: the ft* and fk* patients (`data/qicore-constructs/Encounter.ndjson`, `Observation.ndjson`).
//   Windowed Visits: the visits whose window (from 1 to 6 hours after the visit start) holds a skin finding, or the
//                    start or end of one
//   Chained Visits:  the visits whose let chain on the relation query gives the same window holding a skin finding
//   Deep Windowed Visits: the visits whose window, widened by an hour at each of eleven steps, holds a skin finding
//   Early Low Value: the visits whose first vital sign in the stay is under 90 mm[Hg] and 6 hours or less after the
//                    stay starts (the stay starts at an emergency visit that ends 1 hour or less before the visit)
//   Early Low Value With Lab: those visits that also have a lab issued in the stay after that first vital sign
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Skin Finding": 'http://example.org/fhir/ValueSet/cql-test-skin-finding'
valueset "Vital Sign": 'http://example.org/fhir/ValueSet/cql-test-vital-sign'
valueset "Emergency": 'http://example.org/fhir/ValueSet/cql-test-emergency-visit'
valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function window(V Encounter):
  V X
    let A: start of X.period,
      B: A + 1 hour,
      C: Coalesce(B, A) + 1 hour,
      D: Coalesce(C, B) + 1 hour,
      F: Coalesce(D, C) + 1 hour,
      G: Coalesce(F, D) + 1 hour,
      H: Coalesce(G, F) + 1 hour
    return Interval[Coalesce(B, A), Coalesce(H, G)]

define "Windowed Visits":
  [Encounter] E
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() during E.window()
        or start of O.effective.asInterval() during E.window()
        or end of O.effective.asInterval() during E.window()
    return E.id

define "Chained Visits":
  [Encounter] E
    let A: start of E.period,
      B: A + 1 hour,
      C: Coalesce(B, A) + 1 hour,
      D: Coalesce(C, B) + 1 hour,
      F: Coalesce(D, C) + 1 hour,
      G: Coalesce(F, D) + 1 hour,
      H: Coalesce(G, F) + 1 hour
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() during Interval[Coalesce(B, A), Coalesce(H, G)]
    return E.id

// A let chain twelve deep, each let reading the two before it, in a helper compared with `during` three times.
define fluent function shifted(I Interval<DateTime>):
  Interval[start of I - 1 hour, end of I + 1 hour]

define fluent function deepWindow(V Encounter):
  V X
    let L0: X.period,
      L1: Interval[start of L0, end of L0].shifted(),
      L2: Interval[Coalesce(start of L0, start of L1), Coalesce(end of L0, end of L1)].shifted(),
      L3: Interval[Coalesce(start of L1, start of L2), Coalesce(end of L1, end of L2)].shifted(),
      L4: Interval[Coalesce(start of L2, start of L3), Coalesce(end of L2, end of L3)].shifted(),
      L5: Interval[Coalesce(start of L3, start of L4), Coalesce(end of L3, end of L4)].shifted(),
      L6: Interval[Coalesce(start of L4, start of L5), Coalesce(end of L4, end of L5)].shifted(),
      L7: Interval[Coalesce(start of L5, start of L6), Coalesce(end of L5, end of L6)].shifted(),
      L8: Interval[Coalesce(start of L6, start of L7), Coalesce(end of L6, end of L7)].shifted(),
      L9: Interval[Coalesce(start of L7, start of L8), Coalesce(end of L7, end of L8)].shifted(),
      L10: Interval[Coalesce(start of L8, start of L9), Coalesce(end of L8, end of L9)].shifted(),
      L11: Interval[Coalesce(start of L9, start of L10), Coalesce(end of L9, end of L10)].shifted()
    return L11

define "Deep Windowed Visits":
  [Encounter] E
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() during E.deepWindow()
        or start of O.effective.asInterval() during E.deepWindow()
        or E.deepWindow() overlaps O.effective.asInterval()
    return E.id

define fluent function stayInterval(E Encounter):
  E X
    let Prior: Last([Encounter: "Emergency"] P
        where P.period ends 1 hour or less on or before start of X.period
        sort by end of period)
    return Interval[Coalesce(start of Prior.period, start of X.period), end of X.period]

define fluent function firstOf(E Encounter, Kind List<USCoreVitalSignsProfile>):
  First(Kind O
    where O.effective.asInterval() starts during E.stayInterval()
    sort by start of effective.asInterval())

define "Early Low Value":
  [Encounter] E
    let Early: E.firstOf([USCoreVitalSignsProfile: "Vital Sign"])
    where Early is not null
      and (Early.value as Quantity) < 90 'mm[Hg]'
      and start of Early.effective.asInterval() 6 hours or less after start of E.stayInterval()
    return E.id

define "Early Low Value With Lab":
  [Encounter] E
    let Early: E.firstOf([USCoreVitalSignsProfile: "Vital Sign"])
    with [LaboratoryResultObservation: "Lab"] L
      such that L.issued during E.stayInterval()
        and L.issued after start of Early.effective.asInterval()
    where (Early.value as Quantity) < 90 'mm[Hg]'
      and start of Early.effective.asInterval() 6 hours or less after start of E.stayInterval()
    return E.id
