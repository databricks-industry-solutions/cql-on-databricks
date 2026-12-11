library DurationBetween version '1.0.0'

// Gap (LANG-INTERVAL): the whole-unit duration between two dates or date-times fails at Normalize
// (`UnknownExpr(DurationBetween)`). HL7 CQL 1.5.3 Reference, Date and Time Operators, Duration: the number of
// whole calendar periods of the unit between the two values; negative when the first is later; null when either
// is null. `duration in days of` an interval is the duration between its start and end. The larger example
// measures use it for result spacing, follow-up length, days covered and minutes to a result.

define "DaysBetweenDates": days between @2026-01-01 and @2026-03-01                                 // 59
define "DaysBetweenDateTimes": days between @2026-01-01T23:00:00.000Z and @2026-01-03T01:00:00.000Z  // 1
define "HoursBetween": hours between @2026-03-01T10:00:00.000Z and @2026-03-04T09:30:00.000Z         // 71
define "MinutesBetween": minutes between @2026-03-01T10:00:00.000Z and @2026-03-01T10:45:30.000Z     // 45
define "DaysBetweenReversed": days between @2026-03-01 and @2026-01-01                               // -59
define "DaysBetweenNull": days between @2026-01-01 and (null as Date)                                // null
define "DurationOfInterval": duration in days of Interval[@2026-01-01, @2026-01-31]                  // 30
