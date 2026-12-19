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

define "Onset Interval Known":
  exists ([Condition] C where "Onset Interval"(C.onset) is not null)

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

define "Onset Any Interval Known":
  exists ([Condition] C where "Any Interval"(C.onset) is not null)
