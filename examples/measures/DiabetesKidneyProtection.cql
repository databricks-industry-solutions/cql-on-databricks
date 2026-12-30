/*
@description: Adults aged 18 to 80 inclusive at the end of the period, with diabetes and chronic kidney
  disease. In the period, they were covered by a renin angiotensin blocker for at least 180 days of the
  period. They were also on an SGLT2 inhibitor, and their kidney function, urine albumin and potassium were
  checked.
@intent: Check that adults with diabetes and chronic kidney disease receive kidney protective therapy, and
  that their kidney function, urine albumin and potassium are monitored. This example shows medication
  coverage, repeated results, shared exclusions, exceptions and stratifiers.
@clinicalRationale: In people with diabetes and kidney disease, renin angiotensin blockers and SGLT2
  inhibitors slow the loss of kidney function. Regular checks of kidney function, urine albumin and potassium
  show whether the treatment works and is safe.
@scope: Adults aged 18 to 80 inclusive at the end of the period, with diabetes, chronic kidney disease and a
  qualifying visit in the ![](<#Measurement Period>) measurement period. The measure reads QI-Core 6.0.0
  resources.
@nonGoal: This is not a published measure, and it is not clinical guidance.
@nonGoal: Doses are not checked against kidney function.
@guidance: A higher rate is better. The measurement period is chosen when the measure runs. The renin
  angiotensin blocker must cover at least 180 days of the period. One SGLT2 inhibitor order in the period is
  enough. Kidney function, urine albumin and potassium must each be checked in the period.
@howToRead: Each criterion starts with the patients it is about. Words in the text link to the lines of the
  logic that decide them. Figures count patients, unless the text says it counts records. Figures stay empty
  until the measure runs.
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
@description: The measurement period as whole dates, from its first day to its last day. Medication supply
  periods are compared with these dates.
*/
define "Measurement Period Dates":
  Interval[date from start of "Measurement Period", date from end of "Measurement Period"]

/*
@description: The two years that end at the end of the period. Elevated albumin results are looked for in this
  window.
*/
define "Kidney Review Window":
  Interval[end of "Measurement Period" - 2 years, end of "Measurement Period"]

