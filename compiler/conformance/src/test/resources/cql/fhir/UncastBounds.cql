library UncastBounds version '1.0.0'

// LANG-CHOICE-MODEL, LANG-INTERVAL: a conditional over Condition.onset whose interval branch rebuilds the interval
// from its bounds with no cast. The property of a choice is the choice of its alternatives' properties, so that
// branch is Interval<Choice<DateTime, Quantity>> and the others are Interval<DateTime>.
//
// DATA (`data/fhir-coverage/`): the cv-cb-* Conditions (onsetDateTime, onsetPeriod, onsetAge, onsetRange, no onset),
// tagged with the problems and health concerns profile, and cv-ub-str, whose onset is a string.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// A. The interval branch rebuilt from its bounds with no cast.
define function "Onset As Period"(C ConditionProblemsHealthConcerns):
  if C.onset is DateTime then Interval[C.onset as DateTime, C.onset as DateTime]
  else if C.onset is Interval<DateTime> then Interval[C.onset.low, C.onset.high)
  else null as Interval<DateTime>

define "Onset Period Known":
  exists ([ConditionProblemsHealthConcerns] C where "Onset As Period"(C) is not null)

// B. The same over a choice of two Condition profiles.
define function "Either Onset As Period"(C Choice<ConditionProblemsHealthConcerns, ConditionEncounterDiagnosis>):
  if C.onset is DateTime then Interval[C.onset as DateTime, C.onset as DateTime]
  else if C.onset is Interval<DateTime> then Interval[C.onset.low, C.onset.high)
  else null as Interval<DateTime>

define "Either Onset Period Known":
  exists ([ConditionProblemsHealthConcerns] C where "Either Onset As Period"(C) is not null)

// C. For contrast: the bounds cast, so every branch is Interval<DateTime>.
define function "Onset As Period Cast"(C ConditionProblemsHealthConcerns):
  if C.onset is DateTime then Interval[C.onset as DateTime, C.onset as DateTime]
  else if C.onset is Interval<DateTime> then Interval[C.onset.low as DateTime, C.onset.high as DateTime)
  else null as Interval<DateTime>

define "Onset Period Cast Known":
  exists ([ConditionProblemsHealthConcerns] C where "Onset As Period Cast"(C) is not null)

// The values themselves, and their use in a comparison with the Measurement Period.
define "Onset Periods":
  [ConditionProblemsHealthConcerns] C return "Onset As Period"(C)

define "Onset Period Starts":
  [ConditionProblemsHealthConcerns] C return start of "Onset As Period"(C)

define "Onset Period Ends":
  [ConditionProblemsHealthConcerns] C return end of "Onset As Period"(C)

define "Onset Period Overlaps":
  exists ([ConditionProblemsHealthConcerns] C where "Onset As Period"(C) overlaps "Measurement Period")

define "Either Onset Periods":
  [ConditionProblemsHealthConcerns] C return "Either Onset As Period"(C)
