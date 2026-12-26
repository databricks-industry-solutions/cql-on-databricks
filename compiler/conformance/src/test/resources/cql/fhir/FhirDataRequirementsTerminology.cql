library FhirDataRequirementsTerminology version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: a terminology test reads a CodeableConcept's codings' system and code only, both
// in a retrieve's code filter and in a where clause, and describe reports each retrieve's code path and filter.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Diabetes": 'http://example.org/fhir/ValueSet/diabetes'
valueset "Hospice": 'http://example.org/fhir/ValueSet/hospice'

context Patient

define "Diabetes Conditions":
  [Condition: "Diabetes"]

define "Hospice Encounters":
  [Encounter] E where exists (E.type T where T in "Hospice")
