library FhirPeriodGivenBound version '1.0.0'

// The bounds of an interval as given and as they count (LANG-INTERVAL). FHIRHelpers `ToInterval` gives a Period with
// no end a closed null high, and one with no start an open null low. HL7 CQL 1.5.3 Reference, Interval Operators:
// `low` and `high` are the bounds as given, so a missing end is null, while `start of`, `end of` and the comparisons
// read a closed null bound as the point type's minimum or maximum, and an open null bound as unknown.
//
// DATA (`data/qicore/`): pb1 has a coverage with only a start, one with only an end, and one with no period. Each
// define selects its coverage by the bounds its period holds as given.

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Only Start": singleton from ([Coverage] C where C.period.low is not null and C.period.high is null)
define "Only End": singleton from ([Coverage] C where C.period is not null and C.period.low is null and C.period.high is not null)

define "Only Start High Is Null": "Only Start".period.high is null
define "Only Start Low Is Null": "Only Start".period.low is null
define "Only End Low Is Null": "Only End".period.low is null
define "Only End High Is Null": "Only End".period.high is null
define "Only Start End": end of "Only Start".period
define "Only Start Overlaps 2026": "Only Start".period overlaps Interval[@2026-01-01T00:00:00.000Z, @2026-12-31T00:00:00.000Z]
define "Only Start Overlaps 2025": "Only Start".period overlaps Interval[@2025-01-01T00:00:00.000Z, @2025-12-31T00:00:00.000Z]
define "Day During Only Start": Interval[@2030-06-01T00:00:00.000Z, @2030-06-02T00:00:00.000Z] during "Only Start".period
define "Only End Overlaps 2025": "Only End".period overlaps Interval[@2025-01-01T00:00:00.000Z, @2025-12-31T00:00:00.000Z]
define "Day During Only End": Interval[@2026-01-01T00:00:00.000Z, @2026-01-02T00:00:00.000Z] during "Only End".period

// An interval with both bounds null, for pb1 only. The CQL Reference makes its closed null bounds the minimum and the
// maximum, so it is unbounded and contains every point. CQF 4.8.0 has no interval (Corpus lists the deviations).
define "Both Null": if "Only Start" is null then null else Interval[null as DateTime, null as DateTime]
define "Both Null Low Is Null": if "Only Start" is null then null else Interval[null as DateTime, null as DateTime].low is null
define "Both Null High Is Null": if "Only Start" is null then null else Interval[null as DateTime, null as DateTime].high is null
define "Both Null Start": if "Only Start" is null then null else start of Interval[null as DateTime, null as DateTime]
define "Both Null End": if "Only Start" is null then null else end of Interval[null as DateTime, null as DateTime]
define "Both Null Contains": if "Only Start" is null then null else Interval[null as DateTime, null as DateTime] contains @2026-01-01T00:00:00.000Z

define "Only Start Period": "Only Start".period
define "Stored End": end of "Only Start Period"
