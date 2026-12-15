library FhirDateTimePropertyPrecision version '1.0.0'

// LANG-INTERVAL, LANG-INTERVAL-PRECISION: a QI-Core `instant` element (`Observation.issued`), read as a DateTime, in an
// interval and in date-time arithmetic. HL7 CQL 1.5.3 CQL Reference, Interval Operators, In: the point is compared
// with the bounds at the precision both have, so an instant at 09:00 is not in an interval from 10:00 the same day;
// Date and Time Operators, Add: adding hours to a DateTime keeps its time.
//
// DATA (`data/qicore-constructs/Observation.ndjson`, `Encounter.ndjson`): the fk* patients' labs and visits.
//   Issued In Window:     each lab, and whether it was issued from 2026-03-01T10:00 to 03-03T10:00
//   Visits With A Lab:    the visits during which a lab was issued
//   Issued Plus Two Hours: each lab's issue time plus 2 hours
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Lab": 'http://example.org/fhir/ValueSet/cql-test-lab-test'

context Patient

define "Issued In Window":
  [LaboratoryResultObservation: "Lab"] L
    return Tuple { id: L.id, inWindow: L.issued in Interval[@2026-03-01T10:00:00.000Z, @2026-03-03T10:00:00.000Z] }

define "Visits With A Lab":
  [Encounter] E
    with [LaboratoryResultObservation: "Lab"] L such that L.issued during E.period
    return E.id

define "Issued Plus Two Hours":
  [LaboratoryResultObservation: "Lab"] L return L.issued + 2 hours
