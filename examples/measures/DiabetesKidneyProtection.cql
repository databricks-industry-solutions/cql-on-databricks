/*
@description: Adults 18 to 80 with diabetes and chronic kidney disease who, in the measurement period, were covered
  by a renin-angiotensin blocker for at least 180 days, were on an SGLT2 inhibitor, and had their kidney function,
  urine albumin and potassium checked.
@intent: An example proportion measure, written for this repository, in the shape of published FHIR quality
  measures. It exercises medication coverage, repeated results apart in time, most-recent results, shared
  exclusions, exceptions and stratifiers.
@scope: QI-Core 6.0.0. Chronic kidney disease is persistent albuminuria (two urine albumin-to-creatinine ratios of
  30 mg/g or more at least 90 days apart in the two years to the end of the period), a stage 3 or 4 diagnosis, or
  a most recent eGFR below 60.
@nonGoal: Not a published measure, and not clinical guidance. Doses are not checked against kidney function.
@guidance: Higher is better. The measurement period is passed in at run time.
*/
library DiabetesKidneyProtection version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include CommonExclusions version '1.0.0' called Exclusions
include MedicationCoverage version '1.0.0' called Coverage
include PayerCategory version '1.0.0' called Payer

valueset "Diabetes": 'http://example.org/fhir/ValueSet/diabetes'
valueset "Outpatient Visit": 'http://example.org/fhir/ValueSet/outpatient-visit'
valueset "Chronic Kidney Disease Stage 3 Or 4": 'http://example.org/fhir/ValueSet/chronic-kidney-disease-stage-3-or-4'
valueset "Urine Albumin Creatinine Ratio": 'http://example.org/fhir/ValueSet/urine-albumin-creatinine-ratio'
valueset "Estimated Glomerular Filtration Rate": 'http://example.org/fhir/ValueSet/estimated-glomerular-filtration-rate'
valueset "Serum Potassium": 'http://example.org/fhir/ValueSet/serum-potassium'
valueset "Renin Angiotensin Blocker": 'http://example.org/fhir/ValueSet/renin-angiotensin-blocker'
valueset "SGLT2 Inhibitor": 'http://example.org/fhir/ValueSet/sglt2-inhibitor'
valueset "Renin Angiotensin Blocker Intolerance": 'http://example.org/fhir/ValueSet/renin-angiotensin-blocker-intolerance'
valueset "Medical Reason Not Given": 'http://example.org/fhir/ValueSet/medical-reason-not-given'
valueset "Patient Objection": 'http://example.org/fhir/ValueSet/patient-objection'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The measurement period as dates, for comparing with medication supply periods.
*/
define "Measurement Period Dates":
  Interval[date from start of "Measurement Period", date from end of "Measurement Period"]

/*
@description: The two years to the end of the measurement period: the window for persistent albuminuria.
*/
define "Kidney Review Window":
  Interval[end of "Measurement Period" - 2 years, end of "Measurement Period"]

