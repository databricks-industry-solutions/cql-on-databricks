library FhirCodeConceptTilde version '1.0.0'

// LANG-EQUIV, LANG-TERMINOLOGY: `~` between a CodeableConcept element and a Code, in a query over a list of codes. HL7
// CQL 1.5.3 Reference, Comparison Operators, Equivalent: a Concept is equivalent to a Code when one of its codes is
// equivalent to it. A FHIR CodeableConcept converts to a Concept (FHIRHelpers ToConcept).
//
// DATA (`data/qicore-shapes/`): cc1 has code A, cc2 has code C, cc3 has code B.
//   Coded Observation: cc1 true   cc2 false   cc3 true
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "Test Codes": 'http://example.org/fhir/CodeSystem/cql-test'

code "Code A": 'A' from "Test Codes"
code "Code B": 'B' from "Test Codes"

context Patient

define "Codes": { "Code A", "Code B" }

define "Coded Observation":
  exists ([LaboratoryResultObservation] O where exists ("Codes" C where O.code ~ C))
