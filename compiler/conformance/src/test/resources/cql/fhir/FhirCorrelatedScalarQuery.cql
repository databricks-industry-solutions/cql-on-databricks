library FhirCorrelatedScalarQuery version '1.0.0'

// Gap (LANG-QUERY): a query correlated with an outer alias and used as a single value, in a `return` or through
// `First` or `Count`, fails at lowering. Over a sibling define it reports an unresolved reference to the define;
// over a retrieve, "SqlColumnLowering does not yet handle this node" (`Retrieve`). The same correlated query
// under `exists` in a `where` lowers. HL7 CQL 1.5.3 Author's Guide, Queries: a query may reference any alias in
// scope. The larger example measures find the admission that follows a visit, and count diagnoses per stay.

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
      conditions: Count([Condition] C where EndsWith(C.encounter.reference, Visit.id))
    }
