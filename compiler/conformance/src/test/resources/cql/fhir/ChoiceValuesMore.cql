library ChoiceValuesMore version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// 1. A dateTime read out of a choice, converted with FHIRHelpers' ToDateTime (LANG-CHOICE-MODEL).
define "Effective DateTime Before End":
  exists ([Observation] O where FHIRHelpers.ToDateTime(O.effective as FHIR.dateTime) before end of "Measurement Period")

// 2. The end of a Period read out of a choice (LANG-CHOICE-MODEL, LANG-INTERVAL).
define "Effective Period End Before End":
  exists ([Observation] O where end of (O.effective as FHIR.Period) before end of "Measurement Period")

// 3. The low and high of a Range read out of a choice, each converted to a Quantity (LANG-CHOICE-MODEL, LANG-QUANTITY).
// FHIRHelpers' ToQuantity gives the calendar unit `year` for the FHIR unit 'a', so the bounds are compared in years.
define "Onset Range Low Under 31":
  exists ([Condition] C where FHIRHelpers.ToQuantity((C.onset as FHIR.Range).low) < 31 year)

define "Onset Range High Over 34":
  exists ([Condition] C where FHIRHelpers.ToQuantity((C.onset as FHIR.Range).high) > 34 year)

// 4. The start and the end of a Period read out of a Procedure's choice (LANG-CHOICE-MODEL, LANG-INTERVAL).
define "Performed Period Starts In Period":
  exists ([Procedure] P where start of (P.performed as FHIR.Period) during "Measurement Period")

define "Performed Period Ends In Period":
  exists ([Procedure] P where end of (P.performed as FHIR.Period) during "Measurement Period")

// 5. A FHIR choice passed to a function over a choice of fewer members: the dateTime and the Period, and no Age.
define function "Is Span"(value Choice<DateTime, Interval<DateTime>>):
  value is Interval<DateTime>

define "Performed Is Span":
  exists ([Procedure] P where "Is Span"(P.performed))

// 6. A choice read inside a fluent function, its Period's end, called on the resource.
define fluent function PerformedEnd(p Procedure):
  end of (p.performed as FHIR.Period)

define "Performed End Fluent":
  exists ([Procedure] P where P.PerformedEnd() before end of "Measurement Period")

// 7. A null choice: a Condition with no onset at all.
define "Onset Missing":
  exists ([Condition] C where C.onset is null)

// 8. `is` a FHIR Age, over a Procedure's and a Condition's choice (LANG-CHOICE-MODEL).
define "Performed Is Age":
  exists ([Procedure] P where P.performed is FHIR.Age)

define "Onset Is Age":
  exists ([Condition] C where C.onset is FHIR.Age)

// 9. A conditional over a Procedure's choice, its branches a Period, a Range, an Age and a dateTime, whose result is a
// choice built per branch and tested for null (LANG-CHOICE-MODEL). Its `low` is not compared with CQF: CQF gives a
// dateTime member a non-null low and a Period member a null one, and a DateTime has no bound at all (see the planner spec).
define "Performed Case Is Known":
  exists ([Procedure] P where
    (case when P.performed is FHIR.Period then P.performed as FHIR.Period
          when P.performed is FHIR.Range then P.performed as FHIR.Range
          when P.performed is FHIR.Age then P.performed as FHIR.Age
          else P.performed as FHIR.dateTime end) is not null)
