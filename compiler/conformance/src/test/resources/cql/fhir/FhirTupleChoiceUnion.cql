library FhirTupleChoiceUnion version '1.0.0'

// LANG-LIST, LANG-CHOICE: a union of lists whose elements have different types: tuples with different elements, and
// strings with tuples. HL7 CQL 1.5.3 Author's Guide, Queries: the union of a list of one type with a list of another is
// a list of a choice of the two types; an element of each arm keeps its own type, and reading an element a tuple type
// does not have is null.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`, `Procedure.ndjson`, `Encounter.ndjson`): the tc* patients.
//   tc1: a request for the therapy medication in encounter tc1-v and a surgery in tc1-v; tc2: a surgery only
//   Treatments:        each request as { encounter, medication } and each surgery as { encounter, procedure, medication }
//   Treatment Visits:  the encounter reference of each treatment
//   Labels:            the string 'visit' for each visit, and each surgery as { id }
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy Med": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'
valueset "Surgery": 'http://example.org/fhir/ValueSet/cql-test-surgery'

context Patient

define "Treatments":
  ([MedicationRequest: "Therapy Med"] M
      return Tuple { encounter: M.encounter.reference, medication: M.medication as Concept })
    union ([Procedure: "Surgery"] P
      return Tuple { encounter: P.encounter.reference, procedure: P.code, medication: null as Concept })

define "Treatment Visits":
  "Treatments" T return T.encounter

define "Labels":
  ([Encounter] E return 'visit')
    union ([Procedure: "Surgery"] P return Tuple { id: P.id })
