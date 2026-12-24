library FhirTupleChoiceElement version '1.0.0'

// LANG-CHOICE, LANG-QUERY-RETURN: a tuple element whose type is a Choice. HL7 CQL 1.5.3 Reference, Conditional
// Operators: an `if` whose branches have different types is typed as a choice of those types, so a tuple element that
// holds it is a choice of a String and a Boolean.
//
// DATA (`data/qicore-measure-forms/Observation.ndjson`), screening assessments:
//   md1-s, md2-s final with a value; md5-s final with a value and no issued; kc1: an amended one with a value,
//   kc2: a preliminary one with no value
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Screen": 'http://example.org/fhir/ValueSet/cql-test-mf-screen'

context Patient

define "Kinds":
  [ObservationScreeningAssessment: "Screen"] S
    return Tuple { id: S.id, kind: if S.status = 'final' then 'final' else S.value is not null }

define "Kind Values":
  "Kinds" K return K.kind

define "Final Kinds":
  "Kinds" K where K.kind is String return K.id
