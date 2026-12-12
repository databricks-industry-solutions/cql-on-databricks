library FhirAnyInValueSet version '1.0.0'

// LANG-TERMINOLOGY: a list of codes or concepts tested against a value set. HL7 CQL 1.5.3 Reference, Clinical
// Operators, In (Valueset): a list is in the value set when any of its elements is. The translator emits each define
// below as AnyInValueSet with a different `codes` shape: a define, a query over a retrieve that returns a property, a
// list property and a query with a `where`.
//
// DATA (`data/qicore/`): cm1 has condition codes other-finding and code-a (display Code A) and a visit typed
// office-visit and code-a. cm2 has code-a with no display. cm3 has code-b. The set holds code-a.
//   Codes In Set:              cm1 true    cm2 true    cm3 false
//   Concepts In Set:           cm1 true    cm2 true    cm3 false
//   Category In Set:           false for everyone
//   Encounter Type In Set:     cm1 true, false for everyone else
//   Filtered Codes In Set:     cm1 true    cm2 false   cm3 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'

valueset "Code A Set": 'http://example.org/fhir/ValueSet/cql-test-code-a'

context Patient

define "Condition Codes":
  flatten ([ConditionProblemsHealthConcerns] C return C.code.codes)

define "Codes In Set": "Condition Codes" in "Code A Set"

define "Concepts In Set": ([ConditionProblemsHealthConcerns] C return C.code) in "Code A Set"

define "Category In Set": exists ([ConditionProblemsHealthConcerns] C where C.category in "Code A Set")

define "Encounter Type In Set": exists ([Encounter] E where E.type in "Code A Set")

define "Filtered Codes In Set": ("Condition Codes" K where K.display is not null) in "Code A Set"

