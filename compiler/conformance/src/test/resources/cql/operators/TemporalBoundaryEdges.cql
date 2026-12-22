library TemporalBoundaryEdges version '1.0.0'

// LANG-DATETIME-COMPONENT: the boundaries and the precision of temporal values, and LANG-INTERVAL: the steps and the
// extreme values of Date, DateTime and Time. HL7 CQL 1.5.3 Reference, Date and Time Operators, LowBoundary and
// HighBoundary, Precision, and Arithmetic Operators, Predecessor and Successor. A value read from a list element is known
// only per row, and a null value is null (LANG-3VL). A null DateTime component after the given ones leaves the value at
// the precision of the given ones, as the reference reads `DateTime(2001, 1, 1, null)` (DateTimeEqTrue).

define "PrecisionRowDateTime": Precision(First({ @2014-01-05T10:30:00.000 }))
define "PrecisionRowTime": Precision(First({ @T10:30 }))
define "PrecisionNullDateTime": Precision(null as DateTime)
define "HighBoundaryRowDate": HighBoundary(First({ @2014-03 }), 8)
define "LowBoundaryRowDateTime": LowBoundary(First({ @2014-01-01T08 }), 17)
define "HighBoundaryRowTime": HighBoundary(First({ @T10:30 }), 9)
define "HighBoundaryNullDate": HighBoundary(null as Date, 8)
define "LowBoundaryNullDateTime": LowBoundary(null as DateTime, 17)
define "PredecessorRowDate": predecessor of First({ @2014-03-01 })
define "SuccessorRowTime": successor of First({ @T23:59:59.998 })
define "PredecessorNullDateTime": predecessor of (null as DateTime)
define "DateTimeNullHourEqual": DateTime(2001, 1, 1, null, null) = DateTime(2001, 1, 1, null)
define "DateTimeNullAllEqual": DateTime(null) = DateTime(null)
define "MinDateRow": First({ minimum Date, @2014 })
define "MaxTimeRow": First({ maximum Time, @T10:30 })
// A value finer than the precision is cut to it. The Reference does not state this case, so the reference decides it.
define "HighBoundaryFinerMonth": HighBoundary(@2014-01-05T10:30, 6)
define "LowBoundaryFinerMonth": LowBoundary(@2014-01-05T10:30, 6)
define "HighBoundaryFinerDay": HighBoundary(@2014-01-05T10:30, 8)
define "LowBoundaryFinerDay": LowBoundary(@2014-01-05T10:30, 8)
define "HighBoundaryFinerMinute": HighBoundary(@T10:30:15, 4)
define "LowBoundaryFinerMinute": LowBoundary(@T10:30:15, 4)
