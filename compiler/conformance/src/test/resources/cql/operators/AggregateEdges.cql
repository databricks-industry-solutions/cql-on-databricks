library AggregateEdges version '1.0.0'

// LANG-AGGREGATE-FUNCTIONS: aggregates whose answer depends on the order of the values. Expected values are in the
// comments.

// HL7 CQL 1.5.3 Reference, Aggregate Functions, Min and Max: @2012 against @2012-05-01 is uncertain, so the reference's
// fold keeps its running value, the first element.
define "MaxMixedPrecisionUncertain": Max({ @2012, @2012-05-01 })                    // @2012
define "MinMixedPrecisionUncertain": Min({ @2012-05-01, @2012 })                    // @2012-05-01
define "MaxMixedPrecisionUncertainReversed": Max({ @2012-05-01, @2012 })
define "MinMixedPrecisionUncertainReversed": Min({ @2012, @2012-05-01 })

// The CumulativeMedicationDuration shape, `Max({ end of Last(R) + 1 day, start of X })`: where a supply period starts,
// the later of the day after the previous supply ends and its own start. Of one precision it is the later value.
define "RollingStart": Max({ end of Last({ Interval[@2024-01-01, @2024-01-10], Interval[@2024-01-05, @2024-01-20] }) + 1 day,
  start of Interval[@2024-01-15, @2024-02-01] })                                    // @2024-01-21
define "RollingStartLater": Max({ end of Last({ Interval[@2024-01-01, @2024-01-10] }) + 1 day,
  start of Interval[@2024-02-01, @2024-03-01] })                                    // @2024-02-01
// A start of month precision in the month of the day after: uncertain, so the running value, the first.
define "RollingStartUncertain": Max({ end of Last({ Interval[@2024-01-01, @2024-01-20] }) + 1 day,
  start of Interval[@2024-01, @2024-03] })                                          // @2024-01-21
// A start of day precision on the day after a minute: uncertain, so the first.
define "RollingStartDateTimeUncertain": Max({ end of Last({ Interval[@2024-01-01T08:00, @2024-01-10T08:00] }) + 1 day,
  start of Interval[@2024-01-11T, @2024-01-12T] })                                  // @2024-01-11T08:00
