/*
@description: Adults 21 to 85 with a heart attack, unstable angina or a coronary revascularization in the six months
  either side of the start of the measurement period who, after that event, started a moderate- or
  high-intensity statin within 30 days, had statin supply for at least 80% of the days to the end of the period,
  and had an LDL cholesterol result at least four weeks after the event.
@intent: An example proportion measure, written for this repository, in the shape of published FHIR quality
  measures. It exercises an index event chosen from several sources, a follow-up window that starts at the event,
  proportion of days covered, shared exclusions, exceptions and stratifiers.
@scope: QI-Core 6.0.0. The index event is the earliest qualifying inpatient discharge or procedure in the intake
  period. Its date is the discharge date, or the date the procedure ended.
@nonGoal: Not a published measure, and not clinical guidance. Statin intensity comes only from the value set, not
  from the dose on the order.
@guidance: Higher is better. The measurement period is passed in at run time. The follow-up window must be at least
  180 days long.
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
@description: The six months either side of the start of the measurement period: the window for the index event.
*/
define "Intake Period":
  Interval[start of "Measurement Period" - 6 months, start of "Measurement Period" + 6 months)

/*
@description: Finished inpatient stays discharged in the intake period with a heart attack or unstable angina
  diagnosis on the stay.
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
@description: Completed coronary revascularizations that ended in the intake period.
*/
define "Revascularizations":
  [Procedure: "Coronary Revascularization"] Revascularization
    where Revascularization.isDone()
      and end of Revascularization.performedInterval() during day of "Intake Period"

/*
@description: Every qualifying event, each with its kind, its date and its resource id.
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
@description: The earliest qualifying event. Ties go to the lower resource id.
*/
define "Index Event":
  First("Index Events" Event
    sort by eventDate, id)

/*
@description: The date of the index event.
*/
define "Index Date":
  "Index Event".eventDate

/*
@description: From the index date to the last day of the measurement period.
*/
define "Follow Up Window":
  Interval["Index Date", date from end of "Measurement Period"]

/*
@description: The follow-up window is at least 180 days long.
*/
define "Has Full Follow Up":
  days between "Index Date" and date from end of "Measurement Period" >= 180

/*
@description: Adults 21 to 85 at the end of the period with an index event and a full follow-up window.
*/
define "Initial Population":
  Exclusions."Age At End Of Period" in Interval[21, 85]
    and "Index Event" is not null
    and "Has Full Follow Up"

/*
@description: Everyone in the initial population.
*/
define "Denominator":
  "Initial Population"

/*
@description: Patients with the standard exclusions, end-stage kidney disease or a pregnancy.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"
    or Exclusions."Has End Stage Kidney Disease"
    or Exclusions."Pregnant During Period"

/*
@description: Moderate- or high-intensity statin orders whose supply overlaps the follow-up window.
*/
define "Statin Orders":
  [MedicationRequest: "Moderate Or High Intensity Statin"] Order
    where Order.isOrdered()
      and Order.supplyPeriod() overlaps "Follow Up Window"

/*
@description: The supply periods of the statin orders.
*/
define "Statin Supply Periods":
  Coverage.supplyPeriods("Statin Orders")

/*
@description: Statin supply covers at least one day of the 30 days from the index date.
*/
define "Statin Started Within 30 Days":
  exists ("Statin Supply Periods" Supply
    where Supply overlaps Interval["Index Date", "Index Date" + 30 days])

/*
@description: The share of the follow-up window's days with statin supply.
*/
define "Statin Proportion Of Days Covered":
  Coverage.proportionOfDaysCovered("Statin Supply Periods", "Follow Up Window")

/*
@description: Statin supply covers at least 80% of the follow-up window.
*/
define "Adherent To Statin":
  "Statin Proportion Of Days Covered" >= 0.8

/*
@description: LDL cholesterol results from four weeks after the index date to the end of the period.
*/
define "LDL Results After Event":
  [LaboratoryResultObservation: "LDL Cholesterol"] Result
    where Result.isResulted()
      and date from Result.resultTime() during Interval["Index Date" + 4 weeks, date from end of "Measurement Period"]

/*
@description: Started a statin within 30 days, covered for 80% of the window, and had a follow-up LDL result.
*/
define "Numerator":
  "Statin Started Within 30 Days"
    and "Adherent To Statin"
    and exists "LDL Results After Event"

/*
@description: The most recent follow-up LDL result.
*/
define "Most Recent LDL Result":
  Last("LDL Results After Event" Result
    sort by $this.resultTime())

/*
@description: Supplemental: the most recent follow-up LDL is below 70 mg/dL.
*/
define "LDL Below 70":
  ("Most Recent LDL Result".value as Quantity) < 70 'mg/dL'

/*
@description: A recorded statin intolerance, such as statin myopathy, on or before the end of the period.
*/
define "Has Statin Intolerance":
  exists (([ConditionProblemsHealthConcerns: "Statin Intolerance"]
    union [ConditionEncounterDiagnosis: "Statin Intolerance"]) Intolerance
      where Intolerance.isNotRefuted()
        and Intolerance.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: Active liver disease that overlaps the follow-up window.
*/
define "Has Active Liver Disease":
  exists (([ConditionProblemsHealthConcerns: "Active Liver Disease"]
    union [ConditionEncounterDiagnosis: "Active Liver Disease"]) LiverDisease
      where LiverDisease.isNotRefuted()
        and LiverDisease.prevalenceInterval() overlaps day of
          Interval[ToDateTime("Index Date"), end of "Measurement Period"])

/*
@description: A statin not ordered in the follow-up window, for a medical reason or at the patient's request.
*/
define "Statin Not Ordered For A Reason":
  exists ([MedicationNotRequested: "Moderate Or High Intensity Statin"] NotOrdered
    where date from NotOrdered.authoredOn during "Follow Up Window"
      and (NotOrdered.reasonCode in "Medical Reason Not Given"
        or NotOrdered.reasonCode in "Patient Objection"))

/*
@description: Patients with a statin intolerance, active liver disease, or a statin not ordered for a reason.
*/
define "Denominator Exceptions":
  "Has Statin Intolerance"
    or "Has Active Liver Disease"
    or "Statin Not Ordered For A Reason"

/*
@description: Stratifier: the kind of index event.
*/
define "Index Event Type":
  "Index Event".kind

/*
@description: Stratifier: 21 to 64 at the end of the period.
*/
define "Stratum Age 21 To 64":
  Exclusions."Age At End Of Period" in Interval[21, 64]

/*
@description: Stratifier: 65 to 85 at the end of the period.
*/
define "Stratum Age 65 To 85":
  Exclusions."Age At End Of Period" in Interval[65, 85]

/*
@description: Stratifier: the patient's payer category in the period.
*/
define "Payer Category":
  Payer."Payer"
