library IntervalContainsPoint version '1.0.0'

// Gap (LANG-INTERVAL): an interval that contains or includes a point fails at Normalize (`UnknownExpr(Contains)`).
// HL7 CQL 1.5.3 Reference, Interval Operators, Contains: true when the point is in the interval, honoring open
// ends; null when the point is null. `includes` with a point operand is the same operator. The larger example
// measures use it to ask whether a medication supply covered a given day.

define "ContainsPoint": Interval[1, 10] contains 5                                                  // true
define "ContainsClosedEnd": Interval[1, 10] contains 10                                             // true
define "ContainsOpenEnd": Interval[1, 10) contains 10                                               // false
define "IncludesDate": Interval[@2026-01-01, @2026-01-31] includes @2026-01-15                      // true
define "ContainsNullPoint": Interval[1, 10] contains (null as Integer)                              // null
