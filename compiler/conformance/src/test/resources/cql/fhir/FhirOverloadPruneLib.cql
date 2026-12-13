library FhirOverloadPruneLib version '1.0.0'

// BUILD-COMPILE-LINK: a library with two overloads of one fluent function, where only the first overload calls a
// helper. FhirOverloadPrune includes it.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function startOf(p Interval<DateTime>):
  start of p

define fluent function began(E Encounter):
  startOf(E.period)

define fluent function began(C ConditionProblemsHealthConcerns):
  C.recordedDate
