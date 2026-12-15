library FhirCodingInValueSet version '1.0.0'

// LANG-TERMINOLOGY: a value-set and code test on an element that is a Coding, not a CodeableConcept (FHIR R4,
// `Encounter.class`). HL7 CQL 1.5.3 CQL Reference, Terminology Operators, In (ValueSet): a Code is in a value set when
// it is one of its codes; FHIRHelpers 4.0.1 ToCode reads a Coding as a Code.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`): every visit has a class; the inpatient ones are `IMP`.
//   Inpatient Visits:      the visits whose class is in the inpatient value set
//   Inpatient By Code:     the visits whose class is equivalent to the `IMP` code
//   Inpatient Class Codes: the visits whose class code is `IMP`
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ActCode": 'http://terminology.hl7.org/CodeSystem/v3-ActCode'

valueset "Inpatient": 'http://example.org/fhir/ValueSet/cql-test-inpatient-class'

code "IMP": 'IMP' from "ActCode"

context Patient

define "Inpatient Visits": [Encounter] E where E.class in "Inpatient" return E.id

define "Inpatient By Code": [Encounter] E where E.class ~ "IMP" return E.id

define "Inpatient Class Codes": [Encounter] E where E.class.code = 'IMP' return E.id
