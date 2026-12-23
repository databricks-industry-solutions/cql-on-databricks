library FhirDoseBoundsToInterval version '1.0.0'

// LANG-CHOICE-MODEL, LANG-INTERVAL, LANG-QUERY-SORT: `Timing.repeat.bounds[x]` passed to a choice helper whose
// Interval<Quantity> arm reads `low` and `high` off the uncast choice, then collapsed and the first interval taken.
// FHIR R4, Timing.repeat.bounds[x]: a Duration, a Range or a Period. HL7 CQL 1.5.3 FHIRHelpers 4.0.1: a Duration is a
// Quantity, a Range an Interval<Quantity>, a Period an Interval<DateTime>. CQL Reference, Interval Operators: `low` and
// `high` of an interval are its bounds as given. Type Operators, Is and As: in a `then` whose condition is `x is T`, x
// is a T. List Operators, Collapse, and Author's Guide, Queries, Sorting: `sort by start of $this`.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`, `Encounter.ndjson`, `Patient.ndjson`): the db* patients,
// each born 1975-02-02, each with a visit on 2026-03-02.
//   db1: one request with dosages bounded by periods 2026-03-01 to 03-10 and 03-05 to 03-20, the first with events at
//        2026-03-05T08:00 and 2026-03-03T08:00, and times of day 08:00 and 20:00
//   db2: one request with a dosage bounded by a range of 50 to 51 years
//   db3: one request with a dosage bounded by a duration of 10 days
//   db4: one request with a dosage timing that has no bounds, and one request with no dosage
//   First Dose Periods:   db1 {[2026-03-01, 2026-03-20]}   db2 {[2025-02-02, 2027-02-02)}
//                         db3 {[1975-02-12, 1976-02-12)}   db4 {null, null}
//                         CQF 4.8.0 gives db2 {[50 'a', 51 'a']}: it answers true for `is Interval<DateTime>` of an
//                         Interval<Quantity>, which the fixture declares (CONF-REF-DEVIATION)
//   Dosage First Events:  db1 {{2026-03-03T08:00, null}}   db2 {{null}}   db3 {{null}}   db4 {{null}, null}
//   First Events:         db1 {null} (an ascending sort puts the second dosage's null first)   db2 {null}   db3 {null}
//                         db4 {null, null}
//   Doses Per Day:        db1 {2, 0}   db2 {0}   db3 {0}   db4 {0}, {}
//   Dose Overlaps After A Visit:  db1 true   db2 false (its request is left out)   db3 false   db4 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy Med": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then
      Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then
      Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
    else null as Interval<DateTime>
  end

define "First Dose Periods":
  [MedicationRequest: "Therapy Med"] M
    return First((collapse(M.dosageInstruction.timing.repeat.bounds B return B.toInterval())) P sort by start of $this)

// db2's Range bound is left out here: CQF 4.8.0 takes the Interval<DateTime> arm for it (see "First Dose Periods")
// and then raises comparing its quantities with a visit's dates, so the reference cannot evaluate the subject.
define "Dose Overlaps After A Visit":
  exists (([MedicationRequest: "Therapy Med"] R where R.id != 'db2-m') M
    with [Encounter] E
      such that First((collapse(M.dosageInstruction.timing.repeat.bounds B return B.toInterval())) P
        sort by start of $this) overlaps after day of E.period)

// LANG-QUERY-SORT, TYPE-FHIR-MODEL: `Timing.event`, a list of FHIR dateTimes, sorted as DateTimes (CMS646's first
// medication event). HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: an ascending sort puts nulls first.
define "Dosage First Events":
  [MedicationRequest: "Therapy Med"] M
    return (M.dosageInstruction.timing T return First(T.event E sort ascending))

define "First Events":
  [MedicationRequest: "Therapy Med"] M
    return First((M.dosageInstruction.timing T return First(T.event E sort ascending)) F sort ascending)

// EXEC-CANON-TYPE, TYPE-FHIR-MODEL: `Timing.repeat.timeOfDay`, a list of FHIR times, counted (CumulativeMedicationDuration's
// doses per day). HL7 CQL 1.5.3 Reference, Aggregate Functions, Count: the number of elements that are not null.
define "Doses Per Day":
  [MedicationRequest: "Therapy Med"] M
    return (M.dosageInstruction D return Count(D.timing.repeat.timeOfDay))
