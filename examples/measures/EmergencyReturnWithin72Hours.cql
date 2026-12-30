/*
@description: Unplanned returns to the emergency department, or admissions, within 72 hours after an adult's emergency department visit that ended with the patient going home, per emergency department visit.
@intent: Show how often adults who go home from the emergency department come back to the emergency department, or are admitted, within 72 hours.
@clinicalRationale: An unplanned return soon after an emergency department visit can mean the first visit missed something, or the patient went home without what they needed.
@scope: QI-Core 6.0.0. An index visit ends in the period with the patient going home or leaving against medical advice. A return is an emergency department visit or an inpatient admission that starts after the index visit ends and within 72 hours, other than the index visit's own admission.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: A return is not checked for being related to the index visit's diagnosis.
@guidance: Each index visit counts once. A return is counted once in the numerator, even when two index visits lead to it.
@howToRead: Each section states one rule in plain words. A link opens the CQL lines that carry the rule. Figures come from the latest run.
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
@description: An emergency visit is in the initial population when all of these are true:
@include:
  - [a visit that ended in the period](<#Emergency.Emergency Department Visits In Period>)
  - [aged 18 or older at arrival](#L2)
  - [the patient went home or left against medical advice](#L3)

Sex of the adults in this group: ![](<#Initial Population?show=histogram&by=sex>)
@guidance: Age is taken on the day of arrival. A visit with no discharge disposition recorded counts as going home, unless an inpatient admission starts within an hour of the visit's end, before or after it.
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() >= 18
      and (Visit.wentHome() or Visit.leftAgainstAdvice())

/*
@description: Each visit in [the initial population](<#Initial Population>) is an index visit, the visit whose returns are counted. Index visits before any exclusion: ![](#Denominator?unit=records)
*/
define "Denominator":
  "Initial Population"

/*
@description: An index visit is set aside when any one of these is true:
@exclude:
  - [a planned return visit was ordered during the visit](#L2-L4)
  - [the patient had hospice services in the period](<#Exclusions.Has Hospice Services>)

Index visits set aside: ![](<#Denominator Exclusions?unit=records>)
@rationale: A return the clinician planned does not show a problem the visit missed. Hospice care changes the goals of care, so a return does not measure the same thing for these patients.
@guidance: The planned return order must be written during the visit itself, not before or after it. Hospice services count from anywhere in the period, not only around the visit.
*/
define "Denominator Exclusions":
  "Denominator" Visit
    where exists ([ServiceRequest: "Planned Return Visit"] PlannedReturn
      where PlannedReturn.isOrdered()
        and PlannedReturn.authoredOn during Visit.period)
      or Exclusions."Has Hospice Services"

/*
@description: A return is an emergency visit or an inpatient admission that arrives after an index visit ends, and [no later than 72 hours after it ends](#L2). Returns counted: ![](#Numerator?unit=records)
@guidance: A return counts once, even when it follows two index visits. The index visit's own admission does not count as a return.
*/
define "Numerator":
  distinct flatten (("Denominator" except "Denominator Exclusions") Visit
    return Visit.returnsWithin(72))

/*
@description: A return is set aside from the numerator when [one of its diagnoses is an injury](#L2-L3).

Returns set aside: ![](<#Numerator Exclusions?unit=records>)
@rationale: An injury is less likely to come from the problem treated at the index visit, so the measure shows these returns apart.
@guidance: Only encounter diagnoses on the return count, and a diagnosis marked as refuted or entered in error does not.
*/
define "Numerator Exclusions":
  "Numerator" Return
    where exists ((Return.diagnoses()) Diagnosis
      where Diagnosis.code in "Injury")

/*
@description: Index visits by adults [aged 18 to 64 inclusive at arrival](#L2): ![](<#Stratum Age 18 To 64?unit=records>)
*/
define "Stratum Age 18 To 64":
  "Denominator" Visit
    where Visit.ageAtArrival() in Interval[18, 64]

/*
@description: Index visits by adults [aged 65 or older at arrival](#L2): ![](<#Stratum Age 65 And Older?unit=records>)
*/
define "Stratum Age 65 And Older":
  "Denominator" Visit
    where Visit.ageAtArrival() >= 65

/*
@description: Returns admitted to hospital: [a return that is an inpatient admission](#L2), or [a return that ended in an admission](#L3). Returns admitted: ![](<#Returns Admitted?unit=records>)
@guidance: An admission ends a return when it starts within an hour of the return's end, before or after it.
*/
define "Returns Admitted":
  "Numerator" Return
    where Return.type in "Inpatient Admission"
      or Return.wasAdmitted()

/*
@description: One row for each index visit and each of its returns. Each row gives [the return](#L4) and [the hours from the index visit's end to the return's arrival](#L8).

Rows in this list: ![](<#Return Pairs?unit=records>)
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