/*
@description: A [diabetes diagnosis](#ConditionProblemsHealthConcerns?kind=retrieve) on the problem list or in an
  [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3) and is [present on some day
  of the period](#L4). ![](<#Has Diabetes>) patients have diabetes in the period.
*/
define "Has Diabetes":
  exists (([ConditionProblemsHealthConcerns: "Diabetes"]
    union [ConditionEncounterDiagnosis: "Diabetes"]) DiabetesDiagnosis
      where DiabetesDiagnosis.isNotRefuted()
        and DiabetesDiagnosis.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: [Outpatient, telehealth or preventive visits](#Encounter?kind=retrieve) that are [finished](#L2) and whose
  period falls within the measurement period, [compared by day](#L3). The period holds ![](<#Qualifying Visits?unit=records>) visits.
*/
define "Qualifying Visits":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Measurement Period"

/*
@description: [Urine albumin creatinine ratio results](#LaboratoryResultObservation?kind=retrieve) that are [final,
  amended or corrected](#L2) and are [dated in the period](#L3), whatever their value. The period holds
  ![](<#Albumin Results In Period?unit=records>) results.
*/
define "Albumin Results In Period":
  [LaboratoryResultObservation: "Urine Albumin Creatinine Ratio"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: [Urine albumin creatinine ratio results](#LaboratoryResultObservation?kind=retrieve) that are [final,
  amended or corrected](#L2) and are [30 mg/g or more](#L4). Each is [dated in the two years that end at the
  end of the period](<#Kidney Review Window>). The window holds ![](<#Elevated Albumin Results?unit=records>) results.
@guidance: Both results must fall in the two years that end at the end of the period, not only the later one.
*/
define "Elevated Albumin Results":
  [LaboratoryResultObservation: "Urine Albumin Creatinine Ratio"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Kidney Review Window"
      and (Result.value as Quantity) >= 30 'mg/g'

/*
@description: Two [elevated albumin results](<#Elevated Albumin Results>) at least [90 days apart](#L4).
  ![](<#Persistent Albuminuria>) patients have it.
@guidance: The later result must come at least 90 days after the earlier one. A pair in the opposite order
  does not count.
*/
define "Persistent Albuminuria":
  exists (from
    "Elevated Albumin Results" FirstResult,
    "Elevated Albumin Results" LaterResult
    where days between FirstResult.resultTime() and LaterResult.resultTime() >= 90)

/*
@description: [Estimated glomerular filtration rate results](#LaboratoryResultObservation?kind=retrieve) that are [final,
  amended or corrected](#L2) and are [dated in the period](#L3). The period holds ![](<#eGFR Results In Period?unit=records>) results.
*/
define "eGFR Results In Period":
  [LaboratoryResultObservation: "Estimated Glomerular Filtration Rate"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: The last eGFR result in the period, by the time of the result. ![](<#Most Recent eGFR Result>)
  patients have one.
*/
define "Most Recent eGFR Result":
  Last("eGFR Results In Period" Result
    sort by $this.resultTime())

/*
@description: The value of the [most recent eGFR result](<#Most Recent eGFR Result>). ![](<#Most Recent eGFR>)
  patients have a value.
*/
define "Most Recent eGFR":
  "Most Recent eGFR Result".value as Quantity

/*
@description: A [stage 3 or 4 chronic kidney disease diagnosis](#ConditionProblemsHealthConcerns?kind=retrieve) on the
  problem list or in an [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve) that is [not refuted](#L3). It
  is [present on some day of the period](#L4). ![](<#Has Stage 3 Or 4 Diagnosis>) patients have one.
*/
define "Has Stage 3 Or 4 Diagnosis":
  exists (([ConditionProblemsHealthConcerns: "Chronic Kidney Disease Stage 3 Or 4"]
    union [ConditionEncounterDiagnosis: "Chronic Kidney Disease Stage 3 Or 4"]) KidneyDisease
      where KidneyDisease.isNotRefuted()
        and KidneyDisease.prevalenceInterval() overlaps day of "Measurement Period")

/*
@description: The patient has chronic kidney disease when any one of these holds:
@include:
  - [Persistent albuminuria](<#Persistent Albuminuria>)
  - A [stage 3 or 4 diagnosis](<#Has Stage 3 Or 4 Diagnosis>)
  - A most recent eGFR [below 60 mL/min per 1.73 m2](#L3)
  ![](<#Has Chronic Kidney Disease>) patients meet one of these.
*/
define "Has Chronic Kidney Disease":
  "Persistent Albuminuria"
    or "Has Stage 3 Or 4 Diagnosis"
    or "Most Recent eGFR" < 60 'mL/min/{1.73_m2}'

/*
@description: Adults who are [18 to 80 inclusive at the end of the period](#L1), with [diabetes](<#Has Diabetes>), [chronic kidney disease](<#Has Chronic Kidney Disease>), and a [qualifying visit](<#Qualifying Visits>) in the period. ![](<#Initial Population>) patients meet all three conditions.
*/
define "Initial Population":
  Exclusions."Age At End Of Period" in Interval[18, 80]
    and "Has Diabetes"
    and "Has Chronic Kidney Disease"
    and exists "Qualifying Visits"

/*
@description: Adults aged 18 to 80 inclusive at the end of the period with diabetes, chronic kidney disease
  and a qualifying visit in the period. ![](#Denominator) patients fall in this group.
*/
define "Denominator":
  "Initial Population"

/*
@description: The most recent eGFR is [below 20 mL/min per 1.73 m2](#L1). A value of exactly 20 does not
  count. ![](<#Advanced Kidney Failure By eGFR>) patients meet this.
@rationale: These therapies are no longer started at this level of kidney function.
*/
define "Advanced Kidney Failure By eGFR":
  "Most Recent eGFR" < 20 'mL/min/{1.73_m2}'

/*
@description: The patient is left out when any one of these holds:
@exclude:
  - [The standard exclusions](<#Exclusions.Standard Exclusions>): hospice services, palliative care, or frailty with advanced illness at age 66 or older
  - [Kidney failure, dialysis or a kidney transplant](<#Exclusions.Has End Stage Kidney Disease>) that starts on or before the last day of the period
  - A [pregnancy](<#Exclusions.Pregnant During Period>) during the period
  - An [eGFR below 20](<#Advanced Kidney Failure By eGFR>)
  ![](<#Denominator Exclusions>) patients are left out.
@rationale: Each of these changes whether the therapies are appropriate for the patient.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"
    or Exclusions."Has End Stage Kidney Disease"
    or Exclusions."Pregnant During Period"
    or "Advanced Kidney Failure By eGFR"

/*
@description: [Renin angiotensin blocker](#L1) orders that are [ordered](#L2) and whose [supply overlaps the
  period](#L3). The period holds ![](<#Renin Angiotensin Blocker Orders?unit=records>) orders.
*/
define "Renin Angiotensin Blocker Orders":
  [MedicationRequest: "Renin Angiotensin Blocker"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Measurement Period Dates"

/*
@description: The days in the period covered by a [renin angiotensin blocker](<#Renin Angiotensin Blocker Orders>), with each day counted once where orders overlap. The days are counted for ![](<#Renin Angiotensin Blocker Days>) patients.
*/
define "Renin Angiotensin Blocker Days":
  Coverage.daysCovered(Coverage.supplyPeriods("Renin Angiotensin Blocker Orders"), "Measurement Period Dates")

/*
@description: Covered by a renin angiotensin blocker for [at least 180 days](#L1) of the period. ![](<#On Renin Angiotensin Blocker>) patients meet this.
@guidance: Days from overlapping orders count once, so two orders do not add their days together. A course
  that stops early in the period does not meet this.
*/
define "On Renin Angiotensin Blocker":
  "Renin Angiotensin Blocker Days" >= 180

/*
@description: [SGLT2 inhibitor](#L1) orders that are [ordered](#L2) and whose [supply overlaps the
  period](#L3). The period holds ![](<#SGLT2 Inhibitor Orders?unit=records>) orders.
*/
define "SGLT2 Inhibitor Orders":
  [MedicationRequest: "SGLT2 Inhibitor"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Measurement Period Dates"

/*
@description: The patient had at least one [SGLT2 inhibitor order](<#SGLT2 Inhibitor Orders>) whose supply
  overlaps the period. ![](<#On SGLT2 Inhibitor>) patients meet this.
*/
define "On SGLT2 Inhibitor":
  exists "SGLT2 Inhibitor Orders"

/*
@description: [Serum potassium results](#LaboratoryResultObservation?kind=retrieve) that are [final, amended or
  corrected](#L2) and are [dated in the period](#L3). The period holds ![](<#Potassium Results In Period?unit=records>)
  results.
*/
define "Potassium Results In Period":
  [LaboratoryResultObservation: "Serum Potassium"] Result
    where Result.isResulted()
      and Result.resultTime() during day of "Measurement Period"

/*
@description: The patient had all three checks in the period: an [eGFR result](<#eGFR Results In Period>), an
  [albumin result](<#Albumin Results In Period>), and a [potassium result](<#Potassium Results In Period>).
  ![](<#Kidney Monitoring Complete>) patients had all three.
*/
define "Kidney Monitoring Complete":
  exists "eGFR Results In Period"
    and exists "Albumin Results In Period"
    and exists "Potassium Results In Period"

/*
@description: Patients who meet all of these:
@include:
  - [Covered by a renin angiotensin blocker for at least 180 days](<#On Renin Angiotensin Blocker>) of the period
  - [On an SGLT2 inhibitor](<#On SGLT2 Inhibitor>)
  - [Monitored](<#Kidney Monitoring Complete>), with kidney function, urine albumin and potassium checked in the period
  Of the patients counted, ![](#Numerator?show=progress) meet all three.
*/
define "Numerator":
  "On Renin Angiotensin Blocker"
    and "On SGLT2 Inhibitor"
    and "Kidney Monitoring Complete"

/*
@description: A [potassium result](<#Potassium Results In Period>) in the period of [5.5 mmol/L or more](#L2).
  ![](<#Has High Potassium>) patients had one.
@rationale: A high potassium can make these therapies unsafe to continue.
*/
define "Has High Potassium":
  exists ("Potassium Results In Period" Result
    where (Result.value as Quantity) >= 5.5 'mmol/L')

/*
@description: A recorded intolerance to a renin angiotensin blocker, such as angioedema, on the [problem
  list](#ConditionProblemsHealthConcerns?kind=retrieve) or in an [encounter diagnosis](#ConditionEncounterDiagnosis?kind=retrieve).
  The intolerance must be [not refuted](#L3) and [start on or before the last day of the period](#L4). ![](<#Has Blocker Intolerance>) patients have one.
*/
define "Has Blocker Intolerance":
  exists (([ConditionProblemsHealthConcerns: "Renin Angiotensin Blocker Intolerance"]
    union [ConditionEncounterDiagnosis: "Renin Angiotensin Blocker Intolerance"]) Intolerance
      where Intolerance.isNotRefuted()
        and Intolerance.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: A [renin angiotensin blocker](#L1) that was [not ordered in the period](#L2), for a medical
  reason or at the patient's request. ![](<#Blocker Not Ordered For A Reason>) patients had one.
*/
define "Blocker Not Ordered For A Reason":
  exists ([MedicationNotRequested: "Renin Angiotensin Blocker"] NotOrdered
    where NotOrdered.authoredOn during day of "Measurement Period"
      and (NotOrdered.reasonCode in "Medical Reason Not Given"
        or NotOrdered.reasonCode in "Patient Objection"))

/*
@description: The patient meets any one of these:
@include:
  - [A high potassium](<#Has High Potassium>) in the period
  - [A recorded blocker intolerance](<#Has Blocker Intolerance>)
  - [A blocker not ordered for a reason](<#Blocker Not Ordered For A Reason>)
  ![](<#Denominator Exceptions>) patients meet one of these.
*/
define "Denominator Exceptions":
  "Has High Potassium"
    or "Has Blocker Intolerance"
    or "Blocker Not Ordered For A Reason"

/*
@description: Patients [aged 18 to 64 inclusive at the end of the period](#L1), shown as their own group in
  the results. ![](<#Stratum Age 18 To 64>) patients are in this group.
*/
define "Stratum Age 18 To 64":
  Exclusions."Age At End Of Period" in Interval[18, 64]

/*
@description: Patients [aged 65 to 80 inclusive at the end of the period](#L1), shown as their own group in
  the results. ![](<#Stratum Age 65 To 80>) patients are in this group.
*/
define "Stratum Age 65 To 80":
  Exclusions."Age At End Of Period" in Interval[65, 80]

/*
@description: The kidney function stage from the [most recent eGFR](<#Most Recent eGFR>), in these bands:
  - `G1-G2` when the most recent eGFR is [60 or above](#L3) mL/min per 1.73 m2
  - `G3a` when it is [45 or above](#L4) and below 60
  - `G3b` when it is [30 or above](#L5) and below 45
  - `G4` when it is [15 or above](#L6) and below 30
  - `G5` when it is below 15
  - `Unknown` when the patient has no eGFR result
  ![](<#Kidney Function Stage>) patients fall in one of these bands.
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
@description: The patient's [payer category](#Payer.Payer) in the period, from the coverage active in the
  period. When more than one active coverage applies, Medicaid comes first, then Medicare, then commercial.
  ![](<#Payer Category>) patients fall in one of these categories.
*/
define "Payer Category":
  Payer."Payer"
