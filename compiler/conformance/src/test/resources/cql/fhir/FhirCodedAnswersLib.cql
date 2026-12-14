library FhirCodedAnswersLib version '1.0.0'

// LANG-LIST: a define whose tuples hold a list that is the union of one concept and a list of concepts.
// FhirCrossLibraryUnionField includes it.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Questionnaire": 'http://example.org/fhir/ValueSet/cql-test-questionnaire'

context Patient

define "Coded Answers":
  [ObservationScreeningAssessment: "Questionnaire"] O
    return Tuple { codes: { O.value as Concept } union O.component.code, text: O.code.display }
