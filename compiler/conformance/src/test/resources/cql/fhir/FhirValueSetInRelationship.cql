library FhirValueSetInRelationship version '1.0.0'

// LANG-TERMINOLOGY: value-set membership on the related source of a `with` or `without`, for a coded value and for a
// QI-Core extension-backed element (`ObservationCancelled.notDoneReason`). HL7 CQL 1.5.3 Author's Guide, Queries,
// Relationships: the `such that` condition is any Boolean expression over both aliases.
//
// DATA (`data/qicore/`): q1 to q4 have encounters. q1 has a positive finding, q2 a negative one, q3 an observation
// cancelled for patient refusal.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Positive Findings": 'http://example.org/fhir/ValueSet/cql-test-positive-finding'
valueset "Patient Refusal": 'http://example.org/fhir/ValueSet/cql-test-patient-refusal'

context Patient

define "Encounters With A Positive Finding":
  [Encounter] E
    with [SimpleObservation] O such that (O.value as Concept) in "Positive Findings"
    return E.id sort asc                                                   // q1's

define "Encounters Without A Positive Finding":
  [Encounter] E
    without [SimpleObservation] O such that (O.value as Concept) in "Positive Findings"
    return E.id sort asc                                                   // q2's, q3's, q4's

define "Encounters With A Refused Observation":
  [Encounter] E
    with [ObservationCancelled] O such that O.notDoneReason in "Patient Refusal"
    return E.id sort asc                                                   // q3's
