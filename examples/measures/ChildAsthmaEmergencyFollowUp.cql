/*
@description: Emergency department visits for asthma by patients 5 to 17 who went home, where a controller
  medication was prescribed at or just after the visit (or was already supplied) and the patient had an
  outpatient follow-up visit within 14 days.
@intent: An example encounter-based proportion measure, written for this repository, in the shape of published FHIR
  quality measures. Each emergency department visit is counted, not each patient. It exercises episode timing,
  diagnoses linked to an encounter, medication supply, follow-up windows and per-visit exceptions.
@scope: QI-Core 6.0.0. The visit must end at least 14 days before the end of the period, so its follow-up window
  is complete.
@nonGoal: Not a published measure, and not clinical guidance. Controller choice and dose are not checked.
@guidance: Higher is better. The measurement period is passed in at run time.
*/
library ChildAsthmaEmergencyFollowUp version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include CommonExclusions version '1.0.0' called Exclusions
include EmergencyEncounters version '1.0.0' called Emergency
include MedicationCoverage version '1.0.0' called Coverage
include PayerCategory version '1.0.0' called Payer

valueset "Asthma": 'http://example.org/fhir/ValueSet/asthma'
valueset "Chronic Lung Disease": 'http://example.org/fhir/ValueSet/chronic-lung-disease'
valueset "Asthma Controller Medication": 'http://example.org/fhir/ValueSet/asthma-controller-medication'
valueset "Medical Reason Not Given": 'http://example.org/fhir/ValueSet/medical-reason-not-given'
valueset "Patient Objection": 'http://example.org/fhir/ValueSet/patient-objection'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The visit carries an asthma diagnosis.
*/
define fluent function isForAsthma(Visit Encounter):
  exists ((Visit.diagnoses()) Diagnosis
    where Diagnosis.code in "Asthma")

/*
@description: The window in which a controller prescription counts for the visit: from arrival to a day after
  the visit ends.
*/
define fluent function prescribingWindow(Visit Encounter):
  Interval[Visit.arrival(), Visit.departure() + 1 day]

/*
@description: Emergency department visits for asthma by patients 5 to 17 at arrival that ended in the period, at
  least 14 days before its end, with the patient going home.
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() in Interval[5, 17]
      and Visit.departure() on or before end of "Measurement Period" - 14 days
      and Visit.wentHome()
      and Visit.isForAsthma()

/*
@description: Every visit in the initial population.
*/
define "Denominator":
  "Initial Population"

/*
@description: The patient has a chronic lung disease other than asthma, such as cystic fibrosis, at the visit.
*/
define fluent function hasChronicLungDisease(Visit Encounter):
  exists (([ConditionProblemsHealthConcerns: "Chronic Lung Disease"]
    union [ConditionEncounterDiagnosis: "Chronic Lung Disease"]) LungDisease
      where LungDisease.isNotRefuted()
        and LungDisease.prevalenceInterval() overlaps day of Visit.period)

/*
@description: Visits by patients with another chronic lung disease, or by patients in hospice in the period.
*/
define "Denominator Exclusions":
  "Denominator" Visit
    where Visit.hasChronicLungDisease()
      or Exclusions."Has Hospice Services"

/*
@description: Controller medication orders placed in the visit's prescribing window.
*/
define fluent function controllersPrescribed(Visit Encounter):
  [MedicationRequest: "Asthma Controller Medication"] Controller
    where Controller.isOrdered()
      and Controller.authoredOn during Visit.prescribingWindow()

/*
@description: Controller medication orders whose supply already covered the day the visit ended.
*/
define fluent function controllersAlreadySupplied(Visit Encounter):
  [MedicationRequest: "Asthma Controller Medication"] Controller
    where Controller.isOrdered()
      and Controller.supplyPeriod() includes date from Visit.departure()

/*
@description: A controller was prescribed for the visit or was already supplied.
*/
define fluent function hasController(Visit Encounter):
  exists Visit.controllersPrescribed()
    or exists Visit.controllersAlreadySupplied()

/*
@description: An outpatient visit followed within 14 days.
*/
define fluent function hasFollowUp(Visit Encounter):
  exists Visit.followUpWithin(14)

/*
@description: Visits with a controller and a follow-up visit within 14 days.
*/
define "Numerator":
  "Denominator" Visit
    where Visit.hasController()
      and Visit.hasFollowUp()

/*
@description: Visits where a controller was not prescribed in the window, for a medical reason or at the family's
  request.
*/
define "Denominator Exceptions":
  "Denominator" Visit
    where exists ([MedicationNotRequested: "Asthma Controller Medication"] NotPrescribed
      where NotPrescribed.authoredOn during Visit.prescribingWindow()
        and (NotPrescribed.reasonCode in "Medical Reason Not Given"
          or NotPrescribed.reasonCode in "Patient Objection"))

/*
@description: Stratifier: visits by patients 5 to 11 at arrival.
*/
define "Stratum Age 5 To 11":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[5, 11]

/*
@description: Stratifier: visits by patients 12 to 17 at arrival.
*/
define "Stratum Age 12 To 17":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[12, 17]

/*
@description: Stratifier: visits by patients covered by Medicaid in the period.
*/
define "Stratum Medicaid":
  "Initial Population" Visit
    where Payer."Payer" = 'Medicaid'

/*
@description: Supplemental: for each visit in the initial population, whether it had a controller and a follow-up.
*/
define "Visit Outcomes":
  "Initial Population" Visit
    return Tuple {
      visit: Visit.id,
      controller: Visit.hasController(),
      followUp: Visit.hasFollowUp()
    }
