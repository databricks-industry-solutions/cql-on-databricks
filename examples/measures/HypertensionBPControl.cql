/*
@description: Adults aged 18 to 85 inclusive at the end of the period, with hypertension. Their most recent
  blood pressure in the period has a systolic value below 140 mmHg and a diastolic value below 90 mmHg.
@intent: Move more adults with hypertension to a controlled blood pressure. This example shows the parts of a
  proportion measure: an initial population, a denominator, exclusions and a numerator.
@clinicalRationale: Controlling high blood pressure lowers the risk of heart attack, stroke and kidney
  disease.
@scope: Adults with a [hypertension diagnosis](<#Has Hypertension>) and a qualifying outpatient visit in the
  ![](<#Measurement Period>) measurement period. The measure reads QI-Core 6.0.0 resources.
@nonGoal: This is not a published measure. It is an example, written for this repository.
@nonGoal: Readings are not reduced to the lowest reading of the day.
@nonGoal: Readings taken in an emergency or inpatient setting still count.
@guidance: A higher rate is better. The measurement period is chosen when the measure runs. A hypertension
  diagnosis must start before the day six months after the period starts, which is June 30 for a calendar
  year. Patients in hospice or palliative care, with kidney failure, dialysis or a kidney transplant, or
  pregnant during the period are excluded. A patient with no reading in the period is not in the numerator.
@howToRead: Each criterion starts with the patients it is about. Words in the text link to the lines of the
  logic that decide them. Figures count patients, unless the text says it counts records. Figures stay empty
  until the measure runs.
*/
library HypertensionBPControl version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include MeasureCommon version '1.0.0' called Common

codesystem "LOINC": 'http://loinc.org'

valueset "Essential Hypertension": 'http://example.org/fhir/ValueSet/essential-hypertension'
valueset "Kidney Failure": 'http://example.org/fhir/ValueSet/kidney-failure'
valueset "Dialysis Or Kidney Transplant": 'http://example.org/fhir/ValueSet/dialysis-or-kidney-transplant'
valueset "Pregnancy": 'http://example.org/fhir/ValueSet/pregnancy'

