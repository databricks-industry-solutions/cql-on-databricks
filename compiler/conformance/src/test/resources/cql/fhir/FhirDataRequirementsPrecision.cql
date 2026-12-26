library FhirDataRequirementsPrecision version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: a path is compared at the finest precision its comparisons name, and at full
// precision when one names none.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime> default Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]

context Patient

define "Recorded On The First Day":
  [Condition] C where C.recordedDate same day as start of "Measurement Period"

define "Recorded In The Year":
  [Condition] C where C.recordedDate same year as start of "Measurement Period"

define "Issued During":
  [Observation] O where O.issued during "Measurement Period"
