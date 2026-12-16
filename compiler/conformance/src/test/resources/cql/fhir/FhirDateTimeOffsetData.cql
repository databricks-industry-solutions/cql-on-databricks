library FhirDateTimeOffsetData version '1.0.0'

// LANG-DATETIME-OFFSET: FHIR dateTime values with non-UTC offsets, read from data and compared with values
// in other offsets. Patient p9's encounters: ep9a runs 2024-07-01T23:30-05:00 to 2024-07-02T01:00-05:00 (04:30Z to
// 06:00Z), and ep9b runs 2024-07-02T06:30+02:00 to 08:00+02:00 (04:30Z to 06:00Z). The two are the same instants.
// The other patients' encounters use `Z` and `+00:00`, so every define also checks that those still read the same.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Starts At 04:30 UTC":
  [Encounter] E
    where start of E.period = @2024-07-02T04:30:00.000Z
    return E.id

define "Ends After 05:30 UTC":
  [Encounter] E
    where end of E.period after @2024-07-02T05:30:00.000Z
    return E.id

define "Visit Minutes":
  [Encounter] E
    return minutes between start of E.period and end of E.period

define "Starts Same Day As July 1":
  [Encounter] E
    where start of E.period same day as @2024-07-01T12:00:00.000Z
    return E.id

define "Start Dates":
  [Encounter] E
    return date from start of E.period

define "Visits Overlap":
  exists ([Encounter] A
    with [Encounter] B such that A.id != B.id and A.period overlaps B.period)
