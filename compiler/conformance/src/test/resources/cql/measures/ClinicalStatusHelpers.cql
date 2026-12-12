/*
@description: Status and timing helpers for the larger example measures: whether a condition, procedure, result or
  order counts, the span of time each applies to, and whether a resource refers to an encounter.
@intent: One place for the checks every larger example measure makes, so each measure reads as its own clinical
  logic. Written for this repository; not derived from any published measure library.
@scope: QI-Core 6.0.0 resources.
@guidance: The functions use the CQL operators they need, overloads and choice arguments included. Overloads
  differ by resource type, never by profile of one resource type: the profiles of one type are the same type when a
  measure runs, so a call could not choose between them.
*/
library ClinicalStatusHelpers version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionClinicalStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-clinical'
codesystem "ConditionVerificationStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-ver-status'

code "active": 'active' from "ConditionClinicalStatusCodes" display 'Active'
code "recurrence": 'recurrence' from "ConditionClinicalStatusCodes" display 'Recurrence'
code "relapse": 'relapse' from "ConditionClinicalStatusCodes" display 'Relapse'
code "refuted": 'refuted' from "ConditionVerificationStatusCodes" display 'Refuted'
code "entered-in-error": 'entered-in-error' from "ConditionVerificationStatusCodes" display 'Entered in Error'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The span of time a FHIR timing choice covers: a date and time is a one-point span, a period is
  itself, and an age or age range is the span of the patient's life at that age.
@guidance: An age of 70 years covers the patient's 70th birthday up to, not including, the 71st.
*/
define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then
      Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then
      choice as Interval<DateTime>
    when choice is Quantity then
      Interval[ToDateTime(Patient.birthDate) + (choice as Quantity),
        ToDateTime(Patient.birthDate) + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then
      Interval[ToDateTime(Patient.birthDate) + (start of (choice as Interval<Quantity>)),
        ToDateTime(Patient.birthDate) + (end of (choice as Interval<Quantity>)) + 1 year)
    else null as Interval<DateTime>
  end

/*
@description: The earliest point of a FHIR timing choice.
*/
define fluent function earliest(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  start of choice.toInterval()

/*
@description: The latest point of a FHIR timing choice: the end of its span, or its start when the end is unknown.
*/
define fluent function latest(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  (choice.toInterval()) Span
    return Coalesce(end of Span, start of Span)

/*
@description: The span over which a condition applies: from its onset, else its recorded date, to its abatement.
@guidance: A condition with no abatement has no end, so it is still present.
*/
define fluent function prevalenceInterval(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  Interval[Coalesce(condition.onset.earliest(), condition.recordedDate), condition.abatement.latest()]

/*
@description: The condition has not been refuted or entered in error. A condition with no verification status counts.
*/
define fluent function isNotRefuted(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  not (condition.verificationStatus ~ "refuted" or condition.verificationStatus ~ "entered-in-error")

/*
@description: The condition's clinical status is active, recurrence or relapse.
*/
define fluent function isActive(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  condition.clinicalStatus ~ "active"
    or condition.clinicalStatus ~ "recurrence"
    or condition.clinicalStatus ~ "relapse"

/*
@description: The span over which a procedure was performed.
*/
define fluent function performedInterval(procedure Procedure):
  procedure.performed.toInterval()

/*
@description: The procedure was completed.
*/
define fluent function isDone(procedure Procedure):
  procedure.status = 'completed'

/*
@description: A laboratory result counts when it is final, amended or corrected.
*/
define fluent function isResulted(observation LaboratoryResultObservation):
  observation.status in { 'final', 'amended', 'corrected' }

/*
@description: A screening or assessment counts when it is final, amended or corrected.
*/
define fluent function isAssessed(observation ObservationScreeningAssessment):
  observation.status in { 'final', 'amended', 'corrected' }

/*
@description: The time a laboratory result applies to: the latest point of its effective time.
*/
define fluent function resultTime(observation LaboratoryResultObservation):
  observation.effective.latest()

/*
@description: The time a screening or assessment applies to: the latest point of its effective time.
*/
define fluent function assessedAt(observation ObservationScreeningAssessment):
  observation.effective.latest()

/*
@description: A medication order that was placed: active or completed, with an order intent.
*/
define fluent function isOrdered(request MedicationRequest):
  request.status in { 'active', 'completed' }
    and request.intent in { 'order', 'original-order', 'reflex-order', 'filler-order', 'instance-order' }

/*
@description: A service order that was placed: active or completed, with an order intent.
*/
define fluent function isOrdered(request ServiceRequest):
  request.status in { 'active', 'completed' }
    and request.intent in { 'order', 'original-order', 'reflex-order', 'filler-order', 'instance-order' }

/*
@description: A device order that was placed: active or completed, with an order intent.
*/
define fluent function isOrdered(request DeviceRequest):
  request.status in { 'active', 'completed' }
    and request.intent in { 'order', 'original-order', 'reflex-order', 'filler-order', 'instance-order' }

/*
@description: The vaccine was given.
*/
define fluent function isGiven(immunization Immunization):
  immunization.status = 'completed'

/*
@description: The date and time a vaccine was given.
*/
define fluent function givenAt(immunization Immunization):
  immunization.occurrence as DateTime

/*
@description: The reference points at the given encounter.
@guidance: Compares the reference's last segment with the encounter's id, so both `Encounter/123` and a full URL
  match.
*/
define fluent function references(reference Reference, encounter Encounter):
  EndsWith(reference.reference, '/' + encounter.id)
