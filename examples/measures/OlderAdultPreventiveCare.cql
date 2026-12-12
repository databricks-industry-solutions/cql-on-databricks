/*
@description: Adults 65 and older seen in the measurement period whose preventive care is complete: pneumococcal,
  recombinant zoster, influenza and tetanus vaccines current or declined for a reason, cognition assessed or
  dementia known, and depression screened with every positive screen followed up within 30 days.
@intent: An example all-or-none proportion measure, written for this repository, in the shape of published FHIR
  quality measures. It exercises immunization history across a lifetime, dose spacing, vaccines not given,
  screening scores, follow-up after a positive screen, shared exclusions and stratifiers.
@scope: QI-Core 6.0.0. A vaccine not given for a medical reason or at the patient's request in the period meets
  that vaccine's part.
@nonGoal: Not a published measure, and not clinical guidance. Vaccine schedules are simplified.
@guidance: Higher is better. The measurement period is passed in at run time.
*/
library OlderAdultPreventiveCare version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include CommonExclusions version '1.0.0' called Exclusions
include PayerCategory version '1.0.0' called Payer

codesystem "LOINC": 'http://loinc.org'

valueset "Outpatient Visit": 'http://example.org/fhir/ValueSet/outpatient-visit'
valueset "Pneumococcal Conjugate Vaccine": 'http://example.org/fhir/ValueSet/pneumococcal-conjugate-vaccine'
valueset "Pneumococcal Polysaccharide Vaccine": 'http://example.org/fhir/ValueSet/pneumococcal-polysaccharide-vaccine'
valueset "Recombinant Zoster Vaccine": 'http://example.org/fhir/ValueSet/recombinant-zoster-vaccine'
valueset "Influenza Vaccine": 'http://example.org/fhir/ValueSet/influenza-vaccine'
valueset "Tetanus And Diphtheria Vaccine": 'http://example.org/fhir/ValueSet/tetanus-and-diphtheria-vaccine'
valueset "Cognitive Assessment": 'http://example.org/fhir/ValueSet/cognitive-assessment'
valueset "Dementia": 'http://example.org/fhir/ValueSet/dementia'
valueset "Depression Screening": 'http://example.org/fhir/ValueSet/depression-screening'
valueset "Mental Health Referral": 'http://example.org/fhir/ValueSet/mental-health-referral'
valueset "Antidepressant Medication": 'http://example.org/fhir/ValueSet/antidepressant-medication'
valueset "Medical Reason Not Given": 'http://example.org/fhir/ValueSet/medical-reason-not-given'
valueset "Patient Objection": 'http://example.org/fhir/ValueSet/patient-objection'

code "PHQ-9 total score": '44261-6' from "LOINC" display 'Patient Health Questionnaire 9 item (PHQ-9) total score [Reported]'
code "PHQ-2 total score": '55758-7' from "LOINC" display 'Patient Health Questionnaire 2 item (PHQ-2) total score [Reported]'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: Finished outpatient, telehealth or preventive visits in the measurement period.
*/
define "Qualifying Visits":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Measurement Period"

/*
@description: Patients 65 or older at the end of the period with a qualifying visit.
*/
define "Initial Population":
  Exclusions."Age At End Of Period" >= 65
    and exists "Qualifying Visits"

/*
@description: Everyone in the initial population.
*/
define "Denominator":
  "Initial Population"

