library RetrieveUnion version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit A": 'http://example.org/fhir/ValueSet/visit-a'
valueset "Visit B": 'http://example.org/fhir/ValueSet/visit-b'
valueset "Visit C": 'http://example.org/fhir/ValueSet/visit-c'
valueset "Visit D": 'http://example.org/fhir/ValueSet/visit-d'
valueset "Visit E": 'http://example.org/fhir/ValueSet/visit-e'
valueset "Visit F": 'http://example.org/fhir/ValueSet/visit-f'

context Patient

define "One Visit Type":
  [Encounter: "Visit A"] E where E.status = 'finished'

define "Six Visit Types":
  ( [Encounter: "Visit A"]
    union [Encounter: "Visit B"]
    union [Encounter: "Visit C"]
    union [Encounter: "Visit D"]
    union [Encounter: "Visit E"]
    union [Encounter: "Visit F"] ) E
    where E.status = 'finished'
