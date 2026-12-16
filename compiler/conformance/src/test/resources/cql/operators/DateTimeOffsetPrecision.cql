library DateTimeOffsetPrecision version '1.0.0'

// EXEC-CANON-TYPE, LANG-INTERVAL: how date-times with different offsets compare at each precision, checked against
// the CQF reference before any typed representation relies on it. The reading under test (HL7 CQL 1.5.3 Reference,
// Types, DateTime, and Date and Time Operators): an offset normalizes a value only at hour precision or finer, so a
// comparison at day, month or year precision compares each value's own calendar date. Each cell below separates that
// reading from comparing in UTC. `date from` and the component extractors read the value in its own offset.

// Same instant in two offsets, compared at full precision.
define "Same Instant Equal": @2024-03-01T23:30:00.000-05:00 = @2024-03-02T04:30:00.000Z
define "Same Instant Equivalent": @2024-03-01T23:30:00.000-05:00 ~ @2024-03-02T04:30:00.000Z
define "Across Midnight Before": @2024-03-01T23:30:00.000-05:00 before @2024-03-02T01:00:00.000Z
define "Across Midnight After": @2024-03-01T23:30:00.000-05:00 after @2024-03-02T01:00:00.000Z
define "Same Hour Across Offsets": @2024-03-01T23:30:00.000-05:00 same hour as @2024-03-02T04:10:00.000Z

// At day precision, the two readings disagree on each of these.
// UTC: both are 2024-03-02. Own calendar: 2024-03-01 and 2024-03-02.
define "Same Day Across Offsets": @2024-03-01T23:30:00.000-05:00 same day as @2024-03-02T01:00:00.000Z
// UTC: 2024-03-02 and 2024-03-01. Own calendar: both 2024-03-01.
define "Same Day Same Local Date": @2024-03-01T23:30:00.000-05:00 same day as @2024-03-01T12:00:00.000Z
define "Before Day Across Offsets": @2024-03-01T23:30:00.000-05:00 before day of @2024-03-02T01:00:00.000Z
define "Same Or After Day Across Offsets": @2024-03-01T23:30:00.000-05:00 same day or after @2024-03-02T01:00:00.000Z
define "Same Month Across Offsets": @2024-03-31T23:30:00.000-05:00 same month as @2024-04-01T02:00:00.000Z
define "Same Year Across Offsets": @2024-12-31T23:30:00.000-05:00 same year as @2025-01-01T02:00:00.000Z

// A coarse value against a fine value in another offset.
define "Year Value Same Year": @2024T same year as @2024-12-31T23:30:00.000-05:00
define "Day Value Same Day": @2024-03-01T same day as @2024-03-01T23:30:00.000-05:00
define "Day Value Before": @2024-03-01T < @2024-03-01T23:30:00.000-05:00
define "Day Value Equal": @2024-03-02T = @2024-03-01T23:30:00.000-05:00

// Extraction reads the value in its own offset.
define "Date From West": date from @2024-03-01T23:30:00.000-05:00
define "Date From East": date from @2024-03-02T01:30:00.000+14:00
define "Date From UTC": date from @2024-03-02T04:30:00.000Z
define "Day From West": day from @2024-03-01T23:30:00.000-05:00
define "Hour From West": hour from @2024-03-01T23:30:00.000-05:00

// Durations and membership across offsets.
define "Hours Between Same Instant": hours between @2024-03-01T23:30:00.000-05:00 and @2024-03-02T04:30:00.000Z
define "Days Between Across Offsets": days between @2024-03-01T23:30:00.000-05:00 and @2024-03-02T01:00:00.000Z
define "In Interval Across Offsets":
  @2024-03-02T03:00:00.000Z in Interval[@2024-03-01T20:00:00.000-05:00, @2024-03-01T23:00:00.000-05:00]

// Values parsed from text with an offset, as a FHIR dateTime string is read.
define "Parsed Same Instant Equal": ToDateTime('2024-03-01T23:30:00.000-05:00') = ToDateTime('2024-03-02T04:30:00.000Z')
define "Parsed Across Midnight After": ToDateTime('2024-03-01T23:30:00.000-05:00') after ToDateTime('2024-03-02T01:00:00.000Z')
