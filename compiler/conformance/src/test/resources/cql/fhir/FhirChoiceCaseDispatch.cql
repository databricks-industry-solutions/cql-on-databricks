library FhirChoiceCaseDispatch version '1.0.0'

// LANG-CHOICE: a function dispatches on a choice parameter with `case`, reading `low` and `high` off the uncast
// choice in the Interval<Quantity> arm. A second function binds the first's interval in a singleton query, and the
// point it returns is compared `during day of` the period. HL7 CQL 1.5.3 Reference, Conditional Operators, Case,
// and Author's Guide, Queries: a query over a single value returns a single value.
//
// DATA (`data/qicore/Condition.ndjson`, `Patient.birthDate` in parentheses), period 2026:
//   a1 (1986-01-01) onsetAge 40        -> [2026-01-01, 2027-01-01), end 2027-01-01: not in the period
//   a4 (1990-06-15) onsetRange 30-35 a -> [2020-06-15, 2026-06-15), end 2026-06-15: in the period
//   ab1 (1980-03-10) onsetDateTime 2026-02-01 -> end 2026-02-01: in the period
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]

context Patient

define fluent function toSpan(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Quantity then
      Interval[ToDateTime(Patient.birthDate + (choice as Quantity)),
        ToDateTime(Patient.birthDate + (choice as Quantity) + 1 year))
    when choice is Interval<Quantity> then
      Interval[ToDateTime(Patient.birthDate + (choice.low as Quantity)),
        ToDateTime(Patient.birthDate + (choice.high as Quantity) + 1 year))
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function latest(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  (choice.toSpan()) period
    return if end of period is null then start of period else end of period

define "Onset Spans":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.toSpan()

define "Onset Latest":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.latest()

define "Onset Ends In Period":
  exists ([ConditionProblemsHealthConcerns] Finding
    where Finding.onset.latest() during day of "Measurement Period")