/*
@description: Patients with the standard exclusions.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"

/*
@description: Pneumococcal conjugate vaccine doses given at 19 or older, on or before the end of the period.
*/
define "Pneumococcal Conjugate Doses":
  [Immunization: "Pneumococcal Conjugate Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 19
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: Pneumococcal polysaccharide vaccine doses given at 65 or older, on or before the end of the period.
*/
define "Pneumococcal Polysaccharide Doses At 65":
  [Immunization: "Pneumococcal Polysaccharide Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 65
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: A pneumococcal vaccine not given in the period, for a medical reason or at the patient's request.
*/
define "Pneumococcal Not Given For A Reason":
  exists (([ImmunizationNotDone: "Pneumococcal Conjugate Vaccine"]
    union [ImmunizationNotDone: "Pneumococcal Polysaccharide Vaccine"]) NotGiven
      where NotGiven.recorded during day of "Measurement Period"
        and (NotGiven.statusReason in "Medical Reason Not Given"
          or NotGiven.statusReason in "Patient Objection"))

/*
@description: Pneumococcal vaccination is complete, or was not given for a reason.
*/
define "Pneumococcal Met":
  exists "Pneumococcal Conjugate Doses"
    or exists "Pneumococcal Polysaccharide Doses At 65"
    or "Pneumococcal Not Given For A Reason"

/*
@description: Recombinant zoster vaccine doses given at 50 or older, on or before the end of the period.
*/
define "Zoster Doses":
  [Immunization: "Recombinant Zoster Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 50
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: Two zoster doses given at least 28 days apart.
*/
define "Zoster Series Complete":
  exists (from
    "Zoster Doses" FirstDose,
    "Zoster Doses" SecondDose
    where SecondDose.givenAt() 28 days or more after day of FirstDose.givenAt())

/*
@description: A zoster vaccine not given in the period, for a medical reason or at the patient's request.
*/
define "Zoster Not Given For A Reason":
  exists ([ImmunizationNotDone: "Recombinant Zoster Vaccine"] NotGiven
    where NotGiven.recorded during day of "Measurement Period"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: The zoster series is complete, or the vaccine was not given for a reason.
*/
define "Zoster Met":
  "Zoster Series Complete"
    or "Zoster Not Given For A Reason"

/*
@description: The influenza season that ends in the measurement period: from four months before the period to its
  end.
*/
define "Influenza Window":
  Interval[start of "Measurement Period" - 4 months, end of "Measurement Period"]

/*
@description: Influenza vaccine doses given in the influenza window.
*/
define "Influenza Doses":
  [Immunization: "Influenza Vaccine"] Dose
    where Dose.isGiven()
      and Dose.givenAt() during day of "Influenza Window"

/*
@description: An influenza vaccine not given in the influenza window, for a medical reason or at the patient's
  request.
*/
define "Influenza Not Given For A Reason":
  exists ([ImmunizationNotDone: "Influenza Vaccine"] NotGiven
    where NotGiven.recorded during day of "Influenza Window"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: An influenza vaccine was given in the window, or not given for a reason.
*/
define "Influenza Met":
  exists "Influenza Doses"
    or "Influenza Not Given For A Reason"

/*
@description: A tetanus and diphtheria vaccine given in the ten years to the end of the period.
*/
define "Tetanus Booster Current":
  exists ([Immunization: "Tetanus And Diphtheria Vaccine"] Dose
    where Dose.isGiven()
      and Dose.givenAt() during day of Interval[end of "Measurement Period" - 10 years, end of "Measurement Period"])

/*
@description: A tetanus vaccine not given in the period, for a medical reason or at the patient's request.
*/
define "Tetanus Not Given For A Reason":
  exists ([ImmunizationNotDone: "Tetanus And Diphtheria Vaccine"] NotGiven
    where NotGiven.recorded during day of "Measurement Period"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: The tetanus booster is current, or was not given for a reason.
*/
define "Tetanus Met":
  "Tetanus Booster Current"
    or "Tetanus Not Given For A Reason"

/*
@description: Every vaccine part is met.
*/
define "Immunizations Up To Date":
  "Pneumococcal Met"
    and "Zoster Met"
    and "Influenza Met"
    and "Tetanus Met"

/*
@description: Cognitive assessments completed in the measurement period.
*/
define "Cognitive Assessments":
  [ObservationScreeningAssessment: "Cognitive Assessment"] Assessment
    where Assessment.isAssessed()
      and Assessment.assessedAt() during day of "Measurement Period"

/*
@description: A dementia diagnosis that starts on or before the end of the period.
*/
define "Has Dementia":
  exists (([ConditionProblemsHealthConcerns: "Dementia"]
    union [ConditionEncounterDiagnosis: "Dementia"]) DementiaDiagnosis
      where DementiaDiagnosis.isNotRefuted()
        and DementiaDiagnosis.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: Cognition was assessed in the period, or dementia is already known.
*/
define "Cognition Addressed":
  exists "Cognitive Assessments"
    or "Has Dementia"

/*
@description: Depression screens completed in the measurement period.
*/
define "Depression Screens":
  [ObservationScreeningAssessment: "Depression Screening"] Screen
    where Screen.isAssessed()
      and Screen.assessedAt() during day of "Measurement Period"

/*
@description: Positive depression screens: a PHQ-9 of 10 or more, or a PHQ-2 of 3 or more.
*/
define "Positive Depression Screens":
  "Depression Screens" Screen
    where (Screen.code ~ "PHQ-9 total score" and (Screen.value as Integer) >= 10)
      or (Screen.code ~ "PHQ-2 total score" and (Screen.value as Integer) >= 3)

/*
@description: Positive screens with no mental health referral and no antidepressant ordered within 30 days after.
*/
define "Positive Screens Not Followed Up":
  "Positive Depression Screens" Screen
    without [ServiceRequest: "Mental Health Referral"] Referral
      such that Referral.isOrdered()
        and Referral.authoredOn during Interval[Screen.assessedAt(), Screen.assessedAt() + 30 days]
    without [MedicationRequest: "Antidepressant Medication"] Antidepressant
      such that Antidepressant.isOrdered()
        and Antidepressant.authoredOn during Interval[Screen.assessedAt(), Screen.assessedAt() + 30 days]

/*
@description: Depression was screened in the period and every positive screen was followed up.
*/
define "Depression Addressed":
  exists "Depression Screens"
    and not exists "Positive Screens Not Followed Up"

/*
@description: Every vaccine part met, cognition addressed, and depression addressed.
*/
define "Numerator":
  "Immunizations Up To Date"
    and "Cognition Addressed"
    and "Depression Addressed"

/*
@description: Stratifier: 65 to 74 at the end of the period.
*/
define "Stratum Age 65 To 74":
  Exclusions."Age At End Of Period" in Interval[65, 74]

/*
@description: Stratifier: 75 to 84 at the end of the period.
*/
define "Stratum Age 75 To 84":
  Exclusions."Age At End Of Period" in Interval[75, 84]

/*
@description: Stratifier: 85 or older at the end of the period.
*/
define "Stratum Age 85 And Older":
  Exclusions."Age At End Of Period" >= 85

/*
@description: Stratifier: the patient's payer category in the period.
*/
define "Payer Category":
  Payer."Payer"
