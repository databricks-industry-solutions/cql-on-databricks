library FhirUnionConceptEquality version '1.0.0'

// LANG-TERMINOLOGY, LANG-LIST: union removes duplicate Concepts by equality (HL7 CQL 1.5.3 Reference, List Operators,
// Union). Each define counts the union of two observations' codes, so the count shows whether the two are one Concept.
// A Concept is the CodeableConcept it came from (FHIRHelpers 4.0.1, ToConcept).
//
// DATA (`data/qicore-union/Observation.ndjson`):
//   o1 and o2: one code, the same codes and text, a coding display 'Alpha' and 'Other'
//   o3 and o4: two codes listed in the opposite order
//   The counts of each define are decided by the CQF reference.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Display Only":
  Count(([Observation] O where O.id = 'o1' return O.code) union ([Observation] O where O.id = 'o2' return O.code))

define "Order Only":
  Count(([Observation] O where O.id = 'o3' return O.code) union ([Observation] O where O.id = 'o4' return O.code))

define "Same Concept":
  Count(([Observation] O where O.id = 'o1' return O.code) union ([Observation] O where O.id = 'o1' return O.code))
