library TemporalNamedPrecision version '1.0.0'

// A point comparison or an interval relation that names a precision compares at that precision
// (LANG-INTERVAL-PRECISION). HL7 CQL 1.5.3 Reference, Comparison Operators (Before, After, Same Or Before, Same Or
// After) and Interval Operators (Before, After, Includes, Starts, Ends, Overlaps Before, Overlaps After): with a
// precision, the comparison is performed at that precision. Each named cell differs from a full-precision cell
// in its answer, so a dropped precision fails it.

// ---- Points ----
define "OnOrBeforeDayOfSameDayLater": @2024-01-05T10:00:00.000 on or before day of @2024-01-05T08:00:00.000   // true
define "OnOrBeforeSameDayLater": @2024-01-05T10:00:00.000 on or before @2024-01-05T08:00:00.000              // false
define "BeforeDayOfSameDay": @2024-01-05T08:00:00.000 before day of @2024-01-05T10:00:00.000                 // false
define "BeforeSameDay": @2024-01-05T08:00:00.000 before @2024-01-05T10:00:00.000                             // true
define "BeforeDayOfNextDay": @2024-01-05T23:00:00.000 before day of @2024-01-06T01:00:00.000                 // true
define "SameDayOrAfterEarlierHour": @2024-01-05T08:00:00.000 same day or after @2024-01-05T10:00:00.000      // true
define "AfterDayOfSameDay": @2024-01-05T10:00:00.000 after day of @2024-01-05T08:00:00.000                   // false
define "BeforeMonthOfSameMonth": @2024-01-01T00:00:00.000 before month of @2024-01-31T00:00:00.000          // false
define "BeforeDayOfYearOnly": @2024T before day of @2024-03-05T                                              // null
define "BeforeDayOfNull": (null as DateTime) before day of @2024-01-05T                                     // null

// The same comparisons over values computed at run time, not literals.
define "RuntimeOnOrBeforeDayOf": First({ @2024-01-05T10:00:00.000 }) on or before day of First({ @2024-01-05T08:00:00.000 })
                                                                                                             // true
define "RuntimeAfterDayOf": First({ @2024-01-05T10:00:00.000 }) after day of First({ @2024-01-05T08:00:00.000 })
                                                                                                             // false

// ---- Intervals ----
define "IvBeforeDayOfSameDay":
  Interval[@2024-01-01T00:00:00.000, @2024-01-05T10:00:00.000] before day of Interval[@2024-01-05T12:00:00.000, @2024-01-09T00:00:00.000]
                                                                                                             // false
define "IvBeforeSameDay":
  Interval[@2024-01-01T00:00:00.000, @2024-01-05T10:00:00.000] before Interval[@2024-01-05T12:00:00.000, @2024-01-09T00:00:00.000]
                                                                                                             // true
define "IvStartsDayOf":
  Interval[@2024-01-01T08:00:00.000, @2024-01-03T00:00:00.000] starts day of Interval[@2024-01-01T09:00:00.000, @2024-01-10T00:00:00.000]
                                                                                                             // true
define "IvEndsDayOf":
  Interval[@2024-01-05T00:00:00.000, @2024-01-10T09:00:00.000] ends day of Interval[@2024-01-01T00:00:00.000, @2024-01-10T08:00:00.000]
                                                                                                             // true
define "IvIncludesDayOf":
  Interval[@2024-01-01T09:00:00.000, @2024-01-10T00:00:00.000] includes day of Interval[@2024-01-01T08:00:00.000, @2024-01-03T00:00:00.000]
                                                                                                             // true
define "IvEndsOnOrBeforeDayOfEnd":
  Interval[@2024-01-01T00:00:00.000, @2024-01-10T09:00:00.000] ends on or before day of end of Interval[@2024-01-01T00:00:00.000, @2024-01-10T08:00:00.000]
                                                                                                             // true
define "RuntimeIvStartsDayOf":
  First({ Interval[@2024-01-01T08:00:00.000, @2024-01-03T00:00:00.000] }) starts day of First({ Interval[@2024-01-01T09:00:00.000, @2024-01-10T00:00:00.000] })
                                                                                                             // true

// ---- Overlaps before and after ----
define "OverlapsBeforeIntegers": Interval[1, 5] overlaps before Interval[3, 8]                              // true
define "OverlapsBeforeStartsInside": Interval[3, 5] overlaps before Interval[1, 8]                          // false
define "OverlapsBeforeSameStart": Interval[1, 5] overlaps before Interval[1, 8]                             // false
define "OverlapsBeforeContains": Interval[1, 10] overlaps before Interval[3, 8]                             // true
define "OverlapsBeforeApart": Interval[1, 2] overlaps before Interval[3, 8]                                 // false
define "OverlapsBeforeNull": Interval[1, 5] overlaps before (null as Interval<Integer>)                      // null
define "OverlapsAfterIntegers": Interval[3, 10] overlaps after Interval[1, 8]                               // true
define "OverlapsAfterEndsInside": Interval[3, 5] overlaps after Interval[1, 8]                              // false
define "OverlapsAfterApart": Interval[9, 10] overlaps after Interval[1, 8]                                  // false
define "OverlapsBeforeDayOf":
  Interval[@2024-01-01T00:00:00.000, @2024-01-05T10:00:00.000] overlaps before day of Interval[@2024-01-05T12:00:00.000, @2024-01-09T00:00:00.000]
                                                                                                             // true
define "OverlapsBeforeSameDay":
  Interval[@2024-01-01T00:00:00.000, @2024-01-05T10:00:00.000] overlaps before Interval[@2024-01-05T12:00:00.000, @2024-01-09T00:00:00.000]
                                                                                                             // false
define "OverlapsAfterDayOf":
  Interval[@2024-01-05T12:00:00.000, @2024-01-09T00:00:00.000] overlaps after day of Interval[@2024-01-01T00:00:00.000, @2024-01-05T10:00:00.000]
                                                                                                             // true
