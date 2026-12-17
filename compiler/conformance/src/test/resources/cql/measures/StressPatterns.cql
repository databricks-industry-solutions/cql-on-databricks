/*
@description: Stress patterns for the lowering: one define for each pattern that grew in the measures, and a
  composite that reads them all.
@intent: Exercise the lowering on the shapes the relational lowering must plan without lambdas or user-defined
  functions. Written for this repository. It is not derived from any published measure library.
@scope: QI-Core 6.0.0 Encounter, Condition and Observation resources. The codes are this repository's own.
@nonGoal: Not a published measure, and not clinical guidance.
@howToRead: Each population is a value per patient. The pattern defines are roots of their own, so each one can be
  read alone.
*/
library StressPatterns version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionVerificationStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-ver-status'

valueset "Stress Marker": 'http://example.org/fhir/ValueSet/stress-marker'
valueset "Stress Alternate Marker": 'http://example.org/fhir/ValueSet/stress-alternate-marker'
valueset "Stress Problem": 'http://example.org/fhir/ValueSet/stress-problem'
valueset "Stress Visit": 'http://example.org/fhir/ValueSet/stress-visit'

code "refuted": 'refuted' from "ConditionVerificationStatusCodes" display 'Refuted'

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
@description: The visits for which a fourteen-step chain of integer bindings reaches at least 10. Each step reads
  the step before it. The seventh step divides by the marker count less two, so the chain is null when the
  patient has exactly two markers.
*/
define "Fourteen Step Chain":
  [Encounter: "Stress Visit"] Visit
    let n1: Count("Marker Events"),
      n2: n1 + 1,
      n3: n2 * 2,
      n4: n3 - Count([ConditionEncounterDiagnosis: "Stress Problem"]),
      n5: n4 + n1,
      n6: n5 * 3,
      n7: n6 div (n1 - 2),
      n8: n7 + 5,
      n9: n8 - n1,
      n10: n9 * 2,
      n11: n10 div 4,
      n12: n11 + Count([LaboratoryResultObservation: "Stress Alternate Marker"]),
      n13: n12 - 1,
      n14: n13 * 2
    where n14 >= 10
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
@description: Whether the marker's status is one of the statuses in the list.
*/
define function "Has Status In"(Marker LaboratoryResultObservation, Statuses List<String>):
  Marker.status in Statuses

/*
@description: A marker whose status is one of twelve status codes.
*/
define "Marker Status List Matches":
  exists ("Marker Events" Marker
    where "Has Status In"(Marker, {
      'final', 'amended', 'corrected', 'registered', 'cancelled', 'entered-in-error',
      'unknown', 'appended', 'retracted', 'partial', 'on-hold', 'superseded'
    }))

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
@description: The patient meets at least one of the stress patterns.
*/
define "Stress Composite":
  "Choice Span Read Thrice"
    or exists "Problem Marker Follow Up"
    or exists "Fourteen Step Chain"
    or "Tuple Lists Hold Marker"
    or "Visit Problem Marker Triple"
    or "Marker Status List Matches"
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
