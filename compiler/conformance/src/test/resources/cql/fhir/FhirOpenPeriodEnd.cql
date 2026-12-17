library FhirOpenPeriodEnd version '1.0.0'

// LANG-INTERVAL: `end of` and `duration in hours of` on a span read from a FHIR Period with a start and no end. The
// `toSpan` helper gives the Period as its interval. HL7 CQL 1.5.3 Reference, Interval Operators, End: a closed null
// high returns the maximum value for the point type of the interval.
//
// DATA (`data/qicore-shapes/`): op1 has one observation whose period has a start and no end. op2 has a closed
// period of two hours. op3 has a point in time.
//   End After 2030:      op1 true   op2 false   op3 false
//   Span Over Ten Years: op1 true   op2 false   op3 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function toSpan(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "End After 2030":
  exists ([LaboratoryResultObservation] O where end of O.effective.toSpan() after @2030-01-01T00:00:00.000Z)

define "Span Over Ten Years":
  exists ([LaboratoryResultObservation] O where duration in hours of O.effective.toSpan() > 87600)
