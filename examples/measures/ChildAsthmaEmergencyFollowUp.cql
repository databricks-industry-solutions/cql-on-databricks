/*
@description: Emergency department visits for asthma by children aged 5 to 17 inclusive who went home. A controller medicine must be ordered at or just after the visit, or already supplied. The child must have an outpatient follow-up visit within 14 days.
@intent: Show whether children with asthma who leave the emergency department get a controller medicine and a prompt follow-up visit.
@clinicalRationale: A child seen in the emergency department for asthma is at risk of another attack. A controller medicine and a prompt follow-up visit lower that risk. The 14 day follow-up window is set for this example. It is not a guideline interval.
@scope: QI-Core 6.0.0. The visit must end at least 14 days before the end of the period, so its follow-up window is complete.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: Controller choice and dose are not checked.
@nonGoal: The follow-up visit is not checked for its content. Any finished outpatient, telehealth or preventive visit counts.
@guidance: Each visit counts once, not each child. A child with two qualifying visits counts twice.
@howToRead: Each section states one rule in plain words. A link opens the CQL lines that carry the rule. Figures come from the latest run.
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
@description: An emergency visit is in the initial population when all of these are true:
@include:
  - [a visit that ended in the period](<#Emergency.Emergency Department Visits In Period>)
  - [aged 5 to 17 inclusive at arrival](#L2)
  - [ended no later than 14 days before the end of the period](#L3)
  - [the child went home](#L4)
  - [a diagnosis of asthma on the visit](#L5)

Sex of the children in this group: ![](<#Initial Population?show=histogram&by=sex>)
@rationale: An emergency visit for asthma shows that the child's asthma needed urgent care. The measure asks what happened next.
@guidance: Age is taken on the day of arrival, not at the end of the period. A visit with no discharge disposition recorded counts as going home, unless an inpatient admission starts within an hour of the visit's end, before or after it.
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() in Interval[5, 17]
      and Visit.departure() on or before end of "Measurement Period" - 14 days
      and Visit.wentHome()
      and Visit.isForAsthma()

/*
@description: Asthma emergency visits in [the initial population](<#Initial Population>), before any exclusion: ![](#Denominator?unit=records)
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
@description: A visit is set aside when any one of these is true:
@exclude:
  - [the child has a chronic lung disease other than asthma, such as cystic fibrosis, on the day of the visit](#L2)
  - [the child had hospice services in the period](<#Exclusions.Has Hospice Services>)

Visits set aside: ![](<#Denominator Exclusions?unit=records>)
@rationale: Another lung disease changes the plan of care, so the asthma steps in this measure do not fit those children. Hospice care changes the goals of care, so the same steps do not fit those children either.
@guidance: A diagnosis marked as refuted or entered in error does not count. Hospice services count from anywhere in the period, not only around the visit.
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
@description: A visit is in the numerator when both of these are true:
@include:
  - [a controller medicine was ordered at or just after the visit, or was already supplied](#L2)
  - [a follow-up visit within 14 days](#L3)

Visits that met both: ![](#Numerator?show=progress&unit=records)
@rationale: A controller lowers the chance of another attack. An early follow-up visit lets the clinician check the plan.
@guidance: An order counts only when it was written from arrival until one day after the visit ends, or when its supply still covered the day the visit ended. Telehealth and preventive visits count as follow-up.
*/
define "Numerator":
  "Denominator" Visit
    where Visit.hasController()
      and Visit.hasFollowUp()

/*
@description: A visit has an exception when all of these are true:
@include:
  - [a controller was recorded as not requested](#L2)
  - [the request was written from arrival until one day after the visit ends](#L3)
  - [the reason was a medical reason, or a patient objection](#L4-L5)

Visits with an exception: ![](<#Denominator Exceptions?unit=records>)
@rationale: A clinician may decide that a controller is not right for a child. The measure records these reasons, so a missing controller is not read as a missed step.
@guidance: A not-requested order with no reason recorded is not an exception.
*/
define "Denominator Exceptions":
  "Denominator" Visit
    where exists ([MedicationNotRequested: "Asthma Controller Medication"] NotPrescribed
      where NotPrescribed.authoredOn during Visit.prescribingWindow()
        and (NotPrescribed.reasonCode in "Medical Reason Not Given"
          or NotPrescribed.reasonCode in "Patient Objection"))

/*
@description: Visits in [the initial population](<#Initial Population>) by children [aged 5 to 11 inclusive at arrival](#L2): ![](<#Stratum Age 5 To 11?unit=records>)
*/
define "Stratum Age 5 To 11":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[5, 11]

/*
@description: Visits in [the initial population](<#Initial Population>) by children [aged 12 to 17 inclusive at arrival](#L2): ![](<#Stratum Age 12 To 17?unit=records>)
*/
define "Stratum Age 12 To 17":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[12, 17]

/*
@description: Visits in [the initial population](<#Initial Population>) where the [payer category](#Payer.Payer) in the period is Medicaid: ![](<#Stratum Medicaid?unit=records>)
@guidance: Any Medicaid coverage active in the period makes the child Medicaid, even when other coverage is also active.
*/
define "Stratum Medicaid":
  "Initial Population" Visit
    where Payer."Payer" = 'Medicaid'

/*
@description: One row for each visit in [the initial population](<#Initial Population>). Each row shows [whether a controller was prescribed or still supplied](#L4) and [whether a follow-up visit followed](#L5).

Rows in this list: ![](<#Visit Outcomes?unit=records>)
*/
define "Visit Outcomes":
  "Initial Population" Visit
    return Tuple {
      visit: Visit.id,
      controller: Visit.hasController(),
      followUp: Visit.hasFollowUp()
    }
