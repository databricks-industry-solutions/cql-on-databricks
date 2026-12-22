/*
@description: Stress patterns for the lowering: one define for each pattern that grew in the measures, and a
  composite that reads them all.
@intent: Exercise the lowering on the shapes the relational lowering must plan without lambdas or user-defined
  functions. Written for this repository. It is not derived from any published measure library.
@scope: QI-Core 6.0.0 Encounter, Condition and Observation resources. The codes are this repository's own.
@nonGoal: Not a published measure, and not clinical guidance.
@howToRead: Each population is a value per patient. The pattern defines are roots of their own, so each one can be
  read alone. The composite reads every pattern define, so each is a recipe when another library includes the
  measure.
*/
library StressPatterns version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionVerificationStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-ver-status'
codesystem "StressCodes": 'http://example.org/fhir/CodeSystem/stress'

valueset "Stress Marker": 'http://example.org/fhir/ValueSet/stress-marker'
valueset "Stress Alternate Marker": 'http://example.org/fhir/ValueSet/stress-alternate-marker'
valueset "Stress Problem": 'http://example.org/fhir/ValueSet/stress-problem'
valueset "Stress Visit": 'http://example.org/fhir/ValueSet/stress-visit'

code "refuted": 'refuted' from "ConditionVerificationStatusCodes" display 'Refuted'
code "Marker Code ST-1": 'ST-1' from "StressCodes" display 'Stress marker ST-1'
code "Marker Code ST-2": 'ST-2' from "StressCodes" display 'Stress marker ST-2'
code "Marker Code ST-3": 'ST-3' from "StressCodes" display 'Stress marker ST-3'
code "Marker Code ST-4": 'ST-4' from "StressCodes" display 'Stress marker ST-4'
code "Marker Code ST-5": 'ST-5' from "StressCodes" display 'Stress marker ST-5'
code "Marker Code ST-6": 'ST-6' from "StressCodes" display 'Stress marker ST-6'
code "Marker Code ST-7": 'ST-7' from "StressCodes" display 'Stress marker ST-7'
code "Marker Code ST-8": 'ST-8' from "StressCodes" display 'Stress marker ST-8'
code "Marker Code ST-9": 'ST-9' from "StressCodes" display 'Stress marker ST-9'
code "Marker Code ST-10": 'ST-10' from "StressCodes" display 'Stress marker ST-10'
code "Marker Code ST-11": 'ST-11' from "StressCodes" display 'Stress marker ST-11'
code "Marker Code ST-12": 'ST-12' from "StressCodes" display 'Stress marker ST-12'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The span of time a marker's effective time covers. A date and time is a point. A period is its start
  to its end, and a period with no start or no end keeps that bound empty.
