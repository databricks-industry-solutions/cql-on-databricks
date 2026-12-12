/*
@description: For adults who arrive at the emergency department confused or unresponsive, the minutes from arrival
  to the first blood glucose result, as a median over their visits.
@intent: An example encounter-based continuous-variable measure, written for this repository, in the shape of
  published FHIR quality measures. Each visit contributes one observation: a measure observation function of the
  visit. It exercises arrival times from status history, results within an encounter, durations in minutes and
  per-visit exclusions.
@scope: QI-Core 6.0.0. Altered mental status is a diagnosis on the visit or a reason for the visit. The glucose
  result's time is its collection time.
@nonGoal: Not a published measure, and not clinical guidance.
@guidance: Lower is better. The measurement period is passed in at run time. Visits with a glucose measured in the
  hour before arrival, with no glucose result before departure, or where the patient left against advice or died
  within 30 minutes, are excluded.
*/
library EmergencyTimeToGlucose version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include ClinicalStatusHelpers version '1.0.0' called Status
include EmergencyEncounters version '1.0.0' called Emergency

valueset "Altered Mental Status": 'http://example.org/fhir/ValueSet/altered-mental-status'
valueset "Blood Glucose": 'http://example.org/fhir/ValueSet/blood-glucose'
valueset "Diabetes": 'http://example.org/fhir/ValueSet/diabetes'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: The visit is for altered mental status: a diagnosis on the visit, or a reason given for it.
*/
define fluent function isForAlteredMentalStatus(Visit Encounter):
  exists ((Visit.diagnoses()) Diagnosis
    where Diagnosis.code in "Altered Mental Status")
    or Visit.reasonCode in "Altered Mental Status"

/*
@description: Blood glucose results collected from arrival to departure.
*/
define fluent function glucoseResults(Visit Encounter):
  [LaboratoryResultObservation: "Blood Glucose"] Glucose
    where Glucose.isResulted()
      and Glucose.resultTime() during Interval[Visit.arrival(), Visit.departure()]

/*
@description: The time the first blood glucose of the visit was collected.
*/
define fluent function firstGlucoseTime(Visit Encounter):
  Min((Visit.glucoseResults()) Glucose
    return Glucose.resultTime())

/*
@description: A blood glucose was collected in the hour before arrival, such as by an ambulance crew.
*/
define fluent function hadGlucoseBeforeArrival(Visit Encounter):
  exists ([LaboratoryResultObservation: "Blood Glucose"] Glucose
    where Glucose.isResulted()
      and Glucose.resultTime() during Interval[Visit.arrival() - 1 hour, Visit.arrival()))

/*
@description: Emergency department visits for altered mental status by adults 18 or older at arrival that ended
  in the period.
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() >= 18
      and Visit.isForAlteredMentalStatus()

/*
@description: Every visit in the initial population.
*/
define "Measure Population":
  "Initial Population"

/*
@description: Visits with a glucose before arrival, no glucose before departure, or where the patient left against
  advice or died within 30 minutes of arrival.
*/
define "Measure Population Exclusions":
  "Measure Population" Visit
    where Visit.hadGlucoseBeforeArrival()
      or Visit.firstGlucoseTime() is null
      or Visit.leftAgainstAdvice()
      or (Visit.diedDuringVisit() and Visit.departure() before Visit.arrival() + 30 minutes)

/*
@description: The measure observation: minutes from arrival to the first blood glucose collection.
*/
define function "Minutes To First Glucose"(Visit Encounter):
  minutes between Visit.arrival() and Visit.firstGlucoseTime()

/*
@description: Supplemental: each visit left after the exclusions, with its measure observation.
*/
define "Visit Observations":
  ("Measure Population" except "Measure Population Exclusions") Visit
    return Tuple {
      visit: Visit.id,
      minutesToGlucose: "Minutes To First Glucose"(Visit)
    }

/*
@description: Supplemental: the median of the measure observations.
*/
define "Median Minutes To First Glucose":
  Median("Visit Observations" Observation return Observation.minutesToGlucose)

/*
@description: Stratifier: visits by patients 18 to 64 at arrival.
*/
define "Stratum Age 18 To 64":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[18, 64]

/*
@description: Stratifier: visits by patients 65 or older at arrival.
*/
define "Stratum Age 65 And Older":
  "Initial Population" Visit
    where Visit.ageAtArrival() >= 65

/*
@description: Stratifier: visits by patients with diabetes known before arrival.
*/
define "Stratum Known Diabetes":
  "Initial Population" Visit
    where exists (([ConditionProblemsHealthConcerns: "Diabetes"]
      union [ConditionEncounterDiagnosis: "Diabetes"]) DiabetesDiagnosis
        where DiabetesDiagnosis.isNotRefuted()
          and DiabetesDiagnosis.prevalenceInterval() starts before Visit.arrival())
