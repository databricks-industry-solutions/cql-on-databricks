library FhirAgeOnsetPrevalence version '1.0.0'

// LANG-CHOICE, LANG-INTERVAL, LANG-QUANTITY: a prevalence interval from a Condition's `onset[x]` and `abatement[x]`,
// where an `Age` onset or abatement adds the age to the patient's birth date (and a year for the end). HL7 CQL 1.5.3
// CQL Reference, Date and Time Operators, Add: a Date plus a calendar quantity is a Date; FHIR R4 Condition: an
// `onsetAge` is the patient's age at onset.
//
// DATA (`data/qicore-constructs/Condition.ndjson`, `Patient.ndjson`):
//   ag1 (born 1980-04-10): a problem with onset age 40 years and abatement age 42 years; one with onset 2020-05-05
//   ag2 (born 1990-01-01): a problem with onset age 30 years and no abatement
//   ag3: none
//   Prevalence Starts:   ag1 {2020-04-10, 2020-05-05}   ag2 {2020-01-01}
//   Prevalence Ends:     ag1 {2023-04-09}   ag2 {}   (of abated conditions; the abatement age's year ends the day before)
//   Active In 2021 for co2 (a string onset, no abatement) is a declared deviation: both bounds are null and closed,
//   which the CQL Reference reads as unbounded (Interval Operators, Start and End); CQF 4.8.0 overlaps nothing.
//   Onset Dates:         as Prevalence Starts   Onset Years: ag1 {2020, 2020}   ag2 {2020}
//   Birth Plus Onset:    ag1 {2020-04-10, null}   ag2 {2020-01-01}
//   Active In 2021:      ag1 true   ag2 true   ag3 false
//   Ages At Onset:       ag1 {40, 40}   ag2 {30}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Dx": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then
      Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then
      Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
    else null as Interval<DateTime>
  end

define fluent function abatementInterval(C ConditionProblemsHealthConcerns):
  if C.abatement is DateTime then Interval[C.abatement as DateTime, C.abatement as DateTime]
  else if C.abatement is Quantity then
    Interval[Patient.birthDate + (C.abatement as Quantity), Patient.birthDate + (C.abatement as Quantity) + 1 year)
  else if C.abatement is Interval<DateTime> then C.abatement as Interval<DateTime>
  else null as Interval<DateTime>

define fluent function prevalence(C ConditionProblemsHealthConcerns):
  Interval[start of C.onset.toInterval(), end of C.abatementInterval()]

define fluent function onsetDate(C ConditionProblemsHealthConcerns):
  date from start of C.onset.toInterval()

define fluent function birthPlusOnset(C ConditionProblemsHealthConcerns):
  if C.onset is Quantity then date from (Patient.birthDate + (C.onset as Quantity)) else null

define "Prevalence Starts":
  [ConditionProblemsHealthConcerns: "Dx"] C return date from start of C.prevalence()

define "Prevalence Ends":
  [ConditionProblemsHealthConcerns: "Dx"] C where C.abatement is not null return all date from end of C.prevalence()

define "Active In 2021":
  exists ([ConditionProblemsHealthConcerns: "Dx"] C where C.prevalence() overlaps Interval[@2021-01-01, @2021-12-31])

define "Onset Dates":
  [ConditionProblemsHealthConcerns: "Dx"] C return all C.onsetDate()

define "Birth Plus Onset":
  [ConditionProblemsHealthConcerns: "Dx"] C return all C.birthPlusOnset()

define "Onset Years":
  [ConditionProblemsHealthConcerns: "Dx"] C return all year from C.onsetDate()

define "Ages At Onset":
  [ConditionProblemsHealthConcerns: "Dx"] C return all AgeInYearsAt(date from start of C.prevalence())
