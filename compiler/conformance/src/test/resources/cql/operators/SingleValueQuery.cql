library SingleValueQuery version '1.0.0'

// A query over a single value is that one value of its return's type, not a list (LANG-QUERY). HL7 CQL 1.5.3 Author's
// Guide, Queries: a query whose source is a single value returns a single value. Here the source is an outer query's
// alias, through a fluent function, and the interval it returns is tested with `contains`.

define fluent function around(N Integer):
  N X
    let Low: X - 1
    return Interval[Low, X + 1]

define "AroundContainsFour":
  ({ 1, 5 }) V
    return V.around() contains 4                                                    // {false, true}
define "AroundStart":
  ({ 1, 5 }) V
    return start of V.around()                                                      // {0, 4}
