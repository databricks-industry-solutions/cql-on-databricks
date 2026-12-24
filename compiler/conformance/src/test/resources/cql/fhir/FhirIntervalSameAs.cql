library FhirIntervalSameAs version '1.0.0'

// LANG-INTERVAL-PRECISION: `same <precision> as` of two intervals. HL7 CQL 1.5.3 Reference, Interval Operators, Same
// As: two intervals are the same at a precision when they start and end at the same value at that precision.
//
// DATA (`data/qicore-measure-forms/Procedure.ndjson`), completed procedures unless noted:
//   sd1: at 2026-03-01 09:00 and 2026-03-05 09:00      sd2: one at 2026-03-01 09:00
//   sd3: at 2026-03-01 09:00 and 15:00                 sd4: 03-01 09:00 to 03-02 10:00, 03-01 08:00 to 03-03 10:00
//   sd5: 03-01 09:00 to 03-02 10:00, 03-01 08:00 to 03-02 11:00
//   sd6: at 2026-03-01 09:00, and a not-done one on 2026-03-01 15:00
//   Two On Different Days:  sd1 sd4 true; sd2 sd3 sd5 sd6 false
//   Two Same Hour:          sd2 sd6 only one procedure, true; sd1 sd3 sd4 sd5 true (a procedure is the same as itself)
//   Same Day Pairs:         sd1 2, sd2 1, sd3 4, sd4 2, sd5 4, sd6 1
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Proc": 'http://example.org/fhir/ValueSet/cql-test-mf-proc'

context Patient

define fluent function toInterval(choice Choice<DateTime, Interval<DateTime>, String, Quantity, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Procedures":
  [Procedure: "Proc"] P where P.status = 'completed'

define "Two On Different Days":
  exists (from "Procedures" A, "Procedures" B
    where not (A.performed.toInterval() same day as B.performed.toInterval()))

define "Two Same Hour":
  exists (from "Procedures" A, "Procedures" B
    where A.performed.toInterval() same hour as B.performed.toInterval())

define "Same Day Pairs":
  Count(from "Procedures" A, "Procedures" B
    where A.performed.toInterval() same day as B.performed.toInterval()
    return all A.id + B.id)

define "Same As Null":
  "Procedures" P where P.performed.toInterval() same day as (null as Interval<DateTime>)
