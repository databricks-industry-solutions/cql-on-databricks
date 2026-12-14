library FhirTimingHelpersLib version '1.0.0'

// LANG-FUNCTION: fluent helpers that return intervals, a choice-to-interval helper and Condition accessors, for the
// fixtures that call them through an include (FhirIncludedFunctionResults).
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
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

define fluent function onsetStart(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  start of C.onset.asInterval()

define fluent function reasonCondition(E Encounter):
  singleton from (([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) C
    where EndsWith(First(E.reasonReference).reference, C.id))
