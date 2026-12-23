library FhirConditionalConcept version '1.0.0'

// LANG-FUNCTION, LANG-CHOICE-MODEL, LANG-TERMINOLOGY, LANG-QUERY-WHERE: a fluent function whose conditional gives a
// Concept. The medication of a MedicationRequest is a choice of a CodeableConcept and a Reference. The function reads
// the Concept when the choice holds one, and gives null otherwise. HL7 CQL 1.5.3 Reference, Conditional Operators,
// If: the value is the value of the branch taken. HL7 CQL 1.5.3 Reference, Type Operators, Is and As: `is` tests the
// choice member and `as` reads it. HL7 CQL 1.5.3 Reference, Terminology Operators, In (Concept): a Concept is in a
// value set when one of its codes is.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`, `Patient.ndjson`):
//   dg1: dg1-m1 with a code in the value set, and dg1-m2 with a code outside it
//   dg2: dg2-m1 with a Reference to a Medication, not a Concept
//   dg3: dg3-m1 with no medication element
//   Requests With Test Medication:    dg1 {dg1-m1}   dg2 {}        dg3 {}
//   Requests Without Medication Code: dg1 {}         dg2 {dg2-m1}  dg3 {dg3-m1}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Test Medication": 'http://example.org/fhir/ValueSet/cql-test-conditional-concept'

context Patient

define fluent function medicationCode(Request MedicationRequest):
  if Request.medication is Concept then Request.medication as Concept else null as Concept

define "Requests With Test Medication":
  [MedicationRequest] M
    where M.medicationCode() in "Test Medication"
    return M.id

define "Requests Without Medication Code":
  [MedicationRequest] M
    where M.medicationCode() is null
    return M.id
