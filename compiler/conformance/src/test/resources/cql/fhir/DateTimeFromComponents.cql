library DateTimeFromComponents version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

define "Start Of Year":
  DateTime(year from start of "Measurement Period", 1, 1, 0, 0, 0, 0, 0)

define "Born Before Start Of Year":
  exists ([Patient] P where FHIRHelpers.ToDate(P.birthDate) < date from "Start Of Year")

define "Two Years Before":
  DateTime((year from start of "Measurement Period") - 2, 1, 1, 0, 0, 0, 0, 0)

define "Encounter Since Two Years Before":
  exists ([Encounter] E where start of E.period after "Two Years Before")

// More components read per row: a month from the period, a Date, a component of each patient's birth date, a null
// computed component (a null year is null; a null month leaves the year), and every component with an offset.
define "Mid Month Of Period Start":
  DateTime(year from start of "Measurement Period", month from start of "Measurement Period", 15)

define "Date From Components":
  Date(year from start of "Measurement Period", 6, 30)

define "Birth Year Start":
  First([Patient] P return Date(year from FHIRHelpers.ToDate(P.birthDate), 1, 1))

define "Null Year":
  DateTime(year from (null as DateTime), 1, 1)

define "Null Month":
  DateTime(year from start of "Measurement Period", month from (null as DateTime))

define "Year After, Last Instant":
  DateTime((year from start of "Measurement Period") + 1, 12, 31, 23, 59, 59, 999, 0)

define "Last Instant After Period End":
  "Year After, Last Instant" after end of "Measurement Period"
