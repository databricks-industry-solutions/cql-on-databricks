library FhirRetrieveInRelationship version '1.0.0'

// LANG-QUERY: a fluent function called on a query alias inside `such that`, whose body runs its own retrieve.
// HL7 CQL 1.5.3 Author's Guide, Queries, Relationships: the `such that` condition is any Boolean expression over
// both aliases, a retrieve included.
//
// DATA (`data/fhir/`): encounters with periods, conditions with recorded dates, observations per patient.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function conditionsDuring(encounter FHIR.Encounter):
  [Condition] C where C.recordedDate during encounter.period

define fluent function anyCondition(observation FHIR.Observation):
  exists [Condition]

define "Encounters With A Condition During":
  [Encounter] E
    with [Observation] O such that exists E.conditionsDuring()
    return E.id

define "Encounters With An Observation Of A Patient With Conditions":
  [Encounter] E
    with [Observation] O such that O.anyCondition()
    return E.id
