library FhirChoiceConceptValue version '1.0.0'

// LANG-CHOICE-MODEL, LANG-EQUIV: a choice slot that holds a CodeableConcept, read as a value. MedicationRequest.medication
// is a choice of CodeableConcept and Reference (FHIR R4, MedicationRequest.medication[x]). A CodeableConcept read as a
// value is the System Concept FHIRHelpers' ToConcept makes of it, and `distinct` keeps one of each equal value (HL7 CQL
// 1.5.3 Reference, List Operators, Distinct, with Comparison Operators, Equal, over Concepts).
//
// DATA (`data/qicore-measure-forms/MedicationRequest.ndjson`):
//   cc1: drug A twice and drug B once            cc2: drug A once
//   cc3: drug A, and drug A with another display  cc4: a medicationReference only
//   cc5: drug A, and a Concept of drug A and drug B
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Drug": 'http://example.org/fhir/ValueSet/cql-test-mf-drug'

context Patient

define "Distinct Drugs": Count([MedicationRequest] M return distinct M.medication)

define "Drug Count All": Count([MedicationRequest] M return all M.medication)

define "Drug Concepts":
  [MedicationRequest] M where M.medication is FHIR.CodeableConcept
    return M.medication
