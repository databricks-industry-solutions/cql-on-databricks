/*
@description: Unplanned returns to the emergency department, or admissions, within 72 hours after an adult's
  emergency department visit that ended with the patient going home, per emergency department visit.
@intent: An example encounter-based ratio measure, written for this repository, in the shape of published FHIR
  quality measures. The denominator counts index visits and the numerator counts the return encounters that
  follow them. It exercises episode chaining across encounters, planned-return orders, numerator exclusions and
  stratifiers on both populations.
@scope: QI-Core 6.0.0. An index visit ends in the period with the patient going home or leaving against medical
  advice. A return is an emergency department visit or an inpatient admission that starts after the index visit
  ends and within 72 hours, other than the index visit's own admission.
@nonGoal: Not a published measure, and not clinical guidance. A return is not checked for being related to the
  index visit's diagnosis.
@guidance: Lower is better. The measurement period is passed in at run time.
*/
library EmergencyReturnWithin72Hours version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include CommonExclusions version '1.0.0' called Exclusions
include EmergencyEncounters version '1.0.0' called Emergency

valueset "Inpatient Admission": 'http://example.org/fhir/ValueSet/inpatient-admission'
valueset "Planned Return Visit": 'http://example.org/fhir/ValueSet/planned-return-visit'
valueset "Injury": 'http://example.org/fhir/ValueSet/injury'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: Emergency department visits by adults 18 or older at arrival that ended in the period with the
  patient going home or leaving against medical advice.
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() >= 18
      and (Visit.wentHome() or Visit.leftAgainstAdvice())

/*
@description: Every visit in the initial population.
*/
define "Denominator":
  "Initial Population"

/*
@description: Visits during which a return visit was ordered, and visits by patients in hospice in the period.
*/
define "Denominator Exclusions":
  "Denominator" Visit
    where exists ([ServiceRequest: "Planned Return Visit"] PlannedReturn
      where PlannedReturn.isOrdered()
        and PlannedReturn.authoredOn during Visit.period)
      or Exclusions."Has Hospice Services"

/*
@description: The return encounters within 72 hours of an index visit that is not excluded, each counted once.
*/
define "Numerator":
  distinct flatten (("Denominator" except "Denominator Exclusions") Visit
    return Visit.returnsWithin(72))

/*
@description: Returns for an injury, which are counted apart as likely unrelated to the index visit.
*/
define "Numerator Exclusions":
  "Numerator" Return
    where exists ((Return.diagnoses()) Diagnosis
      where Diagnosis.code in "Injury")

/*
@description: Stratifier: index visits by patients 18 to 64 at arrival.
*/
define "Stratum Age 18 To 64":
  "Denominator" Visit
    where Visit.ageAtArrival() in Interval[18, 64]

/*
@description: Stratifier: index visits by patients 65 or older at arrival.
*/
define "Stratum Age 65 And Older":
  "Denominator" Visit
    where Visit.ageAtArrival() >= 65

/*
@description: Stratifier: returns that were inpatient admissions or that ended in one.
*/
define "Returns Admitted":
  "Numerator" Return
    where Return.type in "Inpatient Admission"
      or Return.wasAdmitted()

/*
@description: Supplemental: each index visit with each of its returns and the hours between them.
*/
define "Return Pairs":
  from
    ("Denominator" except "Denominator Exclusions") Visit,
    "Numerator" Return
    where Return in Visit.returnsWithin(72)
    return Tuple {
      indexVisit: Visit.id,
      returnVisit: Return.id,
      hoursToReturn: hours between Visit.departure() and Return.arrival()
    }
