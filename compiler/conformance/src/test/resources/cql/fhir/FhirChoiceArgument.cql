library FhirChoiceArgument version '1.0.0'

// A FHIR choice element passed to a function whose parameter is a choice (LANG-CHOICE). HL7 CQL 1.5.3 Author's Guide,
// Libraries, Functions: an argument binds to its parameter, and inside the function `is` and `as` test and cast the
// choice by the type its value has. FHIR R4, Procedure: `performed[x]` is a dateTime, a Period, a string, an Age or a
// Range.
//
// DATA (`data/qicore/Procedure.ndjson`): a1 performed at a dateTime, a2 over a Period; the other procedures have none.

using QICore version '6.0.0'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function toInterval(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Performed Intervals":
  [Procedure] P
    return P.performed.toInterval()                                       // a1 the point, a2 the period, others null

define "Performed In March":
  [Procedure] P
    where P.performed.toInterval() overlaps Interval[@2026-03-01T00:00:00, @2026-03-31T23:59:59]
    return P.id                                                           // a2
