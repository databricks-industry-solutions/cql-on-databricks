library FhirPrevalenceWindowChain version '1.0.0'

// LANG-INTERVAL, LANG-FUNCTION, LANG-QUERY-DEFREF: the end of an interval define, read by a timing phrase, where the
// define comes from a `First(... with ... sort by ...)` whose related visits are kept by a `with` over a union of
// conditions of two profiles, each read through fluent functions that build an interval from a choice (onset and
// abatement) several times over. HL7 CQL 1.5.3 Reference, Interval Operators, Start and End, Overlaps; Timing Phrases
// (`occurs on or before day of`, `ends during day of`); Defining Functions (fluent functions).
//
// DATA (`data/qicore-measure-forms/`), patients pw1 to pw6: an assessment over 9 on 2025-03-08 and a finished visit on
// 2025-03-10 inside the identification period (2024-11-01 to 2025-11-01).
// - pw1: an active problem with onset 2025-01-01 and no abatement; died 2026-04-01, inside the window.
// - pw2: an encounter diagnosis, resolved, with an onset Period 2024-12-01 to 2025-01-01 and an abatement 2025-03-20;
//   died 2026-06-01, after the window.
// - pw3: an active problem with an onset Age of 54 years (born 1970-06-01); died 2026-02-01.
// - pw4: a relapsed problem with no verification status, an onset Period from 2020-01-01 and an abatement Period
//   2026-01-01 to 2026-12-31; a deceased flag only.
// - pw5: a refuted problem (not verified), so no visit counts and no window; died 2026-04-01.
// - pw6: an inactive encounter diagnosis whose abatement is null. Its interval ends at an open null bound, so its end
//   is unknown, `overlaps` is null and no visit counts; died 2026-05-07.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionClinicalStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-clinical'
codesystem "ConditionVerificationStatusCodes": 'http://terminology.hl7.org/CodeSystem/condition-ver-status'

valueset "PHQ": 'http://example.org/fhir/ValueSet/cql-test-mf-phq'
valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'
valueset "Mood": 'http://example.org/fhir/ValueSet/cql-test-mf-mood'
valueset "Low Mood": 'http://example.org/fhir/ValueSet/cql-test-mf-low-mood'

code "active": 'active' from "ConditionClinicalStatusCodes"
code "recurrence": 'recurrence' from "ConditionClinicalStatusCodes"
code "relapse": 'relapse' from "ConditionClinicalStatusCodes"
code "confirmed": 'confirmed' from "ConditionVerificationStatusCodes"
code "unconfirmed": 'unconfirmed' from "ConditionVerificationStatusCodes"
code "provisional": 'provisional' from "ConditionVerificationStatusCodes"
code "differential": 'differential' from "ConditionVerificationStatusCodes"

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.0, @2027-01-01T00:00:00.0)

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then
      Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then
      Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
    when choice is Timing then null as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function abatementInterval(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  if condition.abatement is DateTime then
    Interval[condition.abatement as DateTime, condition.abatement as DateTime]
  else if condition.abatement is Quantity then
    Interval[Patient.birthDate + (condition.abatement as Quantity), Patient.birthDate + (condition.abatement as Quantity) + 1 year)
  else if condition.abatement is Interval<Quantity> then
    Interval[Patient.birthDate + (condition.abatement.low as Quantity), Patient.birthDate + (condition.abatement.high as Quantity) + 1 year)
  else if condition.abatement is Interval<DateTime> then
    Interval[condition.abatement.low, condition.abatement.high)
  else null as Interval<DateTime>

define fluent function prevalenceInterval(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  if condition.clinicalStatus ~ "active" or condition.clinicalStatus ~ "recurrence" or condition.clinicalStatus ~ "relapse"
    then Interval[start of condition.onset.toInterval(), end of condition.abatementInterval()]
  else (end of condition.abatementInterval()) abatementDate
    return if abatementDate is null
      then Interval[start of condition.onset.toInterval(), abatementDate)
      else Interval[start of condition.onset.toInterval(), abatementDate]

define fluent function isVerified(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  condition.verificationStatus is not null implies (condition.verificationStatus ~ "confirmed"
    or condition.verificationStatus ~ "unconfirmed" or condition.verificationStatus ~ "provisional"
    or condition.verificationStatus ~ "differential")

define "Identification Period":
  Interval[start of "Measurement Period" - 14 months, start of "Measurement Period" - 2 months)

define "High Assessments":
  [ObservationScreeningAssessment: "PHQ"] A
    where A.value > 9 and A.status in { 'final', 'amended', 'corrected' }

define "Mood Conditions":
  ([ConditionProblemsHealthConcerns: "Mood"]
    union [ConditionEncounterDiagnosis: "Mood"]
    union [ConditionProblemsHealthConcerns: "Low Mood"]
    union [ConditionEncounterDiagnosis: "Low Mood"]) C
    where C.isVerified()

define "Mood Visits":
  [Encounter: "Visit"] V
    with "Mood Conditions" C
      such that V.period overlaps C.prevalenceInterval()
        and V.period ends during day of "Identification Period"
        and V.status = 'finished'

define "Index Assessment":
  First("High Assessments" A
    with "Mood Visits" V
      such that A.effective.toInterval() during day of Interval[start of V.period - 7 days, end of V.period]
    sort by start of effective.toInterval())

define "Window":
  "Index Assessment" I
    let YearAfter: date from start of I.effective.toInterval() + 12 months
    return Interval[YearAfter - 60 days, YearAfter + 60 days]

define "Patient Expired":
  Patient.deceased occurs on or before day of end of "Window"

// A window over an index no patient has: no assessment scores over 27, the top of the PHQ-9 scale. Every row of the
// index define is then empty, and the window and the death test over it are null for every patient.
define "Index Over Scale":
  First("High Assessments" A
    with "Mood Visits" V
      such that A.effective.toInterval() during day of Interval[start of V.period - 7 days, end of V.period]
    where A.value > 27
    sort by start of effective.toInterval())

define "Window Over Scale":
  "Index Over Scale" I
    let YearAfter: date from start of I.effective.toInterval() + 12 months
    return Interval[YearAfter - 60 days, YearAfter + 60 days]

define "Patient Expired Over Scale":
  Patient.deceased occurs on or before day of end of "Window Over Scale"
