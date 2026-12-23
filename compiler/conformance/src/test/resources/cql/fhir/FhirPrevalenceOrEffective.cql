library FhirPrevalenceOrEffective version '1.0.0'

// LANG-CHOICE-MODEL, LANG-CHOICE-RESOURCE, LANG-INTERVAL: over a union of observations and conditions, the first
// non-null of a condition's prevalence interval and an observation's effective time as an interval, compared with a
// visit. Each helper is a conditional whose arms read `low` and `high` off a FHIR choice element (`onset[x]`,
// `abatement[x]`, `effective[x]`). HL7 CQL 1.5.3 Reference, Nullological Operators, Coalesce: the first non-null
// argument. Interval Operators: `low`, `high`, `start` and `end`, and Starts. Type Operators, Is and As. FHIR R4:
// Condition.onset[x] and abatement[x] are a dateTime, an Age, a Period, a Range or a string, and
// Observation.effective[x] a dateTime, a Period, a Timing or an instant.
//
// DATA (`data/qicore-prevalence/Condition.ndjson`, `Observation.ndjson`, `Encounter.ndjson`, `Patient.ndjson`): the
// pv* patients, each born 1980-01-01, each with a visit on 2026-06-01.
//   pv1: an active problem with onset 2026-05-01 (dateTime) and an inactive one with onset period 2026-07-01 to 07-05
//        and abatement 2026-07-10 (dateTime)
//   pv2: an active problem with onset age 40 years, and an inactive one with onset range 40 to 41 years and
//        abatement period 2026-01-01 to 01-31
//   pv3: a final screening at 2026-05-15 (dateTime) and one over 2026-06-10 to 06-12 (period)
//   pv4: a screening with no effective time and a problem with no onset
//   Findings Before A Visit:  pv1 {pv1-v}   pv2 {pv2-v}   pv3 {pv3-v}   pv4 {}
//   Finding Starts:           each finding's start, by id: pv2-c2 starts 2020-01-01, its onset range's low. CQF
//                             4.8.0 gives null: it answers true for `is Interval<DateTime>` of the Range's
//                             Interval<Quantity>, which the fixture declares (CONF-REF-DEVIATION)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionClinical": 'http://terminology.hl7.org/CodeSystem/condition-clinical'

code "Active": 'active' from "ConditionClinical"
code "Recurrence": 'recurrence' from "ConditionClinical"
code "Relapse": 'relapse' from "ConditionClinical"

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then
      Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then
      Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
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
  if condition.clinicalStatus ~ "Active" or condition.clinicalStatus ~ "Recurrence" or condition.clinicalStatus ~ "Relapse" then
    Interval[start of condition.onset.toInterval(), end of condition.abatementInterval()]
  else
    (end of condition.abatementInterval()) abatementDate
      return if abatementDate is null then Interval[start of condition.onset.toInterval(), abatementDate)
        else Interval[start of condition.onset.toInterval(), abatementDate]

define "Findings":
  [ObservationScreeningAssessment] union ([ConditionProblemsHealthConcerns] union [ConditionEncounterDiagnosis])

define "Findings Before A Visit":
  [Encounter] E
    with "Findings" X
      such that Coalesce(X.prevalenceInterval(), X.effective.toInterval()) starts before end of E.period
    return E.id

define "Finding Starts":
  "Findings" X
    return Tuple { id: X.id, starts: start of Coalesce(X.prevalenceInterval(), X.effective.toInterval()) }
