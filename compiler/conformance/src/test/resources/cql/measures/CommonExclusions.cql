/*
@description: The exclusions the larger example measures share: hospice, palliative care, frailty with advanced
  illness, end-stage kidney disease and pregnancy.
@intent: One definition of each exclusion, so every measure that sets a patient aside does it the same way.
  Written for this repository; not derived from any published measure library.
@scope: QI-Core 6.0.0. Looks at encounters, conditions, procedures, service orders, device orders and medication
  orders.
@guidance: The measurement period is passed in at run time. Frailty with advanced illness applies from age 66.
*/
library CommonExclusions version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status

valueset "Outpatient Visit": 'http://example.org/fhir/ValueSet/outpatient-visit'
valueset "Inpatient Admission": 'http://example.org/fhir/ValueSet/inpatient-admission'
valueset "Hospice Care": 'http://example.org/fhir/ValueSet/hospice-care'
valueset "Hospice Encounter": 'http://example.org/fhir/ValueSet/hospice-encounter'
valueset "Discharge To Hospice": 'http://example.org/fhir/ValueSet/discharge-to-hospice'
valueset "Hospice Referral": 'http://example.org/fhir/ValueSet/hospice-referral'
valueset "Palliative Care": 'http://example.org/fhir/ValueSet/palliative-care'
valueset "Palliative Care Intervention": 'http://example.org/fhir/ValueSet/palliative-care-intervention'
valueset "Palliative Care Referral": 'http://example.org/fhir/ValueSet/palliative-care-referral'
valueset "Frailty Device": 'http://example.org/fhir/ValueSet/frailty-device'
valueset "Frailty Diagnosis": 'http://example.org/fhir/ValueSet/frailty-diagnosis'
valueset "Advanced Illness": 'http://example.org/fhir/ValueSet/advanced-illness'
valueset "Dementia Medication": 'http://example.org/fhir/ValueSet/dementia-medication'
valueset "Kidney Failure": 'http://example.org/fhir/ValueSet/kidney-failure'
valueset "Dialysis Or Kidney Transplant": 'http://example.org/fhir/ValueSet/dialysis-or-kidney-transplant'
valueset "Pregnancy": 'http://example.org/fhir/ValueSet/pregnancy'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The patient's age in whole years on the last day of the measurement period.
*/
define "Age At End Of Period":
  AgeInYearsAt(date from end of "Measurement Period")

/*
@description: The measurement period and the year before it: the window for advanced illness.
*/
define "Advanced Illness Window":
  Interval[start of "Measurement Period" - 1 year, end of "Measurement Period"]

/*
@description: Finished hospice encounters that overlap the measurement period.
*/
define "Hospice Encounters":
  [Encounter: "Hospice Encounter"] Hospice
    where Hospice.status = 'finished'
      and Hospice.period overlaps day of "Measurement Period"

/*
@description: Completed hospice care procedures that overlap the measurement period.
*/
define "Hospice Procedures":
  [Procedure: "Hospice Care"] Hospice
    where Hospice.isDone()
      and Hospice.performedInterval() overlaps day of "Measurement Period"

/*
@description: Finished encounters that end in the measurement period with a discharge to hospice.
*/
define "Discharges To Hospice":
  [Encounter] Discharge
    where Discharge.status = 'finished'
      and Discharge.hospitalization.dischargeDisposition in "Discharge To Hospice"
      and end of Discharge.period during day of "Measurement Period"

/*
@description: Hospice referrals ordered in the measurement period.
*/
define "Hospice Referrals":
  [ServiceRequest: "Hospice Referral"] Referral
    where Referral.isOrdered()
      and Referral.authoredOn during day of "Measurement Period"

/*
@description: The patient had hospice care, a discharge to hospice or a hospice referral in the measurement period.
*/
define "Has Hospice Services":
  exists "Hospice Encounters"
    or exists "Hospice Procedures"
    or exists "Discharges To Hospice"
    or exists "Hospice Referrals"

/*
@description: Palliative care diagnoses, from the problem list or an encounter, that overlap the measurement period.
*/
define "Palliative Care Diagnoses":
  ([ConditionProblemsHealthConcerns: "Palliative Care"]
    union [ConditionEncounterDiagnosis: "Palliative Care"]) Palliative
    where Palliative.isNotRefuted()
      and Palliative.prevalenceInterval() overlaps day of "Measurement Period"

/*
@description: Completed palliative care interventions that overlap the measurement period.
*/
define "Palliative Care Interventions":
  [Procedure: "Palliative Care Intervention"] Palliative
    where Palliative.isDone()
      and Palliative.performedInterval() overlaps day of "Measurement Period"

