library FhirLastResourceValue version '1.0.0'

// LANG-CHOICE-MODEL, LANG-QUERY-SORT: `.value` of the resource `Last` or `First` picks, compared with an Integer, and a
// choice turned into an interval compared with `during day of` and used as a `sort by` key before `starts ... or less
// on or before`. HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: `Last` of a sorted list is its last element, one
// resource, so `.value` is that resource's `value[x]` (FHIR R4, Observation.value[x]).
//
// DATA (`data/qicore-constructs/Observation.ndjson`, `Encounter.ndjson`):
//   lv1: labs 2026-03-01 (value 7) and 2026-04-01 (value 3, a period 04-01 to 04-02); a visit 2026-04-03
//   lv2: one lab 2026-05-01 (value 9); a visit 2026-06-01
//   lv3: a lab 2025-12-31 (value 2); no visit
//   Latest Lab Low:          lv1 true   lv2 false   lv3 true
//   Earliest Lab High:       lv1 true   lv2 true    lv3 false
//   Labs In Period:          lv1 {lv1-l1, lv1-l2}   lv2 {lv2-l1}   lv3 {}
//   Visits Soon After A Lab: lv1 {lv1-v}   lv2 {}
//   lv4: BMI 25 kg/m2 on 2026-02-01 after 20 kg/m2 on 2026-01-01; lv5: BMI 22 kg/m2 on 2026-02-01
//   Latest BMI High:         lv4 true   lv5 false   (the latest BMI's value compared with a Quantity)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'
valueset "BMI": 'http://example.org/fhir/ValueSet/cql-test-bmi'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>, Quantity>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Latest Lab Low":
  (Last([LaboratoryResultObservation: "Lab"] O sort by start of effective.asInterval())).value < 5

define "Earliest Lab High":
  (First([LaboratoryResultObservation: "Lab"] O sort by start of effective.asInterval())).value > 5

define "Labs In Period":
  [LaboratoryResultObservation: "Lab"] O
    where O.effective.asInterval() during day of "Measurement Period"
    return O.id

define "Visits Soon After A Lab":
  [Encounter] E
    let Latest: Last([LaboratoryResultObservation: "Lab"] O
      where start of O.effective.asInterval() before start of E.period
      sort by start of effective.asInterval())
    where Latest.effective.asInterval() starts 3 days or less on or before start of E.period
    return E.id

define "Latest BMI High":
  (Last([ObservationClinicalResult: "BMI"] O sort by start of effective.asInterval())).value >= 23 'kg/m2'
