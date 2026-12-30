/*
@description: Shared exclusions for the example measures: hospice care, palliative care, frailty with advanced illness, end-stage kidney disease and pregnancy.
@intent: One definition of each exclusion, so every measure that sets a patient aside does it the same way. Written for this repository. Not taken from a published measure.
@guidance: The measurement period is passed in at run time. Frailty with advanced illness applies to patients 66 or older at the end of the period.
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
@description: The patient's age in whole years on the last day of the ![](<#Measurement Period>) measurement period.
@rationale: Measures apply age limits. Anchoring the age to the last day gives each patient one age per period. The run finds ![](<#Age At End Of Period>) patients with an age.
@guidance: A birthday on the last day of the period counts, so that patient has the higher age. A patient with no birth date has no age, so an age limit does not count them.
*/
define "Age At End Of Period":
  AgeInYearsAt(date from end of "Measurement Period")

/*
@description: The year before the start of the ![](<#Measurement Period>) measurement period, and the period itself. An advanced illness diagnosis counts when its span overlaps this window.
*/
define "Advanced Illness Window":
  Interval[start of "Measurement Period" - 1 year, end of "Measurement Period"]

/*
@description: A [hospice encounter](<#Hospice Encounter>) that meets all of these:
@include:
  - the encounter is [finished](#L2)
  - its period [overlaps](#L3) the ![](<#Measurement Period>) measurement period, by day
@guidance: Overlap is enough, so an encounter that starts before the period and ends in it still counts. The run finds ![](<#Hospice Encounters?unit=records>) encounters.
*/
define "Hospice Encounters":
  [Encounter: "Hospice Encounter"] Hospice
    where Hospice.status = 'finished'
      and Hospice.period overlaps day of "Measurement Period"

/*
@description: A [hospice care](<#Hospice Care>) procedure that meets all of these:
@include:
  - the procedure is [completed](#L2)
  - its performed time [overlaps](#L3) the ![](<#Measurement Period>) measurement period, by day
@guidance: A procedure that is not completed does not count. The run finds ![](<#Hospice Procedures?unit=records>) procedures.
*/
define "Hospice Procedures":
  [Procedure: "Hospice Care"] Hospice
    where Hospice.isDone()
      and Hospice.performedInterval() overlaps day of "Measurement Period"

/*
@description: An encounter that meets all of these:
@include:
  - the encounter is [finished](#L2)
  - its discharge disposition is a [hospice discharge](<#Discharge To Hospice>)
  - it [ends](#L4) in the ![](<#Measurement Period>) measurement period, by day
@guidance: An encounter with no discharge disposition does not count. The run finds ![](<#Discharges To Hospice?unit=records>) encounters.
*/
define "Discharges To Hospice":
  [Encounter] Discharge
    where Discharge.status = 'finished'
      and Discharge.hospitalization.dischargeDisposition in "Discharge To Hospice"
      and end of Discharge.period during day of "Measurement Period"

/*
@description: A [hospice referral](<#Hospice Referral>) that meets all of these:
@include:
  - the referral is an [order that was placed](#L2)
  - it was [written](#L3) in the ![](<#Measurement Period>) measurement period, by day
@guidance: A referral that is a draft, a proposal, on hold, revoked or entered in error does not count. The run finds ![](<#Hospice Referrals?unit=records>) referrals.
*/
define "Hospice Referrals":
  [ServiceRequest: "Hospice Referral"] Referral
    where Referral.isOrdered()
      and Referral.authoredOn during day of "Measurement Period"

/*
@description: The patient had any of these in the ![](<#Measurement Period>) measurement period:
@include:
  - [hospice encounters](<#Hospice Encounters>)
  - [hospice procedures](<#Hospice Procedures>)
  - [discharges to hospice](<#Discharges To Hospice>)
  - [hospice referrals](<#Hospice Referrals>)
@guidance: Any one of these is enough. The run finds ![](<#Has Hospice Services>) patients.
*/
define "Has Hospice Services":
  exists "Hospice Encounters"
    or exists "Hospice Procedures"
    or exists "Discharges To Hospice"
    or exists "Hospice Referrals"

/*
@description: A diagnosis of [palliative care](<#Palliative Care>), on the [problem list](<#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Palliative Care>) or as an [encounter diagnosis](<#ConditionEncounterDiagnosis?kind=retrieve&valueset=Palliative Care>). It meets both of these:
@include:
  - it is [neither refuted nor entered in error](#L3)
  - its span [overlaps](#L4) the ![](<#Measurement Period>) measurement period, by day
@guidance: A diagnosis with no abatement counts from its onset onward. The run finds ![](<#Palliative Care Diagnoses?unit=records>) diagnoses.
*/
define "Palliative Care Diagnoses":
  ([ConditionProblemsHealthConcerns: "Palliative Care"]
    union [ConditionEncounterDiagnosis: "Palliative Care"]) Palliative
    where Palliative.isNotRefuted()
      and Palliative.prevalenceInterval() overlaps day of "Measurement Period"

