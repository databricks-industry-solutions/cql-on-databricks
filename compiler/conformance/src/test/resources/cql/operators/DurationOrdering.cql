library DurationOrdering version '1.0.0'

// Ordering of quantities in time-valued units of one magnitude (LANG-QUANTITY): the CQL Reference, Comparing
// Quantities with Time-Valued Units, compares `day`, `days` and `'d'` by count, and `year` and `years` by count.
// An ordering across magnitudes (`1 day < 25 hours`) is not here: the CQF reference gives null for it.

define "DayLessDays": 1 day < 2 days
define "DaysGreaterD": 3 days > 2 'd'
define "DaysAtLeastD": 2 days >= 2 'd'
define "YearsLess": 1 year < 2 years
define "MonthsAtMostMonth": 2 months <= 1 month
