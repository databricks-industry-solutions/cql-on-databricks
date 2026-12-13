library FhirCodeAsValue version '1.0.0'

// LANG-TERMINOLOGY: a `code` declaration returned as a value. HL7 CQL 1.5.3 Author's Guide, Terminology, Codes: a
// code declaration is a System.Code with its code, system, display and version.
//
// DATA (`data/fhir/Patient.ndjson`): patients of each gender.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'

code "Code A": 'code-a' from "Test Codes" display 'Code A'
code "Code B": 'code-b' from "Test Codes"

context Patient

define "Gender Code":
  case
    when Patient.gender = 'female' then "Code A"
    when Patient.gender = 'male' then "Code B"
    else null
  end

define "Gender Code Display":
  "Gender Code".display
