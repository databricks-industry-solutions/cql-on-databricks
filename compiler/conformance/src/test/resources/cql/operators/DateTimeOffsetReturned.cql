library DateTimeOffsetReturned version '1.0.0'

// A date-time computed from an offset-less parameter and returned by a define (LANG-DATETIME-OFFSET). HL7 CQL 1.5.3
// Reference, Types, DateTime: a date-time with no offset takes the offset of the evaluation request, so the returned
// value carries it.

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]

define "Start Minus Six Months": start of "Measurement Period" - 6 months       // @2025-07-01T00:00:00.000+00:00
define "Intake Window":
  Interval[start of "Measurement Period" - 6 months, start of "Measurement Period"]
