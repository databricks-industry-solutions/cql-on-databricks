library GuideWalkthrough version '1.0.0'

// The worked example of `compiler/docs/cql-to-sql-guide.md`. Each define shows one step of the transform: a retrieve
// by value set, an `exists` over a define, a `where` over an interval, a `Count`, a `let`, an aggregate, a `with`, a
// `sort` and `First`, a choice read as a Quantity, and a define that reads two others.
//
// DATA (`data/fhir/`), with "Measurement Period" the year 2023:
//   Diabetes Conditions:      p1 [c2]. Nobody else has a code in the value set.
//   Visits In Period:         p1 [e1], p2 [e2], p6 [ep6], p7 [ep7]. e1b (2022), e4 (2021) and the 2024 visits are out.
//   Visit Count:              1 for p1, p2, p6 and p7. 0 for everyone else.
//   Visit Hours:              p1 [100], p2 [220], p6 [719], p7 [8759].
//   Longest Visit Hours:      as Visit Hours. Null for everyone with no visit in the period.
//   Visits With Observation:  p1 [e1] (o1), p2 [e2] (o3). p6 and p7 have no Observation.
//   First Visit Start:        the start of that patient's one visit in the period.
//   High Result:              p2 [o3] (10 mg). o1 is 5 mg, and o2 and o4 hold a string.
//   In Population:            true for p1 only.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Diabetes": 'http://example.org/vs/diabetes'

// The period's bounds are to the second, as the visits' are. A bound to the millisecond against a visit's end to the
// second with equal seconds is the declared deviation of `FhirDateTimeOffsetData`, which this example leaves out.
parameter "Measurement Period" Interval<DateTime>
  default Interval[@2023-01-01T00:00:00, @2024-01-01T00:00:00)

context Patient

define "Diabetes Conditions":
  [Condition: "Diabetes"]

define "Has Diabetes":
  exists "Diabetes Conditions"

define "Visits In Period":
  [Encounter] E
    where E.period during "Measurement Period"

define "Visit Count":
  Count("Visits In Period")

define "Visit Hours":
  "Visits In Period" E
    let Hours: hours between start of E.period and end of E.period
    return Hours

define "Longest Visit Hours":
  Max("Visit Hours")

define "Visits With Observation":
  "Visits In Period" E
    with [Observation] O
      such that O.encounter.reference = 'Encounter/' + E.id

define "First Visit Start":
  start of First("Visits In Period" E sort by start of period).period

define "High Result":
  [Observation] O
    where (O.value as Quantity) > 7 'mg'

define "In Population":
  "Has Diabetes" and "Visit Count" > 0
