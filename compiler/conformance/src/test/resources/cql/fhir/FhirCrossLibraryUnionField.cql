library FhirCrossLibraryUnionField version '1.0.0'

// LANG-QUERY, LANG-LIST: a query over a list field of a define in an included library, where the field is the `union`
// of one value and a list. HL7 CQL 1.5.3 Author's Guide, Queries: the union of a concept and a list of concepts promotes
// the concept to a list (CQL Reference, List Operators, Union), so the field is a list of concepts.
//
// DATA (`data/qicore-constructs/Observation.ndjson`):
//   ca1: an answer with the value answer-a and no components
//   ca2: an answer with the value answer-b and a component coded answer-a
//   ca3: an answer with the value answer-b and a component coded answer-c
//   Has Answer:          ca1 true   ca2 true   ca3 false
//   Answer Code Counts:  ca1 {1}    ca2 {2}    ca3 {2}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include FhirCodedAnswersLib version '1.0.0' called Shared

codesystem "CqlTest": 'http://example.org/fhir/CodeSystem/cql-test'

code "Answer Code": 'answer-a' from "CqlTest"

context Patient

define "Has Answer":
  exists (Shared."Coded Answers" A where exists (A.codes C where C ~ "Answer Code"))

define "Answer Code Counts":
  Shared."Coded Answers" A return Count(A.codes)
