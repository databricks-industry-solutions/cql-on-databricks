library FhirSingleValueSource version '1.0.0'

// LANG-QUERY: a query whose source is one value from a retrieve (`First`, `Last`), with and without a `with`
// relationship. HL7 CQL 1.5.3 Author's Guide, Queries: a query over a single value returns a single value, and a
// relationship filters it as it would one row.
//
// DATA (`data/fhir/`): o1 and o3 hold quantities, one per patient; encounters and conditions per patient. Encounters
// sort by their start: the reference cannot compare a FHIR `id`, so a sort by `id` drops every patient with two.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Last Quantity At Most 100":
  (Last([Observation] O where O.value is Quantity sort by id)) X
    return (X.value as Quantity).value <= 100

define "First Encounter With A Condition":
  (First([Encounter] E sort by start of period)) F
    with [Condition] C such that C.recordedDate during F.period
    return F.id

define "First Encounter Without A Condition":
  (First([Encounter] E sort by start of period)) F
    without [Condition] C such that C.recordedDate during F.period
    return F.id
