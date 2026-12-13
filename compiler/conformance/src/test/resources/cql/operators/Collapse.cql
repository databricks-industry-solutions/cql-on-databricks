library Collapse version '1.0.0'

// `collapse` (LANG-INTERVAL). HL7 CQL 1.5.3 Reference, Interval Operators, Collapse: merges the intervals of a list
// that overlap or meet into one, in order of their starts; null elements are dropped. A null bound of a closed
// interval is the point type's minimum or maximum value, which the Java CQF reference returns in its place. The
// compiler returns the null bound (compiler/docs/known-limitations.md).

define "CollapseOverlapping": collapse { Interval[1, 5], Interval[3, 8], Interval[10, 12] }          // {[1, 8], [10, 12]}
define "CollapseMeeting": collapse { Interval[@2026-01-01, @2026-01-10], Interval[@2026-01-11, @2026-01-20] }
                                                                                                    // {[@2026-01-01, @2026-01-20]}
define "CollapseUnordered": collapse { Interval[10, 12], Interval[1, 3] }                            // {[1, 3], [10, 12]}
define "CollapseWithNull": collapse { Interval[1, 3], null }                                         // {[1, 3]}
define "CollapseEmpty": collapse List<Interval<Integer>>{}                                           // {}
define "CollapseNullList": collapse (null as List<Interval<Integer>>)                                // null
define "CollapseUnboundedHigh": collapse { Interval[1, null], Interval[5, 8] }                        // {[1, maximum Integer]}
define "CollapseUnboundedLow": collapse { Interval[null, 3], Interval[2, 5], Interval[9, 10] }      // {[minimum Integer, 5], [9, 10]}
define "CollapseContained": collapse { Interval[1, 10], Interval[2, 3] }                             // {[1, 10]}

// `per` (LANG-INTERVAL): the next start and the last merged end are cut to the `per` unit, and they join when the
// start is on or before the end plus the quantity. A merged interval keeps its own bounds. Only a DateTime list
// `per 1 <unit>` and a Date list `per 1 day` lower; every other `per` is refused (compiler/docs/known-limitations.md).
define "CollapsePerYearDateTime":
  collapse { Interval[@2024-03-01T08:00, @2024-06-01T08:00], Interval[@2025-11-01T08:00, @2025-12-01T08:00],
    Interval[@2027-01-01T08:00, @2027-02-01T08:00] } per 1 year                    // first two join, the third does not
define "CollapsePerMonthDateTime":
  collapse { Interval[@2026-01-05T08:00, @2026-01-20T08:00], Interval[@2026-02-28T08:00, @2026-03-01T08:00],
    Interval[@2026-05-01T08:00, @2026-05-02T08:00] } per 1 month                   // first two join, the third does not
define "CollapsePerDayDateTime":
  collapse { Interval[@2026-01-01T08:00, @2026-01-01T09:00], Interval[@2026-01-02T10:00, @2026-01-02T11:00],
    Interval[@2026-01-04T10:00, @2026-01-04T11:00] } per 1 day                     // first two join, the third does not
define "CollapsePerDaysDateTime":
  collapse { Interval[@2026-01-01T08:00, @2026-01-01T09:00], Interval[@2026-01-02T23:59, @2026-01-03T01:00] }
    per 1 days                                                                     // join
define "CollapsePerHourDateTime":
  collapse { Interval[@2026-01-01T08:00, @2026-01-01T09:00], Interval[@2026-01-01T10:30, @2026-01-01T11:00],
    Interval[@2026-01-01T13:00, @2026-01-01T14:00] } per 1 hour                    // first two join, the third does not
define "CollapsePerMinuteDateTime":
  collapse { Interval[@2026-01-01T08:00:00, @2026-01-01T08:10:20], Interval[@2026-01-01T08:11:59, @2026-01-01T08:20:00],
    Interval[@2026-01-01T08:22:00, @2026-01-01T08:30:00] } per 1 minute            // first two join, the third does not
define "CollapsePerSecondDateTime":
  collapse { Interval[@2026-01-01T08:00:00.000, @2026-01-01T08:00:10.200], Interval[@2026-01-01T08:00:11.900, @2026-01-01T08:00:20.000],
    Interval[@2026-01-01T08:00:22.000, @2026-01-01T08:00:30.000] } per 1 second    // first two join, the third does not
define "CollapsePerDayDate":
  collapse { Interval[@2026-01-01, @2026-01-02], Interval[@2026-01-03, @2026-01-05], Interval[@2026-01-07, @2026-01-08] }
    per 1 day                                                                      // first two join, the third does not