*/
define fluent function toSpan(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

/*
@description: The span of a whole effective time, read from the choice with its four arms. A date and time is a
  point, and a period is its start to its end. A quantity or a range gives no span.
*/
define fluent function effectiveSpan(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

/*
@description: The stress markers of both value sets.
*/
define "Marker Events":
  ([LaboratoryResultObservation: "Stress Marker"]) union ([LaboratoryResultObservation: "Stress Alternate Marker"])

/*
@description: A stress marker whose span starts in the measurement period and lasts at least an hour. The span
  is read three times.
*/
define "Choice Span Read Thrice":
  exists ([LaboratoryResultObservation: "Stress Marker"] Marker
    where Marker.effective.toSpan() is not null
      and start of Marker.effective.toSpan() during "Measurement Period"
      and duration in hours of Marker.effective.toSpan() >= 1)

/*
@description: A marker whose whole effective time gives a span of thirty minutes that starts in the measurement
  period. The span is read from the whole effective time, through the helper with four arms.
*/
define "Whole Effective Read":
  exists ("Marker Events" Marker
    where Marker.effective.effectiveSpan() is not null
      and start of Marker.effective.effectiveSpan() during "Measurement Period"
      and duration in minutes of Marker.effective.effectiveSpan() = 30)

/*
@description: A marker whose span lasts more than ten years, which is 87600 hours. A span with an open end, or with
  an unknown start, is the case this define reads.
*/
define "Span Over Ten Years":
  exists ("Marker Events" Marker
    where duration in hours of Marker.effective.toSpan() > 87600)

/*
@description: The span of a problem's recorded date: a point at that date and time.
*/
define fluent function recordedSpan(recorded DateTime):
  Interval[recorded, recorded]

/*
@description: The problems recorded before the start of a later marker. The latest such marker is found for each
  problem, correlated with the problem's recorded date.
*/
define "Problem Marker Follow Up":
  [ConditionEncounterDiagnosis: "Stress Problem"] Problem
    let Recorded: Problem.recordedDate.recordedSpan(),
      Next: Last("Marker Events" M
        where M.effective.toSpan() starts after Recorded
        sort by start of effective.toSpan())
    where Next is not null
    return Problem.id

/*
@description: The visits for which a fourteen-step chain of times ends after the visit's end, and whose ninth step
  falls inside the visit. From the third step, each step reads the visit's start and the two steps before it, and
  adds an hour. The ninth step is eight hours after the start, so it is inside a visit of at least eight hours.
*/
define "Fourteen Step Chain":
  [Encounter: "Stress Visit"] Visit
    let L1: start of Visit.period,
      L2: L1 + 1 hour,
      L3: Coalesce(L2, L1, start of Visit.period) + 1 hour,
      L4: Coalesce(L3, L2, start of Visit.period) + 1 hour,
      L5: Coalesce(L4, L3, start of Visit.period) + 1 hour,
      L6: Coalesce(L5, L4, start of Visit.period) + 1 hour,
      L7: Coalesce(L6, L5, start of Visit.period) + 1 hour,
      L8: Coalesce(L7, L6, start of Visit.period) + 1 hour,
      L9: Coalesce(L8, L7, start of Visit.period) + 1 hour,
      L10: Coalesce(L9, L8, start of Visit.period) + 1 hour,
      L11: Coalesce(L10, L9, start of Visit.period) + 1 hour,
      L12: Coalesce(L11, L10, start of Visit.period) + 1 hour,
      L13: Coalesce(L12, L11, start of Visit.period) + 1 hour,
      L14: Coalesce(L13, L12, start of Visit.period) + 1 hour
    where L14 after end of Visit.period
      and L9 during Visit.period
    return Visit.id

/*
@description: Each visit with the markers whose start falls inside the visit.
*/
define "Visit Marker Table":
  [Encounter: "Stress Visit"] Visit
    return Tuple {
      visit: Visit.id,
      markers: ("Marker Events" M
        where start of M.effective.toSpan() during Visit.period
        return M.id)
    }

/*
@description: The visit table, with a list of two code groups beside it.
*/
define "Nested Tuple Lists":
  Tuple {
    rows: "Visit Marker Table",
    codeGroups: { { 'ST-1', 'ST-3' }, { 'ST-2' } }
  }

/*
@description: A visit has a marker inside it, and the table holds two code groups.
*/
define "Tuple Lists Hold Marker":
  exists ("Nested Tuple Lists".rows Row where exists Row.markers)
    and Count("Nested Tuple Lists".codeGroups) = 2

/*
@description: A stress visit, a stress problem and a marker inside that visit, where the problem names the visit.
*/
define "Visit Problem Marker Triple":
  exists (from
    ([Encounter: "Stress Visit"]) Visit,
    ([ConditionEncounterDiagnosis: "Stress Problem"]) Problem,
    "Marker Events" Marker
    where Problem.encounter.reference = 'Encounter/' + Visit.id
      and start of Marker.effective.toSpan() during Visit.period)

/*
@description: Whether the marker's code is equivalent to the wanted code.
*/
define function "Has Code"(Marker LaboratoryResultObservation, Wanted Code):
  Marker.code ~ Wanted

/*
@description: A marker with one of twelve stress codes. The function is called twelve times, each call with a
  different constant code.
*/
define "Marker Code Calls Match":
  exists ("Marker Events" Marker
    where "Has Code"(Marker, "Marker Code ST-1")
      or "Has Code"(Marker, "Marker Code ST-2")
      or "Has Code"(Marker, "Marker Code ST-3")
      or "Has Code"(Marker, "Marker Code ST-4")
      or "Has Code"(Marker, "Marker Code ST-5")
      or "Has Code"(Marker, "Marker Code ST-6")
      or "Has Code"(Marker, "Marker Code ST-7")
      or "Has Code"(Marker, "Marker Code ST-8")
      or "Has Code"(Marker, "Marker Code ST-9")
      or "Has Code"(Marker, "Marker Code ST-10")
      or "Has Code"(Marker, "Marker Code ST-11")
      or "Has Code"(Marker, "Marker Code ST-12"))

/*
@description: The spans of the markers, merged where they overlap or meet. A marker with no start has a span with
  an unknown start.
*/
define "Collapsed Marker Spans":
  collapse ("Marker Events" Marker return Marker.effective.toSpan())

/*
@description: A merged span of at least three hours.
*/
define "Long Collapsed Span":
  exists ("Collapsed Marker Spans" Span where duration in hours of Span >= 3)

/*
@description: The patient has a stress problem that is refuted.
*/
define "Refuted Problem":
  exists ([ConditionEncounterDiagnosis: "Stress Problem"] Problem
    where Problem.verificationStatus ~ "refuted")

/*
@description: The patient meets at least one of the stress patterns. It reads every pattern, so each is part of the
  measure when another library includes it.
*/
define "Stress Composite":
  "Choice Span Read Thrice"
    or "Whole Effective Read"
    or "Span Over Ten Years"
    or exists "Problem Marker Follow Up"
    or exists "Fourteen Step Chain"
    or "Tuple Lists Hold Marker"
    or "Visit Problem Marker Triple"
    or "Marker Code Calls Match"
    or "Long Collapsed Span"

/*
@description: The patient has a stress visit.
*/
define "Initial Population":
  exists ([Encounter: "Stress Visit"])

/*
@description: The patient has a stress visit and meets at least one stress pattern.
*/
define "Measure Population":
  "Initial Population" and "Stress Composite"

/*
@description: The patient is in the measure population and has a refuted stress problem.
*/
define "Measure Population Exclusions":
  "Measure Population" and "Refuted Problem"
