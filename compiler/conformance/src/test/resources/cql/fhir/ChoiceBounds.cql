library ChoiceBounds version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

// 1. A bound read off a choice-typed interval, cast to Quantity.
define function "Lower Bound"(value Choice<Interval<DateTime>, Interval<Quantity>>):
  if value is Interval<Quantity> then value.low as Quantity else null

define "Onset Lower Bound Known":
  exists ([Condition] C where "Lower Bound"(C.onset) is not null)

// The high bound, cast to Quantity.
define function "Upper Bound"(value Choice<Interval<DateTime>, Interval<Quantity>>):
  if value is Interval<Quantity> then value.high as Quantity else null

define "Onset Upper Bound Known":
  exists ([Condition] C where "Upper Bound"(C.onset) is not null)

// 2. An interval rebuilt from the bounds of a choice-typed interval.
define function "Rebuilt"(value Choice<Interval<DateTime>, Interval<Quantity>>):
  Interval[value.low, value.high]

define "Onset Rebuilt Known":
  exists ([Condition] C where "Rebuilt"(C.onset) is not null)

// For contrast: the same bound cast to DateTime compiles today.
define function "Starts Before"(value Choice<Interval<DateTime>, Interval<Quantity>>, cutoff DateTime):
  (value.low as DateTime) before cutoff

define "Onset Starts Before End":
  exists ([Condition] C where "Starts Before"(C.onset, end of "Measurement Period"))
