library FhirUnionProfileElement version '1.0.0'

// LANG-QUERY, LANG-RETRIEVE-PROFILE: a list property read through an alias whose source is a union of two
// QI-Core Condition profiles' retrieves. HL7 CQL 1.5.3 Reference, List Operators, Union: the result's element type
// is the common type of the operands' element types, and a property of a list element reads off that element.
//
// DATA (`data/qicore-constructs/Condition.ndjson`):
//   up1: an encounter diagnosis up1-d on the left side, and a problem up1-p on the right
//   up2: a problem up2-p on the left side, and an encounter diagnosis up2-d with no body site
//   Left Side:        up1 {up1-d}   up2 {up2-p}
//   Body Site Count:  up1 2         up2 1
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "CqlTest": 'http://example.org/fhir/CodeSystem/cql-test'

code "Left": 'left' from "CqlTest"

context Patient

define "Left Side":
  ([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) C
    where exists (C.bodySite S where S ~ "Left")
    return C.id

define "Body Site Count":
  Count(([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) C
    return all C.bodySite)
