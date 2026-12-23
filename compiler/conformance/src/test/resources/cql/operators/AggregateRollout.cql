library AggregateRollout version '1.0.0'

// An aggregate clause that is no running sum (LANG-QUERY-AGGREGATE). HL7 CQL 1.5.3 Reference, Query Evaluation,
// Aggregate: the accumulator starts at the starting value (null when none is given), and the clause is evaluated for
// each element in order, with the element's alias and the accumulator in scope. An empty or null list gives the
// starting value.

// CumulativeMedicationDuration 6.0.000 rolloutIntervals: each interval starts the day after the last one ends, or at
// its own start when that is later, and keeps its length. The accumulator is a list, and the step reads Last(R).
define function Rollout(intervals List<Interval<Date>>):
  intervals I aggregate all R starting (null as List<Interval<Date>>): R
    union ({ I X
        let S: Max({ end of Last(R) + 1 day, start of X }),
        E: S + Quantity(Coalesce(duration in days of X, 0), 'day')
        return Interval[S, E] })

define function Quantity(value Decimal, unit String):
  if value is not null then System.Quantity { value: value, unit: unit } else null

// A gap keeps each interval as it is.
define "Gaps":
  Rollout({ Interval[@2026-01-01, @2026-01-10], Interval[@2026-02-01, @2026-02-05] })
// Overlapping intervals are laid end to end.
define "Overlaps":
  Rollout({ Interval[@2026-01-01, @2026-01-10], Interval[@2026-01-05, @2026-01-07], Interval[@2026-01-08, @2026-01-20] })
// An open null end has no duration, which the Coalesce makes 0 days.
define "NullDuration":
  Rollout({ Interval[@2026-01-01, @2026-01-10], Interval[@2026-01-03, null) })
// A null interval is a null element of the union, so the next interval starts at its own start.
define "NullElement":
  Rollout({ Interval[@2026-01-01, @2026-01-10], null, Interval[@2026-01-05, @2026-01-07] })
// A second null is the same element as the first, so the union keeps the list, and Last(R) is the interval before it.
define "SecondNull":
  Rollout({ null, Interval[@2026-01-01, @2026-01-10], null, Interval[@2026-01-05, @2026-01-07] })
// A value equal to an earlier one is not added again, so Last(R) stays the null before it.
define "RepeatedValue":
  Rollout({ Interval[@2026-01-01, @2026-01-10], null, Interval[@2026-01-01, @2026-01-10], Interval[@2026-01-02, @2026-01-03] })
// An open null start is unknown: Max skips it, so the interval starts the day after the one before, and its unknown
// duration is 0 days.
define "NullStart":
  Rollout({ Interval[@2026-01-01, @2026-01-10], Interval(null, @2026-01-05] })
// An empty list and a null list give the starting value, null. The empty list is a query that keeps no element: the
// IR typer types the elements of an empty list literal as Any.
define "NoIntervals": ({ Interval[@2026-01-01, @2026-01-10] }) N where N starts after @2026-02-01
define "Empty": Rollout("NoIntervals")
define "NullList": Rollout(null as List<Interval<Date>>)
define "EmptyIsNull": Rollout("NoIntervals") is null
define "OneIsNull": Rollout({ Interval[@2026-01-01, @2026-01-10] }) is null
// The rolled-out days, as CumulativeMedicationDuration's cumulativeDuration counts them.
define "OverlapDays":
  Sum((collapse "Overlaps" per day) X return all (difference in days between start of X and end of X) + 1)

// A fold to one value that is no running sum.
define "Doubled": ({ 1, 2, 3 }) X aggregate R starting 1: R * 2 + X
define "NoStart": ({ 2, 3 }) X aggregate R: Coalesce(R, 10) - X
define "NullStep": ({ 1, 2 }) X aggregate R starting 0: if X = 2 then null else R + X
define "NoRows": (List<Integer>{}) X aggregate R starting 5: R * X
define "DistinctFold": ({ 1, 1, 2 }) X aggregate distinct R starting 0: R * 10 + X
define "LatestDate":
  ({ @2026-03-01, @2026-01-15, @2026-02-01 }) D aggregate R starting (@2026-01-01): if D > R then D else R
// A step that reads another define.
define "Base": 10
define "ScaledByDefine": ({ 1, 2 }) X aggregate R starting 0: R * "Base" + X
