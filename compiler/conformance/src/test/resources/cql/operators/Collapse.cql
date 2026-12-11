library Collapse version '1.0.0'

// Gap (LANG-INTERVAL): `collapse` fails at Normalize (`UnknownExpr(Collapse)`). HL7 CQL 1.5.3 Reference, Interval
// Operators, Collapse: merges the intervals of a list that overlap or meet into one, in order of their starts;
// null elements are dropped. The larger example measures use it to count medication days covered once.

define "CollapseOverlapping": collapse { Interval[1, 5], Interval[3, 8], Interval[10, 12] }          // {[1, 8], [10, 12]}
define "CollapseMeeting": collapse { Interval[@2026-01-01, @2026-01-10], Interval[@2026-01-11, @2026-01-20] }
                                                                                                    // {[@2026-01-01, @2026-01-20]}
define "CollapseUnordered": collapse { Interval[10, 12], Interval[1, 3] }                            // {[1, 3], [10, 12]}
define "CollapseWithNull": collapse { Interval[1, 3], null }                                         // {[1, 3]}
define "CollapseEmpty": collapse List<Interval<Integer>>{}                                           // {}
