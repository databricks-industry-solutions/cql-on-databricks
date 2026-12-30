/*
@description: Shared definitions for the example measures: qualifying visits, age, hospice care and palliative care. They read QI-Core 6.0.0 resources.
@intent: One place for the checks that several example measures make, so each measure reads as its own clinical logic. Written for this repository. Not taken from a published measure.
@guidance: The measurement period is passed in at run time. The terminology is example terminology written for this repository. Every measure that includes these shared definitions gets the same answer for each check.
*/
library MeasureCommon version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionClinicalStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-clinical'
codesystem "ConditionVerificationStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-ver-status'

valueset "Outpatient Visit": 'http://example.org/fhir/ValueSet/outpatient-visit'
valueset "Hospice Care": 'http://example.org/fhir/ValueSet/hospice-care'
valueset "Discharge To Hospice": 'http://example.org/fhir/ValueSet/discharge-to-hospice'
valueset "Palliative Care": 'http://example.org/fhir/ValueSet/palliative-care'

code "active": 'active' from "ConditionClinicalStatusCodes" display 'Active'
code "recurrence": 'recurrence' from "ConditionClinicalStatusCodes" display 'Recurrence'
code "relapse": 'relapse' from "ConditionClinicalStatusCodes" display 'Relapse'
code "refuted": 'refuted' from "ConditionVerificationStatusCodes" display 'Refuted'
code "entered-in-error": 'entered-in-error' from "ConditionVerificationStatusCodes" display 'Entered in Error'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The patient's age in whole years on the last day of the ![](<#Measurement Period>) measurement period.
@rationale: Measures apply age limits. Anchoring the age to the last day gives each patient one age per period. The run finds ![](<#Age At End Of Period>) patients with an age.
@guidance: A birthday on the last day of the period counts, so that patient has the higher age. A patient with no birth date has no age, so an age limit does not count them.
*/
define "Age At End Of Period":
  AgeInYearsAt(date from end of "Measurement Period")

/*
@description: [Finished](#L2) [outpatient, telehealth or preventive visits](<#Outpatient Visit>) that [fall wholly within](#L3) the ![](<#Measurement Period>) measurement period.
@rationale: A visit still open, or one that runs past the period, does not show completed care in the period.
@guidance: Visits are compared by day, not by time. Times on the first and last days still count. A visit that starts in the period and ends after it does not count. The run finds ![](<#Qualifying Encounters?unit=records>) visits.
*/
define "Qualifying Encounters":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Measurement Period"

/*
@description: The patient had either of these in the ![](<#Measurement Period>) measurement period:
@include:
  - a [completed](#L2) [hospice care](<#Hospice Care>) procedure that [overlaps](#L3) the period
  - a [finished](#L5) encounter that [ends](#L7) in the period, with a [discharge to hospice](<#Discharge To Hospice>)
@rationale: Hospice care changes the goals of care, so a routine measure target may not fit the patient.
@guidance: A procedure that is not completed does not count, and neither does an encounter that is not finished. The run finds ![](<#In Hospice Care>) patients who meet this rule.
*/
define "In Hospice Care":
  exists ([Procedure: "Hospice Care"] Hospice
    where Hospice.status = 'completed'
      and Hospice.performedPeriod() overlaps day of "Measurement Period")
    or exists ([Encounter] Discharge
      where Discharge.status = 'finished'
        and Discharge.hospitalization.dischargeDisposition in "Discharge To Hospice"
        and end of Discharge.period during day of "Measurement Period")

/*
@description: The patient has a [palliative care](<#Palliative Care>) diagnosis, on the [problem list](<#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Palliative Care>) or as an [encounter diagnosis](<#ConditionEncounterDiagnosis?kind=retrieve&valueset=Palliative Care>). It meets both of these:
@include:
  - it is [neither refuted nor entered in error](#L3)
  - its span [overlaps](#L4) the period, by day
@rationale: Palliative care focuses on comfort and quality of life. A routine measure target may not fit a patient whose goals of care have changed.
@guidance: A condition with no abatement has no end, so it counts from its onset onward. The run finds ![](<#Has Palliative Care>) patients.
*/
define "Has Palliative Care":
  exists (([ConditionEncounterDiagnosis: "Palliative Care"]
    union [ConditionProblemsHealthConcerns: "Palliative Care"]) Palliative
      where Palliative.isNotRefuted()
        and Palliative.prevalencePeriod() overlaps day of "Measurement Period")

/*
@description: The span over which a condition applies to the patient: from its onset to its abatement.
@guidance: The start is the onset (a date and time, or the start of an onset period), else the recorded date.
  The end is the abatement (a date and time, or the end of an abatement period). A condition with no
  abatement has no end, so it is still present.
*/
define fluent function prevalencePeriod(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  Interval[Coalesce(condition.onset as DateTime, start of (condition.onset as Interval<DateTime>), condition.recordedDate),
    Coalesce(condition.abatement as DateTime, end of (condition.abatement as Interval<DateTime>))]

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
@description: The span over which a procedure was performed: a single date and time, or a period.
*/
define fluent function performedPeriod(procedure Procedure):
  if procedure.performed is DateTime then
    Interval[procedure.performed as DateTime, procedure.performed as DateTime]
  else
    procedure.performed as Interval<DateTime>

/*
@description: The latest point of a blood pressure reading's effective time: the date and time itself, or the end
  of a period.
*/
define fluent function latestReading(observation USCoreBloodPressureProfile):
  if observation.effective is Interval<DateTime> then
    end of (observation.effective as Interval<DateTime>)
  else
    observation.effective as DateTime

/*
@description: The latest point of a laboratory result's effective time: the date and time itself, or the end of a
  period.
*/
define fluent function latestResult(observation LaboratoryResultObservation):
  if observation.effective is Interval<DateTime> then
    end of (observation.effective as Interval<DateTime>)
  else
    observation.effective as DateTime
