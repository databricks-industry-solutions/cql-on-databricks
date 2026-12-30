/*
@description: Adults 18 or older with a finished outpatient, telehealth or preventive visit during the flu season. The measure asks whether each received an influenza vaccine in that season. An example measure, written for this repository. Not a published measure.
@intent: Shows how many adults were vaccinated against influenza in the flu season. A vaccine the patient declined, or that a medical reason ruled out, is recorded as not done, with its reason.
@clinicalRecommendation: Adults should receive an influenza vaccine every year, unless a medical reason rules it out.
@scope: Adults 18 or older at the start of the flu season, with a finished outpatient, telehealth or preventive visit during that season.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: Children are not counted, and earlier flu seasons are not counted.
@guidance: The flu season runs from August 1 of the year before to March 31 of the period's year, for a calendar-year period. A vaccine recorded as not done because the patient objected, or for a medical reason, is a denominator exception. Patients in hospice care are excluded.
@howToRead: Figures count patients. Where a section counts visits or vaccines, it says so. The sections follow the order of the population: who is in it, who is left out, and who is vaccinated.
*/
library AdultFluImmunization version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include MeasureCommon version '1.0.0' called Common

valueset "Influenza Vaccine": 'http://example.org/fhir/ValueSet/influenza-vaccine'
valueset "Patient Objection": 'http://example.org/fhir/ValueSet/patient-objection'
valueset "Medical Reason Not Given": 'http://example.org/fhir/ValueSet/medical-reason-not-given'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The flu season that ends in a period: from five months before the period starts to three months
  after. For a calendar-year period, August 1 of the year before to March 31 of the period's year.
*/
define function "Flu Season"(period Interval<DateTime>):
  Interval[start of period - 5 months, start of period + 3 months)

/*
@description: [Outpatient, telehealth or preventive visits](<#Common.Outpatient Visit>) that are [finished](#L2) and whose whole period falls [inside the flu season](#L3). A visit with any other status does not count.
@guidance: For a calendar-year period, a visit that ends on or after April 1 does not count, even by a few hours. The run counts visits, not patients, and finds ![](<#Flu Season Encounters?unit=records>) of them.
*/
define "Flu Season Encounters":
  [Encounter: Common."Outpatient Visit"] Visit
    where Visit.status = 'finished'
      and Visit.period during day of "Flu Season"("Measurement Period")

/*
@description: Adults who meet both of these:
@include:
  - [aged 18 or older](#L1) on the first day of the flu season
  - with a [qualifying visit](<#Flu Season Encounters>) in the flu season

The chart spreads the population by age at the start of the measurement period, not on the first day of the season: ![](<#Initial Population?show=histogram&by=age>).
@guidance: Age is taken on the first day of the season, not on the day of the visit. A patient who turns 18 during the season is not in the population.
*/
define "Initial Population":
  AgeInYearsAt(date from start of "Flu Season"("Measurement Period")) >= 18
    and exists "Flu Season Encounters"

/*
@description: Everyone [in the initial population](<#Initial Population>). The run finds ![](#Denominator) patients.
*/
define "Denominator":
  "Initial Population"

/*
@description: Patients who are [in hospice care](<#Common.In Hospice Care>) during the measurement period. The run finds ![](<#Denominator Exclusions>) such patients.
*/
define "Denominator Exclusions":
  Common."In Hospice Care"

/*
@description: Patients with an [immunization record](<#Immunization?kind=retrieve&valueset=Influenza Vaccine>) for an [influenza vaccine](<#Influenza Vaccine>) that is [completed](#L2) and [given in the flu season](#L3). ![](#Numerator?show=progress) of the eligible patients had a vaccine in the season.
@guidance: A vaccine given before the flu season starts does not count, even if the patient was vaccinated only a few months earlier.
*/
define "Numerator":
  exists ([Immunization: "Influenza Vaccine"] Vaccine
    where Vaccine.status = 'completed'
      and (Vaccine.occurrence as DateTime) during day of "Flu Season"("Measurement Period"))

/*
@description: Patients whose [influenza vaccine](<#Influenza Vaccine>) is recorded as [not done](#L2) [in the flu season](#L5), for one of these reasons:
@exclude:
  - a [patient objection](<#Patient Objection>)
  - a [medical reason](<#Medical Reason Not Given>)

The run finds ![](<#Denominator Exceptions>) patients with such a record.
@rationale: A patient who declines a vaccine, or for whom a medical reason rules it out, has not been missed for lack of care.
@guidance: The reason goes in the status reason of the record. A vaccine recorded as not done for any other reason is not an exception.
*/
define "Denominator Exceptions":
  exists ([ImmunizationNotDone: "Influenza Vaccine"] NotGiven
    where NotGiven.status = 'not-done'
      and (NotGiven.statusReason in "Patient Objection"
        or NotGiven.statusReason in "Medical Reason Not Given")
      and NotGiven.recorded during day of "Flu Season"("Measurement Period"))
