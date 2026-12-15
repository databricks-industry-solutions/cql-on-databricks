library FhirTimingBounds version '1.0.0'

// LANG-CHOICE-MODEL, LANG-INTERVAL: `Timing.repeat.bounds[x]` read without a cast and turned into an interval by a
// choice helper with Duration, Range and Period arms, then collapsed. FHIR R4, Timing.repeat.bounds[x]: a Duration, a
// Range or a Period; HL7 CQL 1.5.3 FHIRHelpers 4.0.1: a Period is an Interval<DateTime>, a Range an
// Interval<Quantity>, a Duration a Quantity; CQL Reference, Interval Operators, Collapse.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`): the tb* patients' requests.
//   tb1: two dosages bounded by periods 2026-01-01 to 01-10 and 01-08 to 01-20; tb2: a dosage bounded by a duration
//   of 10 days and one by a period 2026-02-01 to 02-05
//   Bound Periods: each request's dosage bounds, as intervals, collapsed
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy Med": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Bound Periods":
  [MedicationRequest: "Therapy Med"] M
    where M.id in { 'tb1-m', 'tb2-m' }
    return collapse (M.dosageInstruction.timing.repeat.bounds B return B.asInterval())
