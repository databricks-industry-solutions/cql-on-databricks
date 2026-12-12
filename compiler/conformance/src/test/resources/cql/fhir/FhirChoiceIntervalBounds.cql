library FhirChoiceIntervalBounds version '1.0.0'

// LANG-CHOICE: `low` and `high` read off an uncast choice element. QICore 6.0.0 declares `Condition.abatement` a
// choice of System types (DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String). An `if` chain tests
// which member is present and reads `.low` and `.high` on the element itself, then casts the point. HL7 CQL 1.5.3
// Author's Guide, Choice Types: a property of a choice is read from whichever member is present, so
// `abatement.low` is the Range's low or the Period's start.
//
// DATA (`data/qicore/Condition.ndjson`, `Patient.birthDate` in parentheses):
//   ab1 (1980-03-10) abatementDateTime 2026-03-15     -> [2026-03-15, 2026-03-15]
//   ab2 (1975-07-01) abatementAge 50 a                -> [2025-07-01, 2026-07-01)
//   ab3 (1990-01-15) abatementRange 30 a to 36 a      -> [2020-01-15, 2027-01-15)
//   ab4 (1985-11-20) abatementPeriod 2026-05-01 to 2026-06-30 -> [2026-05-01, 2026-06-30]
//   every other patient's condition has no abatement  -> null
//
// The reference (CQF 4.8.0) answers `is Interval<T>` true for an interval of any point type, so it takes the
// Interval<Quantity> arm for ab4's Period and returns null. The fixture declares that deviation; the compiler
// follows the spec.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]

context Patient

define fluent function abatementSpan(condition ConditionProblemsHealthConcerns):
  if condition.abatement is DateTime then
    Interval[condition.abatement as DateTime, condition.abatement as DateTime]
  else if condition.abatement is Quantity then
    Interval[ToDateTime(Patient.birthDate + (condition.abatement as Quantity)),
      ToDateTime(Patient.birthDate + (condition.abatement as Quantity) + 1 year))
  else if condition.abatement is Interval<Quantity> then
    Interval[ToDateTime(Patient.birthDate + (condition.abatement.low as Quantity)),
      ToDateTime(Patient.birthDate + (condition.abatement.high as Quantity) + 1 year))
  else if condition.abatement is Interval<DateTime> then
    Interval[condition.abatement.low as DateTime, condition.abatement.high as DateTime]
  else null as Interval<DateTime>

define "Abatement Spans":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.abatementSpan()

define "Abatement Ends In Period":
  exists ([ConditionProblemsHealthConcerns] Finding
    where end of Finding.abatementSpan() during day of "Measurement Period")

// The member tests alone. HL7 CQL 1.5.3 Reference, Types Operators, Is: true only when the value is of the type, so
// a Period's interval is an Interval<DateTime> and not an Interval<Quantity>.
define "Abatement Is Interval Of Quantity":
  [ConditionProblemsHealthConcerns] Finding
    where Finding.abatement is not null
    return Finding.abatement is Interval<Quantity>

define "Abatement Is Interval Of DateTime":
  [ConditionProblemsHealthConcerns] Finding
    where Finding.abatement is not null
    return Finding.abatement is Interval<DateTime>

// The same chain over either condition profile: a function taking a choice of the two, called over their union.
define fluent function abatementSpanEither(condition Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  if condition.abatement is DateTime then
    Interval[condition.abatement as DateTime, condition.abatement as DateTime]
  else if condition.abatement is Quantity then
    Interval[ToDateTime(Patient.birthDate + (condition.abatement as Quantity)),
      ToDateTime(Patient.birthDate + (condition.abatement as Quantity) + 1 year))
  else if condition.abatement is Interval<Quantity> then
    Interval[ToDateTime(Patient.birthDate + (condition.abatement.low as Quantity)),
      ToDateTime(Patient.birthDate + (condition.abatement.high as Quantity) + 1 year))
  else if condition.abatement is Interval<DateTime> then
    Interval[condition.abatement.low as DateTime, condition.abatement.high as DateTime]
  else null as Interval<DateTime>

define "Either Abatement Spans":
  ([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) Finding
    return Finding.abatementSpanEither()
