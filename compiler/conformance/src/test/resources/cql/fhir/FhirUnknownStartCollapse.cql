library FhirUnknownStartCollapse version '1.0.0'

// LANG-INTERVAL, EVAL-COLLAPSE-ISLANDS: `collapse` over spans read from FHIR Periods, where a Period with an end and no
// start gives a span with an unknown start. HL7 CQL 1.5.3 Reference, Interval Operators, Overlaps: if either argument is
// null, the result is null. A collapse merges two spans only when they overlap or meet, so an overlap that is null is
// not merged.
//
// DATA (`data/qicore-shapes/`): us1 has a period with an end only, then a closed period that starts later. The two
// do not overlap. us2 has a period with an end only that ends after the start of a closed period. The two overlap
// in time, and the start of the first is unknown.
//   Merged Span Count: us1 2   us2 2   (us2 is the disagreement: the array lowering merges it to 1)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function toSpan(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Merged Span Count":
  Count(collapse ([LaboratoryResultObservation] O return O.effective.toSpan()))
