library FhirDataRequirementsNested version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: describe reports every path read at full depth, not only its top-level field.
// The navigation runs through a query alias over a nested list, as measures do.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Problem List Conditions":
  [Condition] C
    where exists (C.category Cat where exists (Cat.coding Cd where Cd.code = 'problem-list-item'))

define "Condition Texts":
  [Condition] C return C.code.text

define "Conditions Returned Whole":
  [Condition] C return C
