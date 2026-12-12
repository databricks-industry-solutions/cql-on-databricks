library IntervalNullBound version '1.0.0'

// `start of`, `end of` and point comparisons on an interval with a null bound (LANG-INTERVAL). HL7 CQL 1.5.3 Reference,
// Interval Operators, Start and End: a closed null low is the point type's minimum value, a closed null high its
// maximum; an open null bound is unknown; a null interval gives null. The compiler returns a closed null bound as null
// (compiler/docs/known-limitations.md), and a comparison reads it as unbounded, so it decides as the reference does.

define "StartOfOpenEndedDates": start of Interval[null as Date, @2026-12-31]                      // @0001-01-01
define "EndOfOpenEndedIntegers": end of Interval[1, null as Integer]                            // maximum Integer
define "DaysFromUnboundedStart": days between start of Interval[null as Date, @2026-01-10] and @2026-01-10
define "StartOfNullInterval": start of (null as Interval<Date>)                                 // null
define "StartOfBoundedDates": start of Interval[@2026-01-01, @2026-12-31]                       // @2026-01-01
define "StartOfOpenNullLow": start of Interval(null as Date, @2026-12-31]                       // null
define "EndOfOpenEndedAfter": end of Interval[@2026-01-01, null as Date] after @2026-06-01      // true
define "EndOfOpenEndedGreater": end of Interval[@2026-01-01, null as Date] > @2026-06-01       // true
define "StartOfOpenEndedLess": start of Interval[null as Date, @2026-12-31] < @2026-06-01      // true
define "EndOfOpenEndedIntegerGreater": end of Interval[1, null as Integer] > 5                  // true
define "EndOfNullIntervalGreater": end of (null as Interval<Date>) > @2026-06-01                // null
