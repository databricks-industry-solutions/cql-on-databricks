/*
@description: Adults aged 18 to 75 inclusive at the end of the period, with diabetes. Their most recent HbA1c
  in the period is above 9%, their most recent test has no result, or they had no HbA1c test in the period.
@intent: Bring blood sugar under control in adults with diabetes, and test each of them in the period. A
  missing test counts against the patient, so the numerator is the gap in care.
@clinicalRationale: Poorly controlled blood sugar raises the risk of diabetes complications, and a missing
  test is a gap in care.
@scope: Adults with a diabetes diagnosis and a qualifying outpatient visit in the ![](<#Measurement Period>)
  measurement period. The measure reads QI-Core 6.0.0 resources.
@nonGoal: This is not a published measure. It is an example, written for this repository.
@nonGoal: Glucose management indicator readings are not counted.
@guidance: A lower rate is better. A test with no result counts as poor control, and so does no test in the
  period. Patients in hospice or palliative care are excluded. The measurement period is chosen when the
  measure runs.
@howToRead: Each criterion starts with the patients it is about. Words in the text link to the lines of the
  logic that decide them. Figures count patients, unless the text says it counts records. Figures stay empty
  until the measure runs.
*/
library DiabetesHighOrMissingA1c version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include MeasureCommon version '1.0.0' called Common

valueset "Diabetes": 'http://example.org/fhir/ValueSet/diabetes'
valueset "HbA1c Lab Test": 'http://example.org/fhir/ValueSet/hba1c-lab-test'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: A diabetes diagnosis on the [problem list](#ConditionProblemsHealthConcerns?kind=retrieve) or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3) and is [present on some day
  of the period](#L4). ![](<#Has Diabetes>) patients have diabetes in the period.
*/
define "Has Diabetes":
  exists (([ConditionProblemsHealthConcerns: "Diabetes"]
    union [ConditionEncounterDiagnosis: "Diabetes"]) Diabetes
      where Diabetes.isNotRefuted()
        and Diabetes.prevalencePeriod() overlaps day of "Measurement Period")

/*
@description: Adults who are [18 to 75 inclusive at the end of the period](#L1), with [diabetes](<#Has Diabetes>) and a [qualifying visit](<#Common.Qualifying Encounters>) in the period. Sex of the patients in
  this group: ![](<#Initial Population?show=histogram&by=sex>)
@guidance: Age for the limit is taken on the last day of the period. A patient who turns 76 during the period
  does not count.
*/
define "Initial Population":
  Common."Age At End Of Period" in Interval[18, 75]
    and "Has Diabetes"
    and exists Common."Qualifying Encounters"

/*
@description: Adults aged 18 to 75 inclusive at the end of the period who have [diabetes](<#Has Diabetes>) and
  a qualifying visit in the period. ![](#Denominator) patients fall in this group.
*/
define "Denominator":
  "Initial Population"

/*
@description: The patient is left out when any one of these holds:
@exclude:
  - [Hospice care](<#Common.In Hospice Care>) during the period, or a discharge to hospice in the period
  - A [palliative care diagnosis](<#Common.Has Palliative Care>) that overlaps the period
  ![](<#Denominator Exclusions>) patients are left out.
@rationale: Care goals change in hospice and palliative care, so a glucose target may not fit the patient.
*/
define "Denominator Exclusions":
  Common."In Hospice Care"
    or Common."Has Palliative Care"

/*
@description: [HbA1c tests](#LaboratoryResultObservation?kind=retrieve) that are [final, amended or corrected](#L2) and
  have a [result dated in the period](#L3). The period holds ![](<#HbA1c Tests In Period?unit=records>) tests.
*/
define "HbA1c Tests In Period":
  [LaboratoryResultObservation: "HbA1c Lab Test"] Test
    where Test.status in { 'final', 'amended', 'corrected' }
      and Test.latestResult() during day of "Measurement Period"

/*
@description: The last HbA1c test in the period, the one with [no later test in the period](#L2-L3). ![](<#Most Recent HbA1c>) patients have one.
@guidance: If two tests share the latest time, the one with the lower id is taken.
*/
define "Most Recent HbA1c":
  First("HbA1c Tests In Period" Test
    where not exists ("HbA1c Tests In Period" Later
      where Later.latestResult() after Test.latestResult())
    sort by id)

/*
@description: The most recent HbA1c result is [above 9%](#L1). A result of exactly 9% does not count. ![](<#Most Recent HbA1c Above 9 Percent>) patients meet this.
*/
define "Most Recent HbA1c Above 9 Percent":
  ("Most Recent HbA1c".value as Quantity) > 9 '%'

/*
@description: The patient had an [HbA1c test](<#Most Recent HbA1c>) in the period, and that test has no
  result. ![](<#Most Recent HbA1c Has No Result>) patients meet this.
@rationale: A test with no result cannot show that glucose is under control, so the measure counts it as poor
  control.
*/
define "Most Recent HbA1c Has No Result":
  "Most Recent HbA1c" is not null
    and "Most Recent HbA1c".value is null

/*
@description: The patient had no [HbA1c test](<#HbA1c Tests In Period>) in the period, with or without a
  result. ![](<#No HbA1c In Period>) patients had none.
*/
define "No HbA1c In Period":
  not exists "HbA1c Tests In Period"

/*
@description: Patients with a gap in HbA1c care, meaning any one of these holds:
@include:
  - Their [most recent HbA1c is above 9%](<#Most Recent HbA1c Above 9 Percent>)
  - Their [most recent test has no result](<#Most Recent HbA1c Has No Result>)
  - They had [no HbA1c test in the period](<#No HbA1c In Period>)
  Of the patients counted, ![](#Numerator?show=progress) have a gap in care.
*/
define "Numerator":
  "Most Recent HbA1c Above 9 Percent"
    or "Most Recent HbA1c Has No Result"
    or "No HbA1c In Period"
