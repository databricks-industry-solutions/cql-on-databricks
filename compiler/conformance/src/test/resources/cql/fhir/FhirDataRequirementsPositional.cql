library FhirDataRequirementsPositional version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: First of a list not sorted first reads by position; First of a sorted query does
// not.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "First Coding Codes":
  [Condition] C return First(C.code.coding).code

define "Latest Name Use":
  [Patient] P return First(P.name N sort by family).use