/*
@description: The patient has diabetes, from the problem list or an encounter, overlapping the period.
*/
define "Has Diabetes":
  exists (([ConditionProblemsHealthConcerns: "Diabetes"]
    union [ConditionEncounterDiagnosis: "Diabetes"]) DiabetesDiagnosis
      where DiabetesDiagnosis.isNotRefuted()
        and DiabetesDiagnosis.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: Finished outpatient, telehealth or preventive visits in the measurement period.
*/
define "Qualifying Visits":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Measurement Period"

/*
@description: Urine albumin-to-creatinine ratios in the measurement period, whatever their value.
*/
define "Albumin Results In Period":
  [LaboratoryResultObservation: "Urine Albumin Creatinine Ratio"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: Urine albumin-to-creatinine ratios of 30 mg/g or more in the kidney review window.
*/
define "Elevated Albumin Results":
  [LaboratoryResultObservation: "Urine Albumin Creatinine Ratio"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Kidney Review Window"
      and (Result.value as Quantity) >= 30 'mg/g'

/*
@description: Two elevated albumin results at least 90 days apart.
*/
define "Persistent Albuminuria":
  exists (from
    "Elevated Albumin Results" FirstResult,
    "Elevated Albumin Results" LaterResult
    where days between FirstResult.resultTime() and LaterResult.resultTime() >= 90)

/*
@description: eGFR results in the measurement period.
*/
define "eGFR Results In Period":
  [LaboratoryResultObservation: "Estimated Glomerular Filtration Rate"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: The last eGFR result in the measurement period.
*/
define "Most Recent eGFR Result":
  Last("eGFR Results In Period" Result
    sort by $this.resultTime())

/*
@description: The value of the most recent eGFR result.
*/
define "Most Recent eGFR":
  "Most Recent eGFR Result".value as Quantity

/*
@description: A stage 3 or 4 chronic kidney disease diagnosis that overlaps the period.
*/
define "Has Stage 3 Or 4 Diagnosis":
  exists (([ConditionProblemsHealthConcerns: "Chronic Kidney Disease Stage 3 Or 4"]
    union [ConditionEncounterDiagnosis: "Chronic Kidney Disease Stage 3 Or 4"]) KidneyDisease
      where KidneyDisease.isNotRefuted()
        and KidneyDisease.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: The patient has chronic kidney disease: persistent albuminuria, a stage 3 or 4 diagnosis, or a most
  recent eGFR below 60.
*/
define "Has Chronic Kidney Disease":
  "Persistent Albuminuria"
    or "Has Stage 3 Or 4 Diagnosis"
    or "Most Recent eGFR" < 60 'mL/min/{1.73_m2}'

/*
@description: Adults 18 to 80 at the end of the period with diabetes, chronic kidney disease and a qualifying visit.
*/
define "Initial Population":
  Exclusions."Age At End Of Period" in Interval[18, 80]
    and "Has Diabetes"
    and "Has Chronic Kidney Disease"
    and exists "Qualifying Visits"

/*
@description: Everyone in the initial population.
*/
define "Denominator":
  "Initial Population"

/*
@description: The most recent eGFR is below 20, where these therapies are no longer started.
*/
define "Advanced Kidney Failure By eGFR":
  "Most Recent eGFR" < 20 'mL/min/{1.73_m2}'

/*
@description: Patients with the standard exclusions, end-stage kidney disease, an eGFR below 20, or a pregnancy.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"
    or Exclusions."Has End Stage Kidney Disease"
    or Exclusions."Pregnant During Period"
    or "Advanced Kidney Failure By eGFR"

/*
@description: Renin-angiotensin blocker orders whose supply overlaps the measurement period.
*/
define "Renin Angiotensin Blocker Orders":
  [MedicationRequest: "Renin Angiotensin Blocker"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Measurement Period Dates"

/*
@description: The days of the measurement period covered by a renin-angiotensin blocker.
*/
define "Renin Angiotensin Blocker Days":
  Coverage.daysCovered(Coverage.supplyPeriods("Renin Angiotensin Blocker Orders"), "Measurement Period Dates")

/*
@description: Covered by a renin-angiotensin blocker for at least 180 days of the period.
*/
define "On Renin Angiotensin Blocker":
  "Renin Angiotensin Blocker Days" >= 180

/*
@description: SGLT2 inhibitor orders whose supply overlaps the measurement period.
*/
define "SGLT2 Inhibitor Orders":
  [MedicationRequest: "SGLT2 Inhibitor"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Measurement Period Dates"

/*
@description: On an SGLT2 inhibitor at some point in the period.
*/
define "On SGLT2 Inhibitor":
  exists "SGLT2 Inhibitor Orders"

/*
@description: Potassium results in the measurement period.
*/
define "Potassium Results In Period":
  [LaboratoryResultObservation: "Serum Potassium"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: Kidney function, urine albumin and potassium were all checked in the period.
*/
define "Kidney Monitoring Complete":
  exists "eGFR Results In Period"
    and exists "Albumin Results In Period"
    and exists "Potassium Results In Period"

/*
@description: Covered by a renin-angiotensin blocker for 180 days, on an SGLT2 inhibitor, and fully monitored.
*/
define "Numerator":
  "On Renin Angiotensin Blocker"
    and "On SGLT2 Inhibitor"
    and "Kidney Monitoring Complete"

/*
@description: A potassium of 5.5 mmol/L or more in the period.
*/
define "Has High Potassium":
  exists ("Potassium Results In Period" Result
    where (Result.value as Quantity) >= 5.5 'mmol/L')

/*
@description: A recorded intolerance of renin-angiotensin blockers, such as angioedema, on or before the end of
  the period.
*/
define "Has Blocker Intolerance":
  exists (([ConditionProblemsHealthConcerns: "Renin Angiotensin Blocker Intolerance"]
    union [ConditionEncounterDiagnosis: "Renin Angiotensin Blocker Intolerance"]) Intolerance
      where Intolerance.isNotRefuted()
        and Intolerance.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: A renin-angiotensin blocker not ordered in the period, for a medical reason or at the patient's
  request.
*/
define "Blocker Not Ordered For A Reason":
  exists ([MedicationNotRequested: "Renin Angiotensin Blocker"] NotOrdered
    where NotOrdered.authoredOn during day of "Measurement Period"
      and (NotOrdered.reasonCode in "Medical Reason Not Given"
        or NotOrdered.reasonCode in "Patient Objection"))

/*
@description: Patients with a high potassium, a blocker intolerance, or a blocker not ordered for a reason.
*/
define "Denominator Exceptions":
  "Has High Potassium"
    or "Has Blocker Intolerance"
    or "Blocker Not Ordered For A Reason"

/*
@description: Stratifier: 18 to 64 at the end of the period.
*/
define "Stratum Age 18 To 64":
  Exclusions."Age At End Of Period" in Interval[18, 64]

/*
@description: Stratifier: 65 to 80 at the end of the period.
*/
define "Stratum Age 65 To 80":
  Exclusions."Age At End Of Period" in Interval[65, 80]

/*
@description: Stratifier: the kidney function stage from the most recent eGFR, or Unknown with no result.
*/
define "Kidney Function Stage":
  case
    when "Most Recent eGFR" is null then 'Unknown'
    when "Most Recent eGFR" >= 60 'mL/min/{1.73_m2}' then 'G1-G2'
    when "Most Recent eGFR" >= 45 'mL/min/{1.73_m2}' then 'G3a'
    when "Most Recent eGFR" >= 30 'mL/min/{1.73_m2}' then 'G3b'
    when "Most Recent eGFR" >= 15 'mL/min/{1.73_m2}' then 'G4'
    else 'G5'
  end

/*
@description: Stratifier: the patient's payer category in the period.
*/
define "Payer Category":
  Payer."Payer"
