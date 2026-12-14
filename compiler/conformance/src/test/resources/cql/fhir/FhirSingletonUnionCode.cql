library FhirSingletonUnionCode version '1.0.0'

// LANG-TERMINOLOGY, LANG-QUERY: `X.code in "VS"` where X is the one Condition a fluent accessor picks with `singleton
// from` over a union of two Condition profiles, in the same `where` as `reasonCode in "VS"` on a list of
// CodeableConcepts. HL7 CQL 1.5.3 CQL Reference, Terminology Operators, In (ValueSet): a CodeableConcept is in a value
// set when one of its codings is; a list of them when any is.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`, `Condition.ndjson`):
//   sc1: a visit whose reason reference points at an encounter diagnosis coded dx-b
//   sc2: a visit whose reason code is dx-b and whose reason reference points at a problem coded code-a
//   sc3: a visit with neither
//   Visits For Dx:   sc1 {sc1-v}   sc2 {sc2-v}   sc3 {}
//   Reason Codes:    sc1 {dx-b}    sc2 {code-a}  sc3 {}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Dx": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'

context Patient

define fluent function reasonCondition(E Encounter):
  singleton from (([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) C
    where EndsWith(First(E.reasonReference).reference, C.id))

define "Visits For Dx":
  [Encounter] E
    where E.reasonCondition().code in "Dx" or E.reasonCode in "Dx"
    return E.id

define "Reason Codes":
  [Encounter] E
    where E.reasonCondition() is not null
    return E.reasonCondition().code.codes[0].code
