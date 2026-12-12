library FhirChoiceArgumentWide version '1.0.0'

// LANG-CHOICE: a FHIR choice element passed fluently to a function whose parameter is a wider choice, holding
// quantities as well as date-times. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: an argument binds to its
// parameter, and `is`, `as` and `is null` read it by the type its value has. QICore 6.0.0 declares
// `Condition.onset` a choice of DateTime, Quantity, Interval<DateTime>, Interval<Quantity> and String.
//
// DATA (`data/qicore/Condition.ndjson`, `Patient.birthDate` in parentheses):
//   a1 (1986-01-01) onsetAge 40         -> [2026-01-01, 2027-01-01)
//   a4 (1990-06-15) onsetRange 30-35 a  -> [2020-06-15, 2026-06-15)
//   a5 (no birth date) onsetAge 40      -> no interval
//   ab1 (1980-03-10) onsetDateTime 2026-02-01 -> [2026-02-01, 2026-02-01]
//   ab2, ab3, ab4: no onset              -> null, and not present
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function toSpan(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  if choice is DateTime then
    Interval[choice as DateTime, choice as DateTime]
  else if choice is Quantity then
    Interval[ToDateTime(Patient.birthDate + (choice as Quantity)),
      ToDateTime(Patient.birthDate + (choice as Quantity) + 1 year))
  else if choice is Interval<Quantity> then
    Interval[ToDateTime(Patient.birthDate + (choice.low as Quantity)),
      ToDateTime(Patient.birthDate + (choice.high as Quantity) + 1 year))
  else null as Interval<DateTime>

define fluent function isPresent(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  choice is not null

// The parameter passed on to a function that does not test or cast it, and returned whole.
define fluent function spanVia(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  choice.toSpan()

define fluent function same(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  choice

define "Onset Spans":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.toSpan()

define "Onset Present":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.isPresent()

define "Onset Spans Passed On":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.spanVia()

define "Onset Returned Whole":
  [ConditionProblemsHealthConcerns] Finding
    where Finding.onset is Quantity
    return Finding.onset.same()

define "Onset Returned Whole Is Null":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.same() is null

define "Onset Returned Whole Is Quantity":
  [ConditionProblemsHealthConcerns] Finding
    return Finding.onset.same() is Quantity
