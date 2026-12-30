/*
@description: Adults 21 to 85 inclusive at the end of the period with a heart attack, unstable angina or a coronary revascularization in the six months either side of the start of the period. The measure asks whether they started a moderate or high intensity statin within 30 days of that event, had statin supply for at least 80% of the follow-up window, and had an LDL cholesterol result at least four weeks after it. An example measure, written for this repository. Not a published measure.
@intent: Shows whether adults with a recent heart attack, unstable angina or coronary revascularization take a statin without long gaps after the event.
@clinicalRecommendation: After a heart attack, unstable angina or a coronary procedure, adults should take a moderate or high intensity statin, unless they cannot take one.
@scope: Adults 21 to 85 inclusive at the end of the measurement period, with an index event in the six months either side of the start of the period, and a follow-up window of at least 180 days.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: Statin intensity comes only from the named statins, not from the dose on the order.
@guidance: The index event is the earliest qualifying inpatient stay or procedure that ends in the intake period. The follow-up window runs from its end date to the last day of the period, and must be at least 180 days. Supply is counted once where orders overlap. Patients in hospice or palliative care, with frailty and advanced illness and aged 66 or older at the end of the period, with end-stage kidney disease, or pregnant are excluded. A statin intolerance, active liver disease, or a statin not ordered for a reason is an exception.
@howToRead: Figures count patients. Where a section counts events, orders, supply periods or results, it says so. The sections follow the order of the population: the index event, the follow-up, who is left out, and what each part requires.
*/
library StatinAfterCardiacEvent version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include CommonExclusions version '1.0.0' called Exclusions
include MedicationCoverage version '1.0.0' called Coverage
include PayerCategory version '1.0.0' called Payer

