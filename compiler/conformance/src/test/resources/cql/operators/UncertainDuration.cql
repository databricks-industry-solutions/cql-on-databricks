library UncertainDuration version '1.0.0'

// Durations, differences and ages over imprecise values (LANG-INTERVAL-UNCERTAINTY). HL7 CQL 1.5.3 Reference, Date
// and Time Operators, Duration and Difference, and Clinical Operators, CalculateAgeAt. Operands at least as precise as
// the unit give one value, a missing component read as its first value. An operand less precise than the unit makes
// the result an uncertainty interval, and a comparison with it is true or false only when every value in it agrees.

// ---- Operands at least as precise as the unit: one value ----
define "YearsYearOnly": years between @1980 and @2024-06-01                                  // 44
define "YearsYearOnlyAtLeast44": years between @1980 and @2024-06-01 >= 44                    // true
define "YearsSecondYearOnly": years between @1980-07-15 and @2024                             // 43
define "AgeYearOnly": CalculateAgeInYearsAt(@1980, @2024-06-01)                               // 44
define "AgeAsOfYearOnly": CalculateAgeInYearsAt(@1980-07-15, @2024)                           // 43
define "AgeFullDate": CalculateAgeInYearsAt(@1980-07-01, @2024-06-01)                         // 43
define "DaysPrecise": days between @2024-01-01 and @2024-03-01                                // 60
define "HoursPrecise": hours between @2024-01-01T23:00:00.000 and @2024-01-02T01:00:00.000    // 2
define "DurationInDaysSameSpan": days between @2024-01-01T23:00:00.000 and @2024-01-02T01:00:00.000
                                                                                              // 0
define "DifferenceInMonths": difference in months between @2024-01-31 and @2024-02-01        // 1
define "DifferenceInDays": difference in days between @2024-01-01T23:00:00.000 and @2024-01-02T01:00:00.000
                                                                                              // 1
define "DifferenceInYearsYearOnly": difference in years between @1980 and @2024-06-01         // 44

// ---- Months from a year-only value: 522 to 533 ----
define "MonthsAtLeast520": months between @1980 and @2024-06-01 >= 520                        // true
define "MonthsAtLeast530": months between @1980 and @2024-06-01 >= 530                        // null
define "MonthsOver533": months between @1980 and @2024-06-01 > 533                            // false
define "MonthsUnder540": months between @1980 and @2024-06-01 < 540                           // true
define "MonthsExactly525": months between @1980 and @2024-06-01 = 525                         // null
define "MonthsNot500": months between @1980 and @2024-06-01 != 500                            // true
define "MonthsInRange": months between @1980 and @2024-06-01 in Interval[500, 540]            // true
define "MonthsInUpperRange": months between @1980 and @2024-06-01 in Interval[530, 540]       // null
define "MonthsInLowRange": months between @1980 and @2024-06-01 in Interval[100, 200]         // false
define "MonthsReturned": months between @1980 and @2024-06-01                                 // [522, 533]; null here

// ---- Days from a month-only value: 44 to 74 ----
define "DaysAtLeast40": days between @2024-01 and @2024-03-15 >= 40                           // true
define "DaysAtLeast60": days between @2024-01 and @2024-03-15 >= 60                           // null
define "DaysUnder40": days between @2024-01 and @2024-03-15 < 40                              // false

// ---- Hours from a date-only value: 11 to 34 ----
define "HoursAtLeast10": hours between @2024-01-01 and @2024-01-02T10:00:00.000 >= 10         // true
define "HoursAtLeast20": hours between @2024-01-01 and @2024-01-02T10:00:00.000 >= 20         // null

// ---- Differences in months from a year-only value: 522 to 533 ----
define "DifferenceInMonthsAtLeast520": difference in months between @1980 and @2024-06-01 >= 520
                                                                                              // true
define "DifferenceInMonthsAtLeast530": difference in months between @1980 and @2024-06-01 >= 530
                                                                                              // null

// ---- Values computed at run time, and a null operand ----
define "RuntimeMonthsAtLeast530": months between First({ @1980 }) and First({ @2024-06-01 }) >= 530
                                                                                              // null
define "RuntimeMonthsAtLeast520": months between First({ @1980 }) and First({ @2024-06-01 }) >= 520
                                                                                              // true
define "RuntimeYearsYearOnly": years between First({ @1980 }) and First({ @2024-06-01 })      // 44
define "NullOperand": months between (null as Date) and @2024-06-01 >= 1                      // null
