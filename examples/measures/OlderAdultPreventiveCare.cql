/*
@description: Adults 65 or older at the end of the measurement period with a finished outpatient, telehealth or preventive visit in it. The measure asks whether their preventive care is complete: four vaccines, a cognitive check or a known dementia, and a depression screen with follow-up of every positive screen. An example measure, written for this repository. Not a published measure.
@intent: Shows whether older adults have their preventive care complete. It covers four vaccines, cognition, and depression screening with follow-up.
@clinicalRecommendation: Older adults should be up to date on their recommended vaccines, and be screened for depression with follow-up of any positive screen.
@scope: Adults 65 or older at the end of the measurement period, with a finished outpatient, telehealth or preventive visit during the period.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: Vaccine schedules are simplified.
@guidance: All-or-none: every part must be met. A vaccine not given for a medical reason or at the patient's request meets that vaccine's part. A positive screen is a PHQ-9 of 10 or more, or a PHQ-2 of 3 or more. Follow-up is a mental health referral or an antidepressant ordered within 30 days after the screen. Patients in hospice or palliative care, or with frailty and advanced illness and aged 66 or older at the end of the period, are excluded.
@howToRead: Figures count patients. Where a section counts doses, visits, screens or assessments, it says so. The sections follow the order of the population: who is in it, who is left out, and what each part requires.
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
@description: [Outpatient, telehealth or preventive visits](<#Outpatient Visit>) that are [finished](#L2) and whose whole period falls [inside the measurement period](#L3).
@guidance: A visit that ends after the last day of the period does not count, even by a few hours. The run counts visits, not patients, and finds ![](<#Qualifying Visits?unit=records>) of them.
*/
define "Qualifying Visits":
  [Encounter: "Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Measurement Period"

/*
@description: Patients who meet both of these:
@include:
  - [aged 65 or older](#L1) on the last day of the period
  - with a [qualifying visit](<#Qualifying Visits>) in the period

The chart spreads the population by age at the start of the period, which is not the age the rule uses: ![](<#Initial Population?show=histogram&by=age>).
@guidance: Age is taken on the last day of the period, not on the first. A patient who turns 65 during the period is in the population.
*/
define "Initial Population":
  Exclusions."Age At End Of Period" >= 65
    and exists "Qualifying Visits"

/*
@description: Everyone [in the initial population](<#Initial Population>). The run finds ![](#Denominator) patients.
*/
define "Denominator":
  "Initial Population"

/*
@description: Patients with [the standard exclusions](<#Exclusions.Standard Exclusions>). These include hospice and palliative care in the period, and frailty with advanced illness at age 66 or older. The run finds ![](<#Denominator Exclusions>) such patients.
*/
define "Denominator Exclusions":
  Exclusions."Standard Exclusions"

/*
@description: [Pneumococcal conjugate vaccine](<#Pneumococcal Conjugate Vaccine>) doses that are [given](#L2) to a patient [aged 19 or older on the day of the dose](#L3), [on or before the last day of the period](#L4). The run counts doses, not patients: ![](<#Pneumococcal Conjugate Doses?unit=records>) in all.
*/
define "Pneumococcal Conjugate Doses":
  [Immunization: "Pneumococcal Conjugate Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 19
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: [Pneumococcal polysaccharide vaccine](<#Pneumococcal Polysaccharide Vaccine>) doses that are [given](#L2) to a patient [aged 65 or older on the day of the dose](#L3), [on or before the last day of the period](#L4). The run counts doses, not patients: ![](<#Pneumococcal Polysaccharide Doses At 65?unit=records>) in all.
*/
define "Pneumococcal Polysaccharide Doses At 65":
  [Immunization: "Pneumococcal Polysaccharide Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 65
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: A [pneumococcal conjugate](<#Pneumococcal Conjugate Vaccine>) or [polysaccharide](<#Pneumococcal Polysaccharide Vaccine>) vaccine [recorded in the period](#L3) as not given, for a [medical reason](<#Medical Reason Not Given>) or at the [patient's request](<#Patient Objection>). The run finds ![](<#Pneumococcal Not Given For A Reason>) patients with such a record.
@rationale: A vaccine declined or withheld for a reason is not a gap in care, so it meets this part. Without this rule, those patients would appear as gaps in care.
*/
define "Pneumococcal Not Given For A Reason":
  exists (([ImmunizationNotDone: "Pneumococcal Conjugate Vaccine"]
    union [ImmunizationNotDone: "Pneumococcal Polysaccharide Vaccine"]) NotGiven
      where NotGiven.recorded during day of "Measurement Period"
        and (NotGiven.statusReason in "Medical Reason Not Given"
          or NotGiven.statusReason in "Patient Objection"))

/*
@description: Pneumococcal vaccination is met when the patient has a [conjugate dose](<#Pneumococcal Conjugate Doses>) or a [polysaccharide dose at 65 or older](<#Pneumococcal Polysaccharide Doses At 65>), or when a vaccine was [not given for a reason](<#Pneumococcal Not Given For A Reason>). The run finds ![](<#Pneumococcal Met>) patients.
*/
define "Pneumococcal Met":
  exists "Pneumococcal Conjugate Doses"
    or exists "Pneumococcal Polysaccharide Doses At 65"
    or "Pneumococcal Not Given For A Reason"

/*
@description: [Recombinant zoster vaccine](<#Recombinant Zoster Vaccine>) doses that are [given](#L2) to a patient [aged 50 or older on the day of the dose](#L3), [on or before the last day of the period](#L4). The run counts doses, not patients: ![](<#Zoster Doses?unit=records>) in all.
*/
define "Zoster Doses":
  [Immunization: "Recombinant Zoster Vaccine"] Dose
    where Dose.isGiven()
      and AgeInYearsAt(date from Dose.givenAt()) >= 50
      and Dose.givenAt() on or before end of "Measurement Period"

/*
@description: Two [zoster doses](<#Zoster Doses>) where [the later one is given 28 days or more after the earlier](#L4). The run finds ![](<#Zoster Series Complete>) patients.
@guidance: Two doses less than 28 days apart do not complete the series.
*/
define "Zoster Series Complete":
  exists (from
    "Zoster Doses" FirstDose,
    "Zoster Doses" SecondDose
    where SecondDose.givenAt() 28 days or more after day of FirstDose.givenAt())

/*
@description: A [recombinant zoster vaccine](<#Recombinant Zoster Vaccine>) [recorded in the period](#L2) as not given, for a [medical reason](<#Medical Reason Not Given>) or at the [patient's request](<#Patient Objection>). The run finds ![](<#Zoster Not Given For A Reason>) patients with such a record.
*/
define "Zoster Not Given For A Reason":
  exists ([ImmunizationNotDone: "Recombinant Zoster Vaccine"] NotGiven
    where NotGiven.recorded during day of "Measurement Period"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: Zoster is met when [the two doses are complete](<#Zoster Series Complete>), or when the vaccine was [not given for a reason](<#Zoster Not Given For A Reason>). The run finds ![](<#Zoster Met>) patients.
*/
define "Zoster Met":
  "Zoster Series Complete"
    or "Zoster Not Given For A Reason"

/*
@description: The [influenza season](#L1) that ends in the period: from four months before the start of the period, to the end of the period, both days included.
*/
define "Influenza Window":
  Interval[start of "Measurement Period" - 4 months, end of "Measurement Period"]

/*
@description: [Influenza vaccine](<#Influenza Vaccine>) doses that are [given](#L2) [within the influenza window](#L3). The run counts doses, not patients: ![](<#Influenza Doses?unit=records>) in all.
*/
define "Influenza Doses":
  [Immunization: "Influenza Vaccine"] Dose
    where Dose.isGiven()
      and Dose.givenAt() during day of "Influenza Window"

/*
@description: An [influenza vaccine](<#Influenza Vaccine>) [recorded in the influenza window](#L2) as not given, for a [medical reason](<#Medical Reason Not Given>) or at the [patient's request](<#Patient Objection>). The run finds ![](<#Influenza Not Given For A Reason>) patients with such a record.
*/
define "Influenza Not Given For A Reason":
  exists ([ImmunizationNotDone: "Influenza Vaccine"] NotGiven
    where NotGiven.recorded during day of "Influenza Window"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: Influenza is met when [a dose was given in the window](<#Influenza Doses>), or when a vaccine was [not given for a reason](<#Influenza Not Given For A Reason>). The run finds ![](<#Influenza Met>) patients.
*/
define "Influenza Met":
  exists "Influenza Doses"
    or "Influenza Not Given For A Reason"

/*
@description: A [tetanus and diphtheria vaccine](<#Tetanus And Diphtheria Vaccine>) [given](#L2) from ten years before the last day of the period through the last day of the period, [compared by day](#L3). The run finds ![](<#Tetanus Booster Current>) patients.
@guidance: A dose given before that ten-year window does not count, however recent the rest of the record is.
*/
define "Tetanus Booster Current":
  exists ([Immunization: "Tetanus And Diphtheria Vaccine"] Dose
    where Dose.isGiven()
      and Dose.givenAt() during day of Interval[end of "Measurement Period" - 10 years, end of "Measurement Period"])

/*
@description: A [tetanus and diphtheria vaccine](<#Tetanus And Diphtheria Vaccine>) [recorded in the period](#L2) as not given, for a [medical reason](<#Medical Reason Not Given>) or at the [patient's request](<#Patient Objection>). The run finds ![](<#Tetanus Not Given For A Reason>) patients with such a record.
*/
define "Tetanus Not Given For A Reason":
  exists ([ImmunizationNotDone: "Tetanus And Diphtheria Vaccine"] NotGiven
    where NotGiven.recorded during day of "Measurement Period"
      and (NotGiven.statusReason in "Medical Reason Not Given"
        or NotGiven.statusReason in "Patient Objection"))

/*
@description: Tetanus is met when [the booster is current](<#Tetanus Booster Current>), or when a vaccine was [not given for a reason](<#Tetanus Not Given For A Reason>). The run finds ![](<#Tetanus Met>) patients.
*/
define "Tetanus Met":
  "Tetanus Booster Current"
    or "Tetanus Not Given For A Reason"

/*
@description: Each of the four vaccine parts is met: [pneumococcal](<#Pneumococcal Met>), [zoster](<#Zoster Met>), [influenza](<#Influenza Met>) and [tetanus](<#Tetanus Met>). The run finds ![](<#Immunizations Up To Date>) patients.
*/
define "Immunizations Up To Date":
  "Pneumococcal Met"
    and "Zoster Met"
    and "Influenza Met"
    and "Tetanus Met"

/*
@description: A [cognitive assessment](<#Cognitive Assessment>) that is [final, amended or corrected](#L2) and [dated in the period](#L3). The run counts assessments, not patients: ![](<#Cognitive Assessments?unit=records>) in all.
*/
define "Cognitive Assessments":
  [ObservationScreeningAssessment: "Cognitive Assessment"] Assessment
    where Assessment.isAssessed()
      and Assessment.assessedAt() during day of "Measurement Period"

/*
@description: A [dementia diagnosis](#Dementia) that is [not refuted](#L3) and [starts on or before the last day of the period](#L4). The run finds ![](<#Has Dementia>) patients.
@guidance: A diagnosis marked refuted, or entered in error, does not count. A diagnosis with no verification status does count.
*/
define "Has Dementia":
  exists (([ConditionProblemsHealthConcerns: "Dementia"]
    union [ConditionEncounterDiagnosis: "Dementia"]) DementiaDiagnosis
      where DementiaDiagnosis.isNotRefuted()
        and DementiaDiagnosis.prevalenceInterval() starts on or before day of end of "Measurement Period")

/*
@description: The patient has [a cognitive assessment](<#Cognitive Assessments>) in the period, or [a known dementia](<#Has Dementia>). The run finds ![](<#Cognition Addressed>) patients.
*/
define "Cognition Addressed":
  exists "Cognitive Assessments"
    or "Has Dementia"

/*
@description: A [depression screen](<#Depression Screening>) that is [final, amended or corrected](#L2) and [dated in the period](#L3). The run counts screens, not patients: ![](<#Depression Screens?unit=records>) in all.
*/
define "Depression Screens":
  [ObservationScreeningAssessment: "Depression Screening"] Screen
    where Screen.isAssessed()
      and Screen.assessedAt() during day of "Measurement Period"

/*
@description: A [depression screen](<#Depression Screens>) is positive when its [PHQ-9 total](<#PHQ-9 total score>) is [10 or more](#L2), or its [PHQ-2 total](<#PHQ-2 total score>) is [3 or more](#L3). The run counts positive screens: ![](<#Positive Depression Screens?unit=records>) in all.
*/
define "Positive Depression Screens":
  "Depression Screens" Screen
    where (Screen.code ~ "PHQ-9 total score" and (Screen.value as Integer) >= 10)
      or (Screen.code ~ "PHQ-2 total score" and (Screen.value as Integer) >= 3)

/*
@description: A [positive depression screen](<#Positive Depression Screens>) with no [mental health referral](<#Mental Health Referral>) [ordered](#L3) [within 30 days after the screen](#L4), and no [antidepressant](<#Antidepressant Medication>) [ordered](#L6) [within 30 days after the screen](#L7). The run counts screens without follow-up: ![](<#Positive Screens Not Followed Up?unit=records>) in all.
@guidance: An order placed before the screen does not count as follow-up.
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
@description: The patient [had a depression screen](<#Depression Screens>) in the period, and no positive screen is [left without follow-up](<#Positive Screens Not Followed Up>). The run finds ![](<#Depression Addressed>) patients.
*/
define "Depression Addressed":
  exists "Depression Screens"
    and not exists "Positive Screens Not Followed Up"

/*
@description: Patients meet the measure when all of these are true:
@include:
  - [each vaccine part is met](<#Immunizations Up To Date>)
  - [cognition is addressed](<#Cognition Addressed>)
  - [depression is addressed](<#Depression Addressed>)

![](#Numerator?show=progress) of the eligible patients meet all of these.
*/
define "Numerator":
  "Immunizations Up To Date"
    and "Cognition Addressed"
    and "Depression Addressed"

/*
@description: Patients aged [65 to 74 inclusive](#L1) on the last day of the period. The run finds ![](<#Stratum Age 65 To 74>) patients.
*/
define "Stratum Age 65 To 74":
  Exclusions."Age At End Of Period" in Interval[65, 74]

/*
@description: Patients aged [75 to 84 inclusive](#L1) on the last day of the period. The run finds ![](<#Stratum Age 75 To 84>) patients.
*/
define "Stratum Age 75 To 84":
  Exclusions."Age At End Of Period" in Interval[75, 84]

/*
@description: Patients aged [85 or older](#L1) on the last day of the period. The run finds ![](<#Stratum Age 85 And Older>) patients.
*/
define "Stratum Age 85 And Older":
  Exclusions."Age At End Of Period" >= 85

/*
@description: Grouped by [the coverage in the period](#Payer.Payer): Medicaid, Medicare, Commercial, or Other or none. The run finds ![](<#Payer Category>) patients.
*/
define "Payer Category":
  Payer."Payer"
