library FhirPlainToChoiceParam version '1.0.0'

// LANG-CHOICE: a plain (non-choice) FHIR element passed to a function whose parameter is a choice. HL7 CQL 1.5.3
// Author's Guide, Libraries, Functions: an argument of a type in the choice binds as that member, and Reference,
// Types Operators, Is: `is T` on a value of a static type that is T or excludes T is decided by the type.
//
// DATA (`data/qicore-constructs/DeviceRequest.ndjson`):
//   dr1: an active request authored 2026-04-01
//   dr2: a completed request authored 2026-04-01
//   dr3: an active request authored 2025-06-01
//   Ordered:         dr1 true   dr2 true    dr3 false   others false
//   Ordered Active:  dr1 true   dr2 false   dr3 false   others false
//   Order Windows:   dr1 {[2026-04-01T10:00, 2026-04-01T10:00]}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function window(c Choice<DateTime, Interval<DateTime>>):
  case
    when c is DateTime then Interval[c as DateTime, c as DateTime]
    when c is Interval<DateTime> then c as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function active(R List<DeviceRequest>):
  R D where D.status = 'active'

define "Ordered":
  exists ([DeviceRequest] D where D.authoredOn.window() during day of "Measurement Period")

define "Ordered Active":
  exists ((([DeviceRequest]).active()) D where D.authoredOn.window() during day of "Measurement Period")

define "Order Windows":
  [DeviceRequest] D return D.authoredOn.window()