/*
@description: Palliative care referrals ordered in the measurement period.
*/
define "Palliative Care Referrals":
  [ServiceRequest: "Palliative Care Referral"] Referral
    where Referral.isOrdered()
      and Referral.authoredOn during day of "Measurement Period"

/*
@description: The patient had palliative care, or was referred to it, in the measurement period.
*/
define "Has Palliative Care":
  exists "Palliative Care Diagnoses"
    or exists "Palliative Care Interventions"
    or exists "Palliative Care Referrals"

/*
@description: Mobility, bed and oxygen devices ordered in the measurement period.
*/
define "Frailty Devices Ordered":
  [DeviceRequest: "Frailty Device"] Device
    where Device.isOrdered()
      and Device.authoredOn during day of "Measurement Period"

/*
@description: Frailty diagnoses, from the problem list or an encounter, that overlap the measurement period.
*/
define "Frailty Diagnoses":
  ([ConditionProblemsHealthConcerns: "Frailty Diagnosis"]
    union [ConditionEncounterDiagnosis: "Frailty Diagnosis"]) Frailty
    where Frailty.isNotRefuted()
      and Frailty.prevalenceInterval() overlaps day of "Measurement Period"

/*
@description: The patient shows frailty in the measurement period: a frailty device ordered or a frailty diagnosis.
*/
define "Has Frailty":
  exists "Frailty Devices Ordered"
    or exists "Frailty Diagnoses"

/*
@description: Encounter diagnoses of an advanced illness in the advanced illness window.
*/
define "Advanced Illness Diagnoses":
  [ConditionEncounterDiagnosis: "Advanced Illness"] Illness
    where Illness.isNotRefuted()
      and Illness.prevalenceInterval() overlaps day of "Advanced Illness Window"

/*
@description: The distinct dates of finished outpatient visits in the advanced illness window that carry an
  advanced illness diagnosis.
*/
define "Advanced Illness Visit Dates":
  distinct ([Encounter: "Outpatient Visit"] Visit
    with "Advanced Illness Diagnoses" Illness
      such that Illness.encounter.references(Visit)
    where Visit.status = 'finished'
      and Visit.period during day of "Advanced Illness Window"
    return date from start of Visit.period)

/*
@description: Finished inpatient stays in the advanced illness window that carry an advanced illness diagnosis.
*/
define "Advanced Illness Stays":
  [Encounter: "Inpatient Admission"] Stay
    with "Advanced Illness Diagnoses" Illness
      such that Illness.encounter.references(Stay)
    where Stay.status = 'finished'
      and Stay.period during day of "Advanced Illness Window"

/*
@description: Dementia medications ordered in the advanced illness window.
*/
define "Dementia Medication Orders":
  [MedicationRequest: "Dementia Medication"] Order
    where Order.isOrdered()
      and Order.authoredOn during day of "Advanced Illness Window"

/*
@description: The patient has an advanced illness: on two or more outpatient visit dates, on an inpatient stay, or
  shown by a dementia medication.
*/
define "Has Advanced Illness":
  Count("Advanced Illness Visit Dates") >= 2
    or exists "Advanced Illness Stays"
    or exists "Dementia Medication Orders"

/*
@description: Patients 66 or older at the end of the period with both frailty and an advanced illness.
*/
define "Has Frailty With Advanced Illness":
  "Age At End Of Period" >= 66
    and "Has Frailty"
    and "Has Advanced Illness"

/*
@description: End-stage kidney disease, dialysis or a kidney transplant on or before the end of the period.
*/
define "Has End Stage Kidney Disease":
  exists (([ConditionProblemsHealthConcerns: "Kidney Failure"]
    union [ConditionEncounterDiagnosis: "Kidney Failure"]) KidneyFailure
      where KidneyFailure.isNotRefuted()
        and KidneyFailure.prevalenceInterval() starts on or before day of end of "Measurement Period")
    or exists ([Procedure: "Dialysis Or Kidney Transplant"] KidneyProcedure
      where KidneyProcedure.isDone()
        and KidneyProcedure.performedInterval() starts on or before day of end of "Measurement Period")

/*
@description: A pregnancy diagnosis that overlaps the measurement period.
*/
define "Pregnant During Period":
  exists (([ConditionProblemsHealthConcerns: "Pregnancy"]
    union [ConditionEncounterDiagnosis: "Pregnancy"]) PregnancyDiagnosis
      where PregnancyDiagnosis.isNotRefuted()
        and PregnancyDiagnosis.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: The exclusions every larger example measure applies: hospice, palliative care, and frailty with
  advanced illness.
*/
define "Standard Exclusions":
  "Has Hospice Services"
    or "Has Palliative Care"
    or "Has Frailty With Advanced Illness"
