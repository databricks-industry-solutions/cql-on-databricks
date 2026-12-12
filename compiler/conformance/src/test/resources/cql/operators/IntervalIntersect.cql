library IntervalIntersect version '1.0.0'

// The intersection of two intervals (LANG-INTERVAL). HL7 CQL 1.5.3 Reference, Interval Operators, Intersect: the
// interval where both arguments overlap; null when they do not overlap or either is null. A closed null bound is
// unbounded.

define "IntersectOverlapping": Interval[1, 10] intersect Interval[5, 20]                            // [5, 10]
define "IntersectContained": Interval[1, 10] intersect Interval[3, 4]                               // [3, 4]
define "IntersectApart": Interval[1, 3] intersect Interval[5, 20]                                   // null
define "IntersectMeetingPoint": Interval[1, 5] intersect Interval[5, 9]                             // [5, 5]
define "IntersectDates": Interval[@2026-01-01, @2026-03-31] intersect Interval[@2026-03-01, @2026-12-31]
                                                                                                    // [@2026-03-01, @2026-03-31]
define "IntersectNull": Interval[1, 10] intersect (null as Interval<Integer>)                       // null
