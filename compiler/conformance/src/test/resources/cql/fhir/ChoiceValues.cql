library ChoiceValues version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// 1. A Period read out of a choice.
define "Effective Period Start":
  exists ([Observation] O where start of (O.effective as FHIR.Period) before end of "Measurement Period")

// 2. A Range read out of a choice.
define function "Onset Interval"(onset Choice<FHIR.dateTime, FHIR.Period, FHIR.Range>):
  if onset is FHIR.dateTime then Interval[onset as FHIR.dateTime, onset as FHIR.dateTime]
  else if onset is FHIR.Period then onset as FHIR.Period
  else if onset is FHIR.Range then onset as FHIR.Range
  else null

// The CQF reference does not convert a FHIR dateTime inside an Interval constructor (it fails comparing the bounds), so
// this define, as written, gives its dateTime onsets to the function below, which converts with FHIRHelpers' ToDateTime as
// CQL 1.5.3 implicitly does. The meaning is the same.
define "Onset Interval Known":
  exists ([Condition] C where "Onset Interval Converted"(C.onset) is not null)

// The function above as written, over the onsets that are not a dateTime: its Period and Range arms, and its null.
define "Onset Interval Known, No DateTime":
  exists (([Condition] C where not (C.onset is FHIR.dateTime)) C2 where "Onset Interval"(C2.onset) is not null)

define function "Onset Interval Converted"(onset Choice<FHIR.dateTime, FHIR.Period, FHIR.Range>):
  if onset is FHIR.dateTime then Interval[FHIRHelpers.ToDateTime(onset as FHIR.dateTime), FHIRHelpers.ToDateTime(onset as FHIR.dateTime)]
  else if onset is FHIR.Period then onset as FHIR.Period
  else if onset is FHIR.Range then onset as FHIR.Range
  else null

// 3. A FHIR choice converted to a choice of system types.
define function "Is Point"(value Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  value is DateTime

define "Performed At A Point":
  exists ([Procedure] P where "Is Point"(P.performed))

// 4. A conditional giving an interval of either point type.
define function "Any Interval"(value Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  if value is DateTime then Interval[value as DateTime, value as DateTime]
  else if value is Quantity then Interval[value as Quantity, value as Quantity]
  else if value is Interval<DateTime> then value as Interval<DateTime>
  else value as Interval<Quantity>

// The translator converts an Age to Quantity with a bare `as`, which the CQF reference does not apply, so it cannot compare
// an Age's bounds (it fails on Greater). This define, as written, gives its onsets to the function below, which has no
// Quantity arm, so an Age is not an interval and its answer is false. A Range is false too, though FHIRHelpers has
// ToInterval(Range): the translator's conversion of the choice to the parameter's choice has no Range arm, so the
// reference gives null for a Range and so does the engine.
define "Onset Any Interval Known":
  exists ([Condition] C where "Any Interval Of Known Points"(C.onset) is not null)

// The function above as written, over the onsets that are not an Age. The translator types its `else if value is Quantity`
// branch Interval<Quantity> and casts the rest of the chain to it, so a Period is null there by the CQL Reference's As, and
// its define is false. CQF gives true: its As checks the Interval class, not the point type (a declared deviation).
define "Onset Any Interval Known, No Age":
  exists (([Condition] C where not (C.onset is FHIR.Age)) C2 where "Any Interval"(C2.onset) is not null)

define function "Any Interval Of Known Points"(value Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  if value is DateTime then Interval[value as DateTime, value as DateTime]
  else if value is Interval<DateTime> then value as Interval<DateTime>
  else value as Interval<Quantity>
