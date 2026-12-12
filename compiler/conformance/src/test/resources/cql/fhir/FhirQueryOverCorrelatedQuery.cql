library FhirQueryOverCorrelatedQuery version '1.0.0'

// A query whose source is a query correlated with an outer alias (LANG-QUERY). HL7 CQL 1.5.3 Author's Guide,
// Queries: a query source may be any expression, and the outer alias stays in scope.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Encounters With A Linked Condition That Has A Status":
  [Encounter] Visit
    where exists (([Condition] C where EndsWith(C.encounter.reference, Visit.id)) Linked
      where Linked.clinicalStatus is not null)
