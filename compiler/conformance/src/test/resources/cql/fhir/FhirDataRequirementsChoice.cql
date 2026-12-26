library FhirDataRequirementsChoice version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: a cast of a choice reads that one slot; a choice read with no cast reads every
// slot.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "High Values":
  [Observation] O where (O.value as Quantity).value > 9

define "Any Effective":
  [Observation] O where O.effective is not null