valueset "Inpatient Admission": 'http://example.org/fhir/ValueSet/inpatient-admission'
valueset "Acute Myocardial Infarction": 'http://example.org/fhir/ValueSet/acute-myocardial-infarction'
valueset "Unstable Angina": 'http://example.org/fhir/ValueSet/unstable-angina'
valueset "Coronary Revascularization": 'http://example.org/fhir/ValueSet/coronary-revascularization'
valueset "Moderate Or High Intensity Statin": 'http://example.org/fhir/ValueSet/moderate-or-high-intensity-statin'
valueset "LDL Cholesterol": 'http://example.org/fhir/ValueSet/ldl-cholesterol'
valueset "Statin Intolerance": 'http://example.org/fhir/ValueSet/statin-intolerance'
valueset "Active Liver Disease": 'http://example.org/fhir/ValueSet/active-liver-disease'
valueset "Medical Reason Not Given": 'http://example.org/fhir/ValueSet/medical-reason-not-given'
valueset "Patient Objection": 'http://example.org/fhir/ValueSet/patient-objection'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The [window](#L1) for the index event: from six months before the start of the period, up to but not including six months after it.
*/
define "Intake Period":
  Interval[start of "Measurement Period" - 6 months, start of "Measurement Period" + 6 months)

/*
@description: [Inpatient admissions](<#Inpatient Admission>) that are [finished](#L2) and whose end falls [in the intake period](#L3), with a [heart attack](<#Acute Myocardial Infarction>) or [unstable angina](<#Unstable Angina>) diagnosis [recorded on that stay](#L6) that is [not refuted](#L7). The run counts stays, not patients: ![](<#Cardiac Event Stays?unit=records>) in all.
@guidance: A stay counts by the date it ended, not the date it began.
*/
define "Cardiac Event Stays":
  [Encounter: "Inpatient Admission"] Stay
    where Stay.status = 'finished'
      and end of Stay.period during day of "Intake Period"
      and exists (([ConditionEncounterDiagnosis: "Acute Myocardial Infarction"]
        union [ConditionEncounterDiagnosis: "Unstable Angina"]) Diagnosis
          where Diagnosis.encounter.references(Stay)
            and Diagnosis.isNotRefuted())

/*
@description: [Coronary revascularizations](<#Coronary Revascularization>) that are [completed](#L2) and whose end falls [in the intake period](#L3). The run counts procedures, not patients: ![](#Revascularizations?unit=records) in all.
*/
define "Revascularizations":
  [Procedure: "Coronary Revascularization"] Revascularization
    where Revascularization.isDone()
      and end of Revascularization.performedInterval() during day of "Intake Period"

/*
@description: Each [cardiac event stay](<#Cardiac Event Stays>) and each [revascularization](#Revascularizations), with its kind, its date and its resource id. A stay is a [heart attack](#L4) when that diagnosis is on the stay, and unstable angina otherwise. The run counts events: ![](<#Index Events?unit=records>) in all.
@guidance: The date is the day the stay or procedure ended, not the day it began.
*/
define "Index Events":
  ("Cardiac Event Stays" Stay
    return Tuple {
      kind: if exists ([ConditionEncounterDiagnosis: "Acute Myocardial Infarction"] Diagnosis
          where Diagnosis.encounter.references(Stay))
        then 'Myocardial infarction' else 'Unstable angina',
      eventDate: date from end of Stay.period,
      id: Stay.id
    })
    union ("Revascularizations" Revascularization
      return Tuple {
        kind: 'Revascularization',
        eventDate: date from end of Revascularization.performedInterval(),
        id: Revascularization.id
      })

/*
@description: The earliest of [the qualifying events](<#Index Events>). Where two share a date, the one with the lower resource id is taken. The run finds ![](<#Index Event>) patients.
*/
define "Index Event":
  First("Index Events" Event
    sort by eventDate, id)

/*
@description: The day [the earliest event](<#Index Event>) ended. Follow-up starts on this day.
*/
define "Index Date":
  "Index Event".eventDate

/*
@description: The span from [the index date](<#Index Date>) to the last day of the period, both days included.
*/
define "Follow Up Window":
  Interval["Index Date", date from end of "Measurement Period"]

/*
@description: The [index date](<#Index Date>) falls [at least 180 days](#L1) before the last day of the period. The run finds ![](<#Has Full Follow Up>) patients.
@guidance: A late index event leaves too little follow-up. That patient is not in the population, whatever their treatment.
*/
define "Has Full Follow Up":
  days between "Index Date" and date from end of "Measurement Period" >= 180

/*
@description: Patients who meet all of these:
@include:
  - [aged 21 to 85 inclusive](#L1) on the last day of the period
  - with an [index event](<#Index Event>)
  - with a [full follow-up window](<#Has Full Follow Up>)

The chart spreads the population by age at the start of the period, which is not the age the rule uses: ![](<#Initial Population?show=histogram&by=age>).
*/
define "Initial Population":
  Exclusions."Age At End Of Period" in Interval[21, 85]
    and "Index Event" is not null
    and "Has Full Follow Up"

/*
@description: Everyone in [the initial population](<#Initial Population>). The run finds ![](#Denominator) patients.
*/
define "Denominator":
  "Initial Population"

/*
@description: Patients are left out when any of these is true:
@exclude:
  - [the standard exclusions](<#Exclusions.Standard Exclusions>)
  - [end-stage kidney disease, dialysis or a kidney transplant](<#Exclusions.Has End Stage Kidney Disease>)
  - [a pregnancy in the period](<#Exclusions.Pregnant During Period>)

The run finds ![](<#Denominator Exclusions>) patients.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"
    or Exclusions."Has End Stage Kidney Disease"
    or Exclusions."Pregnant During Period"

/*
@description: Orders for a [moderate or high intensity statin](<#Moderate Or High Intensity Statin>) that are [placed](#L2) and whose supply [overlaps the follow-up window](#L3). The run counts orders, not patients: ![](<#Statin Orders?unit=records>) in all.
*/
define "Statin Orders":
  [MedicationRequest: "Moderate Or High Intensity Statin"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Follow Up Window"

/*
@description: The dates each [statin order](<#Statin Orders>) covers, from its start for as many days as its supply lasts. The run counts periods, not patients: ![](<#Statin Supply Periods?unit=records>) in all.
*/
define "Statin Supply Periods":
  Coverage.supplyPeriods("Statin Orders")

/*
@description: A statin supply that [covers at least one day](#L2) from the index date through 30 days after it, both days included. The run finds ![](<#Statin Started Within 30 Days>) patients.
@guidance: The window includes the day 30 days after the index date, so a supply starting on that day counts.
*/
define "Statin Started Within 30 Days":
  exists ("Statin Supply Periods" Supply
    where Supply overlaps Interval["Index Date", "Index Date" + 30 days])

/*
@description: The share of [the follow-up window](<#Follow Up Window>) that has statin supply, counting each day once. The run finds ![](<#Statin Proportion Of Days Covered>) patients with a share.
*/
define "Statin Proportion Of Days Covered":
  Coverage.proportionOfDaysCovered("Statin Supply Periods", "Follow Up Window")

/*
@description: The [proportion of days covered](<#Statin Proportion Of Days Covered>) is [at least 0.8](#L1), or 80%. The run finds ![](<#Adherent To Statin>) patients.
*/
define "Adherent To Statin":
  "Statin Proportion Of Days Covered" >= 0.8

/*
@description: [LDL cholesterol](<#LDL Cholesterol>) results that are [final, amended or corrected](#L2) and dated [from four weeks after the index date to the last day of the period](#L3). The run counts results, not patients: ![](<#LDL Results After Event?unit=records>) in all.
*/
define "LDL Results After Event":
  [LaboratoryResultObservation: "LDL Cholesterol"] Result
    where Result.isResulted()
      and date from Result.resultTime() during Interval["Index Date" + 4 weeks, date from end of "Measurement Period"]

/*
@description: Patients meet the measure when all of these are true:
@include:
  - [started a statin within 30 days](<#Statin Started Within 30 Days>)
  - [were adherent to the statin](<#Adherent To Statin>)
  - [have an LDL result after the event](<#LDL Results After Event>)

![](#Numerator?show=progress) of the eligible patients meet all of these.
*/
define "Numerator":
  "Statin Started Within 30 Days"
    and "Adherent To Statin"
    and exists "LDL Results After Event"

/*
@description: The latest of [the follow-up LDL results](<#LDL Results After Event>), by its result time. The run finds ![](<#Most Recent LDL Result>) patients.
*/
define "Most Recent LDL Result":
  Last("LDL Results After Event" Result
    sort by $this.resultTime())

/*
@description: A supplemental check, not part of the numerator: the [most recent LDL result](<#Most Recent LDL Result>) is [below 70 mg/dL](#L1). The run finds ![](<#LDL Below 70>) patients.
@guidance: A result recorded without a number does not count as below 70.
*/
define "LDL Below 70":
  ("Most Recent LDL Result".value as Quantity) < 70 'mg/dL'

/*
@description: A recorded [statin intolerance](<#Statin Intolerance>) that is [not refuted](#L3) and starts [on or before the last day of the period](#L4). The run finds ![](<#Has Statin Intolerance>) patients.
@guidance: An intolerance refuted, or entered in error, does not count.
*/
define "Has Statin Intolerance":
  exists (([ConditionProblemsHealthConcerns: "Statin Intolerance"]
    union [ConditionEncounterDiagnosis: "Statin Intolerance"]) Intolerance
      where Intolerance.isNotRefuted()
        and Intolerance.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: [Active liver disease](<#Active Liver Disease>) that is [not refuted](#L3) and whose time [overlaps](#L4) the span from [the index date](<#Index Date>) to the last day of the period. The run finds ![](<#Has Active Liver Disease>) patients.
@guidance: Liver disease that began before the index date still counts, if it had not ended by the index date.
*/
define "Has Active Liver Disease":
  exists (([ConditionProblemsHealthConcerns: "Active Liver Disease"]
    union [ConditionEncounterDiagnosis: "Active Liver Disease"]) LiverDisease
      where LiverDisease.isNotRefuted()
        and LiverDisease.prevalenceInterval() overlaps day of
          Interval[ToDateTime("Index Date"), end of "Measurement Period"])

/*
@description: A [moderate or high intensity statin](<#Moderate Or High Intensity Statin>) that is [not ordered in the follow-up window](#L2), for a [medical reason](<#Medical Reason Not Given>) or at the [patient's request](<#Patient Objection>). The run finds ![](<#Statin Not Ordered For A Reason>) patients with such a record.
*/
define "Statin Not Ordered For A Reason":
  exists ([MedicationNotRequested: "Moderate Or High Intensity Statin"] NotOrdered
    where date from NotOrdered.authoredOn during "Follow Up Window"
      and (NotOrdered.reasonCode in "Medical Reason Not Given"
        or NotOrdered.reasonCode in "Patient Objection"))

/*
@description: Patients count as exceptions when any of these is true:
@exclude:
  - [a statin intolerance](<#Has Statin Intolerance>)
  - [active liver disease](<#Has Active Liver Disease>)
  - [a statin not ordered for a reason](<#Statin Not Ordered For A Reason>)

The run finds ![](<#Denominator Exceptions>) patients.
*/
define "Denominator Exceptions":
  "Has Statin Intolerance"
    or "Has Active Liver Disease"
    or "Statin Not Ordered For A Reason"

/*
@description: The kind of [index event](<#Index Event>): 'Myocardial infarction', 'Unstable angina' or 'Revascularization'. The run finds ![](<#Index Event Type>) patients.
*/
define "Index Event Type":
  "Index Event".kind

/*
@description: Patients aged [21 to 64 inclusive](#L1) on the last day of the period. The run finds ![](<#Stratum Age 21 To 64>) patients.
*/
define "Stratum Age 21 To 64":
  Exclusions."Age At End Of Period" in Interval[21, 64]

/*
@description: Patients aged [65 to 85 inclusive](#L1) on the last day of the period. The run finds ![](<#Stratum Age 65 To 85>) patients.
*/
define "Stratum Age 65 To 85":
  Exclusions."Age At End Of Period" in Interval[65, 85]

/*
@description: Grouped by [the coverage in the period](#Payer.Payer): Medicaid, Medicare, Commercial, or Other or none. The run finds ![](<#Payer Category>) patients.
*/
define "Payer Category":
  Payer."Payer"
