library DateTimeEvaluationOffset version '1.0.0'

// LANG-EVALUATION-OFFSET: the harness runs this library at the evaluation offset +05:30 on both sides. HL7 CQL 1.5.3
// Reference, Types, DateTime: a date-time with no offset takes the offset of the evaluation request. Each cell below
// gives another answer at +00:00.

// A value with no offset is at +05:30, so it is the instant 5 hours 30 minutes earlier in UTC.
define "No Offset Equals Its Instant": @2024-03-01T10:00:00.000 = @2024-03-01T04:30:00.000Z
define "No Offset Before": @2024-03-01T10:00:00.000 before @2024-03-01T05:00:00.000Z
define "Minutes Between No Offset And UTC": minutes between @2024-03-01T10:00:00.000 and @2024-03-01T10:00:00.000Z
define "Parsed No Offset Equal": ToDateTime('2024-03-01T10:00:00.000') = @2024-03-01T04:30:00.000Z

// A value with an offset compares in the evaluation offset: 20:00 UTC is 01:30 the next day at +05:30.
define "Day Value Before Fine": @2024-03-01T < @2024-03-01T20:00:00.000Z
define "Day Value Equal Fine": @2024-03-02T = @2024-03-01T20:00:00.000Z

// A result reads each date-time in the evaluation offset.
define "Returned No Offset": @2024-03-01T10:00:00.000
define "Returned With Offset": @2024-03-01T20:00:00.000Z
define "Returned Interval": Interval[@2024-03-01T10:00:00.000, @2024-03-01T20:00:00.000Z]
