library FhirCodingMembership version '1.0.0'

// LANG-TERMINOLOGY: a declared code tested against the System.Code values of a condition's codings. HL7 CQL 1.5.3
// Reference, List Operators, Contains and In: membership uses equality, null elements equal. Comparison Operators,
// Equal: a code equals another when the elements that have values are equal. A QI-Core concept's codes keep each
// coding's code, system, version and display.
//
// DATA (`data/qicore/Condition.ndjson`): cm1 has codes other-finding and code-a (display Code A, user-selected).
// cm2 has code-a with no display. cm3 has code-b.
//   Has Code A:          cm1 true    cm2 false   cm3 false
//   Code A In Codes:     cm1 true    cm2 false   cm3 false
//   Equal To Code A:     cm1 true    cm2 false   cm3 false   (cm2's equality is null)
//   Equivalent Code A:   cm1 true    cm2 true    cm3 false
//   Selected Code:       cm1 {code-a, Code A, userSelected null}   cm2 null   cm3 null
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'

code "Code A": 'code-a' from "Test Codes" display 'Code A'

context Patient

define "Condition Codes":
  flatten ([ConditionProblemsHealthConcerns] C return C.code.codes)

define "Has Code A": "Condition Codes" contains "Code A"

define "Code A In Codes": "Code A" in "Condition Codes"

define "Equal To Code A": exists ("Condition Codes" K where K = "Code A")

define "Equivalent Code A": exists ([ConditionProblemsHealthConcerns] C where C.code ~ "Code A")

define "Selected Code": First("Condition Codes" K where K.code = 'code-a' and K.display is not null)
