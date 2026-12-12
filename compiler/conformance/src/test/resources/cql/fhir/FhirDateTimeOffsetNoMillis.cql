library FhirDateTimeOffsetNoMillis version '1.0.0'

// A FHIR dateTime with an offset and no milliseconds (`2024-07-01T08:00:00+00:00`, `...09:30:00Z`) read as a CQL
// DateTime (LANG-INTERVAL). FHIR R4, dateTime: seconds may be given without fractions, and a time carries a zone. The
// value's precision is that of the part before the offset. ep5b starts with a one-digit fraction
// (`2024-07-10T08:00:00.5Z`).

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Visit Hours":
  [Encounter] E
    return hours between start of E.period and end of E.period

define "Visits Ending In July 2024":
  [Encounter] E
    where end of E.period during day of Interval[@2024-07-01, @2024-07-31]
    return E.id

// True only when `.5` reads as 500 milliseconds: read as `08:00:00` at second precision, the comparison is null.
// ep5b is the only Encounter that ends on 2024-07-10. It is selected by that date, not by id, so a replicated copy
// of the data selects the same.
define "Start With One Fraction Digit After 08:00":
  [Encounter] E
    where end of E.period same day as @2024-07-10T00:00:00.000Z
    return start of E.period after @2024-07-10T08:00:00.000Z
