/*
@description: For adults who arrive at the emergency department with altered mental status, such as confusion or unresponsiveness, the minutes from arrival to the first blood glucose collected, as a median over their visits.
@intent: Show how long adults with altered mental status wait in the emergency department for a first blood glucose.
@clinicalRationale: Low blood sugar is a common, quickly reversible cause of confusion or unresponsiveness. Measuring it early lets treatment start without delay.
@scope: QI-Core 6.0.0. Altered mental status is a diagnosis on the visit or a reason for the visit. The glucose result's time is its collection time.
@nonGoal: Not a published measure, and not clinical guidance.
@nonGoal: The glucose value is not checked. Only the time of the first result counts.
@guidance: A glucose drawn in the hour before arrival, such as by an ambulance crew, removes the visit. It does not count as a zero minute wait.
@howToRead: Each section states one rule in plain words. A link opens the CQL lines that carry the rule. Figures come from the latest run.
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
@description: An emergency visit is in the initial population when all of these are true:
@include:
  - [a visit that ended in the period](<#Emergency.Emergency Department Visits In Period>)
  - [aged 18 or older at arrival](#L2)
  - [a diagnosis of altered mental status on the visit, or a reason given for it](#L3)

Sex of the adults in this group: ![](<#Initial Population?show=histogram&by=sex>)
*/
define "Initial Population":
  Emergency."Emergency Department Visits In Period" Visit
    where Visit.ageAtArrival() >= 18
      and Visit.isForAlteredMentalStatus()

/*
@description: Visits in [the initial population](<#Initial Population>) before any exclusion: ![](<#Measure Population?unit=records>)
*/
define "Measure Population":
  "Initial Population"

/*
@description: A visit is set aside when any one of these is true:
@exclude:
  - [a glucose was drawn in the hour before arrival](#L2)
  - [no glucose result was recorded before departure](#L3)
  - [the patient left against medical advice](#L4)
  - [the visit ended in death less than 30 minutes after arrival](#L5)

Visits set aside: ![](<#Measure Population Exclusions?unit=records>)
@rationale: A glucose drawn before arrival was not measured in this visit. A patient who leaves early has no full visit to time.
@guidance: Set-aside visits leave the median. They are not counted as zero or as a long wait.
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
@description: One row for each visit left after the exclusions, with [the minutes from arrival to its first glucose](#L4).

Rows in this list: ![](<#Visit Observations?unit=records>)
*/
define "Visit Observations":
  ("Measure Population" except "Measure Population Exclusions") Visit
    return Tuple {
      visit: Visit.id,
      minutesToGlucose: "Minutes To First Glucose"(Visit)
    }

/*
@description: The middle value of the minutes to first glucose, across the rows of the visit observations.

Patients with a median: ![](<#Median Minutes To First Glucose>)
*/
define "Median Minutes To First Glucose":
  Median("Visit Observations" Observation return Observation.minutesToGlucose)

/*
@description: Visits in [the initial population](<#Initial Population>) by adults [aged 18 to 64 inclusive at arrival](#L2): ![](<#Stratum Age 18 To 64?unit=records>)
*/
define "Stratum Age 18 To 64":
  "Initial Population" Visit
    where Visit.ageAtArrival() in Interval[18, 64]

/*
@description: Visits in [the initial population](<#Initial Population>) by adults [aged 65 or older at arrival](#L2): ![](<#Stratum Age 65 And Older?unit=records>)
*/
define "Stratum Age 65 And Older":
  "Initial Population" Visit
    where Visit.ageAtArrival() >= 65

/*
@description: Visits in [the initial population](<#Initial Population>) by adults with [a diabetes diagnosis that started before arrival](#L2-L5): ![](<#Stratum Known Diabetes?unit=records>)
@rationale: Low blood sugar is a known cause of altered mental status in people with diabetes. This stratum shows whether their wait differs.
@guidance: A diabetes diagnosis counts when it is on the problem list or on an encounter, and it is not marked refuted or entered in error.
*/
define "Stratum Known Diabetes":
  "Initial Population" Visit
    where exists (([ConditionProblemsHealthConcerns: "Diabetes"]
      union [ConditionEncounterDiagnosis: "Diabetes"]) DiabetesDiagnosis
        where DiabetesDiagnosis.isNotRefuted()
          and DiabetesDiagnosis.prevalenceInterval() starts before Visit.arrival())
