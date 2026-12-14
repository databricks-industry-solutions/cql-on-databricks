library FhirChoiceIsInFluent version '1.0.0'

// LANG-CHOICE, LANG-INTERVAL-PRECISION, LANG-QUERY-SORT: `is DateTime` and `as` inside a fluent function over a choice,
// inlined where the argument is a plain dateTime (a profile that fixes `effective[x]` to dateTime) or an instant
// (`issued`), and used with `overlaps day of`, `during day of` and as a `sort by` key. HL7 CQL 1.5.3 Author's Guide,
// Libraries, Functions: an argument of a member type binds to a choice parameter, so `is DateTime` is true for it.
//
// DATA (`data/qicore-constructs/Observation.ndjson`):
//   ci1: a pregnancy status at 2026-04-01T10:00, a clinical result over 2026-07-01 to 07-02, labs issued 2026-02-03
//        and 2026-01-15
//   ci2: a pregnancy status at 2025-11-01T10:00, a lab issued 2026-05-05
//   ci3: none
//   Pregnant Now:          ci1 true   ci2 false   ci3 false   (overlaps day of the measurement period)
//   Pregnant During:       as Pregnant Now (during day of)
//   Result Overlaps:       ci1 true (a period)    others false
//   First Lab Id:          ci1 ci1-l2   ci2 ci2-l1   ci3 null
//   Lab Issue Starts:      each lab's issued instant
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Pregnancy Status": 'http://example.org/fhir/ValueSet/cql-test-pregnancy-status'
valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>, Quantity>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null
  end

define "Pregnant Now":
  exists ([USCoreObservationPregnancyStatusProfile: "Pregnancy Status"] O
    where O.effective.asInterval() overlaps day of "Measurement Period")

define "Pregnant During":
  exists ([USCoreObservationPregnancyStatusProfile: "Pregnancy Status"] O
    where O.effective.asInterval() during day of "Measurement Period")

define "Result Overlaps":
  exists ([ObservationClinicalResult: "Lab"] O
    where O.effective.asInterval() overlaps day of "Measurement Period")

define "First Lab":
  First([LaboratoryResultObservation: "Lab"] O sort by start of issued.asInterval())

define "First Lab Id":
  "First Lab".id

define "Lab Issue Starts":
  [LaboratoryResultObservation: "Lab"] O return start of O.issued.asInterval()