code "Blood pressure panel": '85354-9' from "LOINC" display 'Blood pressure panel with all children optional'
code "Systolic blood pressure": '8480-6' from "LOINC" display 'Systolic blood pressure'
code "Diastolic blood pressure": '8462-4' from "LOINC" display 'Diastolic blood pressure'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: A hypertension diagnosis on the [problem list](#ConditionProblemsHealthConcerns?kind=retrieve) or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3). It is [present on some day
  of the period](#L4), and it [starts before the day six months after the period starts](#L5). ![](<#Has Hypertension>) patients have this diagnosis.
@rationale: A diagnosis made late in the period leaves little time to bring blood pressure under control. The
  start date limit keeps the diagnosis early enough to act on.
@guidance: A diagnosis that starts later in the period does not count, even if the patient still has it at the
  end of the period.
*/
define "Has Hypertension":
  exists (([ConditionProblemsHealthConcerns: "Essential Hypertension"]
    union [ConditionEncounterDiagnosis: "Essential Hypertension"]) Hypertension
    where Hypertension.isNotRefuted()
      and Hypertension.prevalencePeriod() overlaps day of "Measurement Period"
      and start of Hypertension.prevalencePeriod() before day of (start of "Measurement Period" + 6 months))

/*
@description: Adults who are [18 to 85 inclusive at the end of the period](#L1), with a [hypertension
  diagnosis](<#Has Hypertension>) and a [qualifying visit](<#Common.Qualifying Encounters>) in the period.
  Ages of the patients in this group, at the start of the period: ![](<#Initial Population?show=histogram&by=age>)
@guidance: Age for the limit is taken on the last day of the period. A patient who turns 86 during the period
  does not count. The chart groups patients by age at the start of the period, so its bands can differ from
  the limit.
*/
define "Initial Population":
  Common."Age At End Of Period" in Interval[18, 85]
    and "Has Hypertension"
    and exists Common."Qualifying Encounters"

/*
@description: Adults aged 18 to 85 inclusive at the end of the period, with [hypertension](<#Has Hypertension>) and a qualifying visit in the period. ![](#Denominator) patients fall in this group.
*/
define "Denominator":
  "Initial Population"

/*
@description: The patient is left out when any one of these holds:
@exclude:
  - [Hospice care](<#Common.In Hospice Care>) during the period, or a discharge to hospice in the period
  - A [palliative care diagnosis](<#Common.Has Palliative Care>) that overlaps the period
  - [Kidney failure](<#Has Kidney Failure>), dialysis or a kidney transplant that starts on or before the last day of the period
  - A [pregnancy](<#Pregnant During Period>) during the period
  ![](<#Denominator Exclusions>) patients are left out.
@rationale: Care goals change in hospice and palliative care. Pregnancy has its own blood pressure targets.
*/
define "Denominator Exclusions":
  Common."In Hospice Care"
    or Common."Has Palliative Care"
    or "Has Kidney Failure"
    or "Pregnant During Period"

/*
@description: A kidney failure diagnosis on the [problem list](#ConditionProblemsHealthConcerns?kind=retrieve) or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3). It must [start on or
  before the last day of the period](#L4). A [dialysis or kidney transplant](#Procedure?kind=retrieve) that is
  [completed](#L6) and [started on or before the last day of the period](#L7). ![](<#Has Kidney Failure>) patients
  have one of these.
@guidance: Kidney failure counts up to the last day of the period. The hypertension diagnosis has an earlier
  limit, so a kidney diagnosis made late in the period still excludes the patient.
*/
define "Has Kidney Failure":
  exists (([ConditionProblemsHealthConcerns: "Kidney Failure"]
    union [ConditionEncounterDiagnosis: "Kidney Failure"]) KidneyFailure
      where KidneyFailure.isNotRefuted()
        and start of KidneyFailure.prevalencePeriod() on or before day of end of "Measurement Period")
    or exists ([Procedure: "Dialysis Or Kidney Transplant"] KidneyProcedure
      where KidneyProcedure.status = 'completed'
        and start of KidneyProcedure.performedPeriod() on or before day of end of "Measurement Period")

/*
@description: A pregnancy diagnosis on the [problem list](#ConditionProblemsHealthConcerns?kind=retrieve) or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3) and is [present on some day
  of the period](#L4). ![](<#Pregnant During Period>) patients were pregnant at some point in the period.
*/
define "Pregnant During Period":
  exists (([ConditionProblemsHealthConcerns: "Pregnancy"]
    union [ConditionEncounterDiagnosis: "Pregnancy"]) Pregnancy
      where Pregnancy.isNotRefuted()
        and Pregnancy.prevalencePeriod() overlaps day of "Measurement Period")

/*
@description: [Blood pressure readings](#USCoreBloodPressureProfile?kind=retrieve) that are [final, amended or
  corrected](#L2), are [dated in the period](#L3), and have a [systolic value](#L5) and a [diastolic
  value](#L7). The period holds ![](<#Blood Pressure Readings?unit=records>) readings that meet all of these.
@rationale: Control needs both numbers. A reading with only one value cannot show it.
*/
define "Blood Pressure Readings":
  [USCoreBloodPressureProfile: "Blood pressure panel"] Reading
    where Reading.status in { 'final', 'amended', 'corrected' }
      and Reading.latestReading() during day of "Measurement Period"
      and exists (Reading.component Systolic
        where Systolic.code ~ "Systolic blood pressure" and Systolic.value is not null)
      and exists (Reading.component Diastolic
        where Diastolic.code ~ "Diastolic blood pressure" and Diastolic.value is not null)

/*
@description: The last reading in the period, the one with [no reading in the period taken after it](#L2-L3).
  ![](<#Most Recent Blood Pressure>) patients have one.
@guidance: If two readings share the latest time, the one with the lower id is taken.
*/
define "Most Recent Blood Pressure":
  First("Blood Pressure Readings" Reading
    where not exists ("Blood Pressure Readings" Later
      where Later.latestReading() after Reading.latestReading())
    sort by id)

/*
@description: The systolic value of the [most recent reading](<#Most Recent Blood Pressure>), taken from its
  [systolic part](#L4). ![](<#Most Recent Systolic>) patients have a systolic value.
*/
define "Most Recent Systolic":
  First("Blood Pressure Readings" Reading
    where Reading.id = "Most Recent Blood Pressure".id
    return First(Reading.component Systolic
      where Systolic.code ~ "Systolic blood pressure"
      return Systolic.value as Quantity))

/*
@description: The diastolic value of the [most recent reading](<#Most Recent Blood Pressure>), taken from its
  [diastolic part](#L4). ![](<#Most Recent Diastolic>) patients have a diastolic value.
*/
define "Most Recent Diastolic":
  First("Blood Pressure Readings" Reading
    where Reading.id = "Most Recent Blood Pressure".id
    return First(Reading.component Diastolic
      where Diastolic.code ~ "Diastolic blood pressure"
      return Diastolic.value as Quantity))

/*
@description: The most recent systolic value is [below 140 mmHg](#L1). A value of exactly 140 does not count.
  ![](<#Systolic Below 140>) patients meet this.
*/
define "Systolic Below 140":
  "Most Recent Systolic" < 140 'mm[Hg]'

/*
@description: The most recent diastolic value is [below 90 mmHg](#L1). A value of exactly 90 does not count.
  ![](<#Diastolic Below 90>) patients meet this.
*/
define "Diastolic Below 90":
  "Most Recent Diastolic" < 90 'mm[Hg]'

/*
@description: Patients whose most recent blood pressure in the period has a [systolic value below
  140](<#Systolic Below 140>) and a [diastolic value below 90](<#Diastolic Below 90>) mmHg. Of the patients
  counted, ![](#Numerator?show=progress) are at target.
@guidance: A patient with no reading in the period is not in the numerator. Both values must come from the
  same reading, the most recent one.
*/
define "Numerator":
  "Systolic Below 140"
    and "Diastolic Below 90"
