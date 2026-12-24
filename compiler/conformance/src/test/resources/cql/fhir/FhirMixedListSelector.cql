library FhirMixedListSelector version '1.0.0'

// LANG-LIST, LANG-CHOICE: a list selector whose elements have different types is a list of a choice of them (HL7 CQL
// 1.5.3 Reference, List Operators, List selector; Types, Choice). Each element is held as the choice's tagged struct,
// the one form a Spark array of mixed values can take, and is the member it holds.
//
// DATA (`data/qicore-measure-forms/Encounter.ndjson`): finished visits, ct1-v with meta, the others without; each with a
// class Coding, a subject Reference and a period; ct5-v1 with a length.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'

context Patient

define "Simple Parts":
  [Encounter: "Visit"] E return { E.id, E.status, E.length }

define "Complex Parts":
  [Encounter: "Visit"] E return { E.id, E.meta, E.status, E.class, E.subject }
