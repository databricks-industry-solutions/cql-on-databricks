/*
@description: Emergency department episodes for the encounter-based example measures: which encounters are emergency department visits and inpatient admissions, when a visit began and ended, how it ended, and the encounters that followed it.
@intent: One definition of an emergency department episode, so every encounter-based measure counts the same visits. Written for this repository. Not taken from a published measure.
@guidance: An admission follows a visit when it starts within 1 hour before or after the visit ends, inclusive. Arrival is the start of the visit's first `arrived` status, else the start of the visit.
*/
library EmergencyEncounters version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status

valueset "Emergency Department Visit": 'http://example.org/fhir/ValueSet/emergency-department-visit'
valueset "Inpatient Admission": 'http://example.org/fhir/ValueSet/inpatient-admission'
valueset "Outpatient Visit": 'http://example.org/fhir/ValueSet/outpatient-visit'
valueset "Discharged Home": 'http://example.org/fhir/ValueSet/discharged-home'
valueset "Left Against Medical Advice": 'http://example.org/fhir/ValueSet/left-against-medical-advice'
valueset "Transferred Out": 'http://example.org/fhir/ValueSet/transferred-out'
valueset "Died": 'http://example.org/fhir/ValueSet/died'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: A [visit to the emergency department](<#Emergency Department Visit>) that is [finished](#L2).
@guidance: A visit still in progress does not count. The run finds ![](<#Emergency Department Visits?unit=records>) visits.
*/
define "Emergency Department Visits":
  [Encounter: "Emergency Department Visit"] Visit
    where Visit.status = 'finished'

/*
@description: An [emergency department visit](<#Emergency Department Visits>) that [ended](#L2) during the ![](<#Measurement Period>) measurement period.
@guidance: A visit that ended before the period starts, or after it ends, does not count. The run finds ![](<#Emergency Department Visits In Period?unit=records>) visits.
*/
define "Emergency Department Visits In Period":
  "Emergency Department Visits" Visit
    where Visit.departure() during "Measurement Period"

/*
@description: An [inpatient admission](<#Inpatient Admission>) that is [finished](#L2).
@guidance: An admission still in progress does not count. The run finds ![](<#Inpatient Admissions?unit=records>) admissions.
*/
define "Inpatient Admissions":
  [Encounter: "Inpatient Admission"] Stay
    where Stay.status = 'finished'

/*
@description: An [outpatient visit](<#Outpatient Visit>) that is [finished](#L2).
@guidance: Follow-up visits after an emergency visit are picked from these. The run finds ![](<#Outpatient Visits?unit=records>) visits.
*/
define "Outpatient Visits":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'

/*
@description: When the patient arrived: the start of the visit's first `arrived` status, else the start of the
  visit.
*/
define fluent function arrival(Visit Encounter):
  Coalesce(
    Min(Visit.statusHistory History
      where History.status = 'arrived'
      return start of History.period),
    start of Visit.period)

/*
@description: When the patient left: the end of the visit.
*/
define fluent function departure(Visit Encounter):
  end of Visit.period

/*
@description: The patient's age in whole years when they arrived.
*/
define fluent function ageAtArrival(Visit Encounter):
  AgeInYearsAt(date from Visit.arrival())

/*
@description: The inpatient admission that follows the visit: the earliest one starting within an hour of the
  visit's end.
*/
define fluent function admissionAfter(Visit Encounter):
  First("Inpatient Admissions" Stay
    where start of Stay.period during Interval[Visit.departure() - 1 hour, Visit.departure() + 1 hour]
    sort by start of period)

/*
@description: The visit ended in an inpatient admission.
*/
define fluent function wasAdmitted(Visit Encounter):
  Visit.admissionAfter() is not null

/*
@description: The visit ended with the patient going home: a home discharge, or no discharge recorded, and no
  admission.
*/
define fluent function wentHome(Visit Encounter):
  (Visit.hospitalization.dischargeDisposition is null
    or Visit.hospitalization.dischargeDisposition in "Discharged Home")
    and not Visit.wasAdmitted()

/*
@description: The visit ended with the patient leaving against medical advice.
*/
define fluent function leftAgainstAdvice(Visit Encounter):
  Visit.hospitalization.dischargeDisposition in "Left Against Medical Advice"

/*
@description: The visit ended with a transfer to another facility.
*/
define fluent function wasTransferred(Visit Encounter):
  Visit.hospitalization.dischargeDisposition in "Transferred Out"

/*
@description: The patient died during the visit.
*/
define fluent function diedDuringVisit(Visit Encounter):
  Visit.hospitalization.dischargeDisposition in "Died"

/*
@description: The encounter diagnoses recorded on the visit.
*/
define fluent function diagnoses(Visit Encounter):
  [ConditionEncounterDiagnosis] Diagnosis
    where Diagnosis.encounter.references(Visit)
      and Diagnosis.isNotRefuted()

/*
@description: Emergency department visits and inpatient admissions that start within the given number of hours
  after the visit ends, the visit itself and its own admission left out.
*/
define fluent function returnsWithin(Visit Encounter, Hours Integer):
  ("Emergency Department Visits" union "Inpatient Admissions") Later
    where Later.id != Visit.id
      and not (Later.id ~ Visit.admissionAfter().id)
      and Later.arrival() after Visit.departure()
      and Later.arrival() on or before Visit.departure() + Quantity { value: Hours, unit: 'hour' }

/*
@description: Finished outpatient visits that start after the visit ends and within the given number of days.
*/
define fluent function followUpWithin(Visit Encounter, Days Integer):
  "Outpatient Visits" FollowUp
    where start of FollowUp.period after Visit.departure()
      and start of FollowUp.period on or before Visit.departure() + Quantity { value: Days, unit: 'day' }