/*
@description: A [palliative care intervention](<#Palliative Care Intervention>) that meets all of these:
@include:
  - the procedure is [completed](#L2)
  - its performed time [overlaps](#L3) the ![](<#Measurement Period>) measurement period, by day
@guidance: A procedure that is not completed does not count. The run finds ![](<#Palliative Care Interventions?unit=records>) interventions.
*/
define "Palliative Care Interventions":
  [Procedure: "Palliative Care Intervention"] Palliative
    where Palliative.isDone()
      and Palliative.performedInterval() overlaps day of "Measurement Period"

/*
@description: A [palliative care referral](<#Palliative Care Referral>) that meets all of these:
@include:
  - the referral is an [order that was placed](#L2)
  - it was [written](#L3) in the ![](<#Measurement Period>) measurement period, by day
@guidance: A referral that is a draft, a proposal, on hold, revoked or entered in error does not count. The run finds ![](<#Palliative Care Referrals?unit=records>) referrals.
*/
define "Palliative Care Referrals":
  [ServiceRequest: "Palliative Care Referral"] Referral
    where Referral.isOrdered()
      and Referral.authoredOn during day of "Measurement Period"

/*
@description: The patient had any of these in the ![](<#Measurement Period>) measurement period:
@include:
  - a [palliative care diagnosis](<#Palliative Care Diagnoses>)
  - a [palliative care intervention](<#Palliative Care Interventions>)
  - a [palliative care referral](<#Palliative Care Referrals>)
@guidance: Any one of these is enough. The run finds ![](<#Has Palliative Care>) patients.
*/
define "Has Palliative Care":
  exists "Palliative Care Diagnoses"
    or exists "Palliative Care Interventions"
    or exists "Palliative Care Referrals"

/*
@description: An order for a [mobility, bed or oxygen device](<#Frailty Device>) that meets all of these:
@include:
  - the order is [placed](#L2)
  - it was [written](#L3) in the ![](<#Measurement Period>) measurement period, by day
@guidance: A device request that is a draft, a proposal, on hold, revoked or entered in error does not count. The run finds ![](<#Frailty Devices Ordered?unit=records>) orders.
*/
define "Frailty Devices Ordered":
  [DeviceRequest: "Frailty Device"] Device
    where Device.isOrdered()
      and Device.authoredOn during day of "Measurement Period"

/*
@description: A [frailty](<#Frailty Diagnosis>) diagnosis, on the [problem list](<#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Frailty Diagnosis>) or as an [encounter diagnosis](<#ConditionEncounterDiagnosis?kind=retrieve&valueset=Frailty Diagnosis>). It meets both of these:
@include:
  - it is [neither refuted nor entered in error](#L3)
  - its span [overlaps](#L4) the ![](<#Measurement Period>) measurement period, by day
@guidance: A diagnosis with no abatement counts from its onset onward. The run finds ![](<#Frailty Diagnoses?unit=records>) diagnoses.
*/
define "Frailty Diagnoses":
  ([ConditionProblemsHealthConcerns: "Frailty Diagnosis"]
    union [ConditionEncounterDiagnosis: "Frailty Diagnosis"]) Frailty
    where Frailty.isNotRefuted()
      and Frailty.prevalenceInterval() overlaps day of "Measurement Period"

/*
@description: The patient shows frailty in the ![](<#Measurement Period>) measurement period, by any one of these:
@include:
  - [a frailty device order](<#Frailty Devices Ordered>)
  - [a frailty diagnosis](<#Frailty Diagnoses>)
@guidance: Either one is enough. The run finds ![](<#Has Frailty>) patients.
*/
define "Has Frailty":
  exists "Frailty Devices Ordered"
    or exists "Frailty Diagnoses"

/*
@description: An [advanced illness](<#Advanced Illness>) diagnosis, recorded as an encounter diagnosis, that meets all of these:
@include:
  - it is [neither refuted nor entered in error](#L2)
  - its span [overlaps](#L3) the [advanced illness window](<#Advanced Illness Window>), by day
@guidance: A diagnosis with no abatement counts from its onset onward. The run finds ![](<#Advanced Illness Diagnoses?unit=records>) diagnoses.
*/
define "Advanced Illness Diagnoses":
  [ConditionEncounterDiagnosis: "Advanced Illness"] Illness
    where Illness.isNotRefuted()
      and Illness.prevalenceInterval() overlaps day of "Advanced Illness Window"

/*
@description: The dates on which the patient had an [outpatient visit](<#Outpatient Visit>) that carries an advanced illness diagnosis. Each date counts once. The visit must meet all of these:
@include:
  - the visit is [finished](#L4)
  - an [advanced illness diagnosis](<#Advanced Illness Diagnoses>) [refers to the visit](#L3)
  - the visit lies [wholly within](#L5) the [advanced illness window](<#Advanced Illness Window>), by day
@guidance: A visit that starts on one day and ends on a later day counts on the day it started. The run finds ![](<#Advanced Illness Visit Dates?unit=records>) dates.
*/
define "Advanced Illness Visit Dates":
  distinct ([Encounter: "Outpatient Visit"] Visit
    with "Advanced Illness Diagnoses" Illness
      such that Illness.encounter.references(Visit)
    where Visit.status = 'finished'
      and Visit.period during day of "Advanced Illness Window"
    return date from start of Visit.period)

