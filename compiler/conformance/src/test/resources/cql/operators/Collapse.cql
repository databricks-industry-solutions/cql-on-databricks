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
