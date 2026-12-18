library QuantityEquivalence version '1.0.0'

// Equivalence and comparison of quantities (LANG-QUANTITY, LANG-EQUIV). Equivalence compares the values in a common
// unit and is never null. Time-valued units follow the CQL Reference, Comparing Quantities with Time-Valued Units:
// units of one magnitude (`day`, `days`, `'d'`) are equal by count, and a calendar year and the UCUM `'a'` do not
// compare under `=`. A unit read from a list element is known only per row. Orderings are in DurationOrdering.
// Comparisons across duration magnitudes (`1 day = 24 hours`, `1 year ~ 365 days`) are in the operator suite, where
// the spec's declared output decides and the CQF reference, which does not convert across magnitudes, is a listed
// divergence.

define "EquivSameUnit": 1.5 'g' ~ 1.5 'g'
define "EquivAcrossUnits": 1 'kg' ~ 1000 'g'
define "EquivDifferentValues": 1 'g' ~ 2 'g'
define "EquivSmallDifference": 1.001 'g' ~ 1.002 'g'
define "EquivFinerUnit": 1 'mg' ~ 0.002 'g'
define "EquivNullLeft": (null as Quantity) ~ 1 'g'
define "EquivBothNull": (null as Quantity) ~ (null as Quantity)
define "EquivRowUnit": First({ 1 'kg', 1 'g' }) ~ 1000 'g'
define "EquivRowUnitOtherDimension": First({ 1 'm', 1 'g' }) ~ 1 'g'
define "EquivRowUnitNull": First({ null as Quantity, 1 'g' }) ~ 1 'g'
define "DayEqualD": 2 days = 2 'd'
define "YearEqualDaysNull": 1 year = 365 days
define "MonthNotEqualDaysNull": 1 month != 30 days
define "YearEquivMonthsNot": 1 year ~ 13 months