/*
@description: An [inpatient admission](<#Inpatient Admission>) that meets all of these:
@include:
  - the admission is [finished](#L4)
  - an [advanced illness diagnosis](<#Advanced Illness Diagnoses>) [refers to the admission](#L3)
  - its period [lies wholly within](#L5) the [advanced illness window](<#Advanced Illness Window>), by day
@guidance: An admission that runs past the end of the window does not count. The run finds ![](<#Advanced Illness Stays?unit=records>) admissions.
*/
define "Advanced Illness Stays":
  [Encounter: "Inpatient Admission"] Stay
    with "Advanced Illness Diagnoses" Illness
      such that Illness.encounter.references(Stay)
    where Stay.status = 'finished'
      and Stay.period during day of "Advanced Illness Window"

/*
@description: A [dementia medication](<#Dementia Medication>) order that meets all of these:
@include:
  - the order is [placed](#L2)
  - it was [written](#L3) in the [advanced illness window](<#Advanced Illness Window>), by day
@guidance: Only orders that are active or completed, with an order intent, count. The run finds ![](<#Dementia Medication Orders?unit=records>) orders.
*/
define "Dementia Medication Orders":
  [MedicationRequest: "Dementia Medication"] Order
    where Order.isOrdered()
      and Order.authoredOn during day of "Advanced Illness Window"

/*
@description: The patient has an advanced illness, shown by any one of these:
@include:
  - on [2 or more](#L1) [outpatient visit dates](<#Advanced Illness Visit Dates>)
  - on an [inpatient stay](<#Advanced Illness Stays>)
  - with a [dementia medication order](<#Dementia Medication Orders>)
@guidance: Any one of these is enough. The run finds ![](<#Has Advanced Illness>) patients.
*/
define "Has Advanced Illness":
  Count("Advanced Illness Visit Dates") >= 2
    or exists "Advanced Illness Stays"
    or exists "Dementia Medication Orders"

/*
@description: Patients [66 or older](#L1) at the end of the ![](<#Measurement Period>) measurement period who meet both of these:
@include:
  - they show [frailty](<#Has Frailty>)
  - they have an [advanced illness](<#Has Advanced Illness>)
@guidance: Age is read on the last day of the period. The run finds ![](<#Has Frailty With Advanced Illness>) patients.
*/
define "Has Frailty With Advanced Illness":
  "Age At End Of Period" >= 66
    and "Has Frailty"
    and "Has Advanced Illness"

/*
@description: The patient had one of these on or before the end of the ![](<#Measurement Period>) measurement period:
@include:
  - a [kidney failure](<#Kidney Failure>) diagnosis that is [neither refuted nor entered in error](#L3) and [starts](#L4) by then
  - a [completed](#L6) [dialysis or kidney transplant](<#Dialysis Or Kidney Transplant>) procedure that [starts](#L7) by then
@rationale: Kidney failure and dialysis change the treatment a patient needs, so a routine measure target may not fit.
@guidance: A diagnosis or procedure that starts after the period ends does not count. The run finds ![](<#Has End Stage Kidney Disease>) patients.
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
@description: A [pregnancy](#Pregnancy) diagnosis, on the [problem list](#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Pregnancy) or as an [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve&valueset=Pregnancy). It meets both of these:
@include:
  - it is [neither refuted nor entered in error](#L3)
  - its span [overlaps](#L4) the ![](<#Measurement Period>) measurement period, by day
@rationale: Pregnancy changes the treatment a patient needs, so a routine measure target may not fit.
@guidance: A diagnosis with no abatement counts from its onset onward. The run finds ![](<#Pregnant During Period>) patients.
*/
define "Pregnant During Period":
  exists (([ConditionProblemsHealthConcerns: "Pregnancy"]
    union [ConditionEncounterDiagnosis: "Pregnancy"]) PregnancyDiagnosis
      where PregnancyDiagnosis.isNotRefuted()
        and PregnancyDiagnosis.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: A patient who meets any one of these three conditions is excluded:
@include:
  - [hospice services](<#Has Hospice Services>) in the period
  - [palliative care](<#Has Palliative Care>) in the period
  - [frailty with advanced illness](<#Has Frailty With Advanced Illness>)
@guidance: Pregnancy is not in this group. See `Pregnant During Period` for it. The run finds ![](<#Standard Exclusions>) patients.
*/
define "Standard Exclusions":
  "Has Hospice Services"
    or "Has Palliative Care"
    or "Has Frailty With Advanced Illness"
