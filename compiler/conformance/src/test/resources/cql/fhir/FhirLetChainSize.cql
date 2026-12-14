library FhirLetChainSize version '1.0.0'

// LANG-QUERY-LET, LANG-QUANTITY, LANG-INTERVAL: hour arithmetic on a chain of lets, each reading the two before it,
// inside a fluent function whose result is compared with `during` three times, and on a relation query. HL7 CQL 1.5.3
// Author's Guide, Queries, Let: a let has its expression's type, so `A + 1 hour` with `A` a start of a period adds
// an hour to a DateTime (CQL Reference, Date and Time Operators, Add).
//
// DATA: the ft* patients (`data/qicore-constructs/Encounter.ndjson`, `Observation.ndjson`).
//   Windowed Visits: the visits whose window (from 1 to 6 hours after the visit start) holds a skin finding, or the
//                    start or end of one
//   Chained Visits:  the visits whose let chain on the relation query gives the same window holding a skin finding
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Skin Finding": 'http://example.org/fhir/ValueSet/cql-test-skin-finding'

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
