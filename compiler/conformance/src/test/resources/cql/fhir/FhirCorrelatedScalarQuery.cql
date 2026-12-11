library FhirCorrelatedScalarQuery version '1.0.0'

// A query correlated with an outer alias and used as one value, in a `return` or through `First` or `Count`, over a
// sibling define or a retrieve (LANG-QUERY). HL7 CQL 1.5.3 Author's Guide, Queries: a query may reference any alias
// in scope. `recordedBefore` counts conditions recorded before the visit starts, some recorded at year or month
// precision only, so a comparison can be uncertain and the condition not counted.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Finished Encounters":
  [Encounter] E
    where E.status = 'finished'

define "Next Finished Encounter":
  [Encounter] Visit
    return First("Finished Encounters" Later
      where start of Later.period after end of Visit.period
      sort by start of period)

define "Conditions Per Encounter":
  [Encounter] Visit
    return Tuple {
      id: Visit.id,
      conditions: Count([Condition] C where EndsWith(C.encounter.reference, Visit.id)),
      recordedBefore: Count([Condition] C where C.recordedDate before start of Visit.period)
    }
