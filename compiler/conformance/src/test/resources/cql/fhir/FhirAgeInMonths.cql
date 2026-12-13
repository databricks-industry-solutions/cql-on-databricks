library FhirAgeInMonths version '1.0.0'

// LANG-INTERVAL-UNCERTAINTY: an age in months, weeks, days and hours. HL7 CQL 1.5.3 Reference, Clinical Operators,
// CalculateAgeAt: the age is the duration between the birth date and the date given, at the named precision. A
// birth date less precise than the unit gives an uncertainty interval, and a comparison with it is null unless
// every value agrees.
//
// DATA (`data/qicore-constructs/Patient.ndjson`), as of 2026-01-01:
//   am1 (2025-10-01): 3 months   am2 (2025-10-02): 2 months   am3 (2025): 1 to 12   am4 (2025-10): 3
//   At Least Three Months:  am1 true   am2 false   am3 null   am4 true
//   Months At Start:        am1 3      am2 2      am3 null here, the uncertainty interval in the reference   am4 3
//   At Least 2200 Hours:    am1 null (a birth date has no time, so hours are a range)   am2 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define "At Least Three Months":
  AgeInMonthsAt(date from start of "Measurement Period") >= 3

define "Under Thirteen Weeks":
  AgeInWeeksAt(date from start of "Measurement Period") < 13

define "At Least Ninety Days":
  AgeInDaysAt(date from start of "Measurement Period") >= 90

define "At Least 2200 Hours":
  AgeInHoursAt(start of "Measurement Period") >= 2200

define "At Least 132000 Minutes":
  AgeInMinutesAt(start of "Measurement Period") >= 132000

define "Months At Start":
  AgeInMonthsAt(date from start of "Measurement Period")
