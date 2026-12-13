library FhirLetListReturnQuery version '1.0.0'

// LANG-QUERY-LET: a fluent function whose body is a query over its one resource, with a `let` holding a list from
// a retrieve correlated to that resource, a second `let` over the first's list property, and a `return` that is a
// query over the first's list property reading the second. HL7 CQL 1.5.3 Author's Guide, Queries: a `let` is in
// scope in every later clause, and a property of a list is the list of each element's property.
//
// `partDiagnoses` binds the list of part visits; `partDiagnosesOfOne` binds the one part visit (`singleton from`).
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   rk2-parent:  child visit rk2-child with a billing diagnosis of rank 1 and an admission diagnosis of rank 2
//   rk2-parent2: child visit rk2-child2 with only an admission diagnosis of rank 2
//   Has Part Diagnoses, Has Part Diagnoses Of One: rk2-parent
//   Part Diagnosis Ranks: rk2-parent {1}, rk2-parent2 {}, the children {}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "CqlTest": 'http://example.org/fhir/CodeSystem/cql-test'

code "Billing": 'billing' from "CqlTest"

context Patient

define fluent function partDiagnoses(X Encounter):
  X V
    let A: ([Encounter] P where P.partOf.reference = 'Encounter/' + V.id),
      B: (A.diagnosis D where D.use ~ "Billing" and V.status = 'finished')
    return A.diagnosis G where G.rank in B.rank

define fluent function partDiagnosesOfOne(X Encounter):
  X V
    let A: singleton from ([Encounter] P where P.partOf.reference = 'Encounter/' + V.id),
      B: (A.diagnosis D where D.use ~ "Billing" and V.status = 'finished')
    return A.diagnosis G where G.rank in B.rank

define "Has Part Diagnoses":
  [Encounter] E where exists E.partDiagnoses() return E.id

define "Part Diagnosis Ranks":
  [Encounter] E return { id: E.id, ranks: (E.partDiagnoses()) G return G.rank } sort by id

define "Has Part Diagnoses Of One":
  [Encounter] E where exists E.partDiagnosesOfOne() return E.id
