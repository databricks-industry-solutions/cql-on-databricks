library FhirQueryOverCorrelatedQuery version '1.0.0'

// Gap (LANG-QUERY): a query whose source is itself a query correlated with an outer alias fails at lowering with
// "unbound query alias" for the outer alias. `exists` directly over the correlated query lowers; filtering it
// again does not. HL7 CQL 1.5.3 Author's Guide, Queries: a query source may be any expression, and the outer
// alias stays in scope. The larger example measures filter the diagnoses linked to a visit by value set.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Encounters With A Linked Condition That Has A Status":
  [Encounter] Visit
    where exists (([Condition] C where EndsWith(C.encounter.reference, Visit.id)) Linked
      where Linked.clinicalStatus is not null)
