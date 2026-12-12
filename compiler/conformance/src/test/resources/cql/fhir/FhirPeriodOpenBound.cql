library FhirPeriodOpenBound version '1.0.0'

// `start of`, `end of` and point comparisons on a FHIR Period with a missing bound (LANG-INTERVAL). FHIRHelpers
// `ToInterval` gives a Period with no start an open null low (unknown), and one with no end a closed null high. HL7 CQL
// 1.5.3 Reference, Interval Operators, Start and End: a closed null high is the point type's maximum value, so `end of`
// an ongoing period compares after every date-time. A resource with no period has a null interval: every value and
// comparison is null.
//
// DATA (`data/qicore/`): pb1 has three coverages, one with only an end, one with only a start, one with no period.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Only End": singleton from ([Coverage] C where C.id = 'pb1-only-end')
define "Only Start": singleton from ([Coverage] C where C.id = 'pb1-only-start')
define "No Period": singleton from ([Coverage] C where C.id = 'pb1-no-period')

define "Only End Start": start of "Only End".period                                  // null
define "Only End End": end of "Only End".period
define "Only Start End": end of "Only Start".period                                  // the maximum DateTime
define "Only Start End After": end of "Only Start".period after @2026-06-01T00:00:00.000Z
define "Only Start End Greater": end of "Only Start".period > @2026-06-01T00:00:00.000Z
define "Only Start End Not Before": not (end of "Only Start".period before @2026-06-01T00:00:00.000Z)
define "No Period Start": start of "No Period".period                                // null
define "No Period End After": end of "No Period".period after @2026-06-01T00:00:00.000Z // null
define "No Period End Greater": end of "No Period".period > @2026-06-01T00:00:00.000Z   // null
