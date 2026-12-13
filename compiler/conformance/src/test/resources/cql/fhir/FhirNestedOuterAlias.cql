library FhirNestedOuterAlias version '1.0.0'

// LANG-QUERY: an outer alias read from a query nested two levels deep. HL7 CQL 1.5.3 Author's Guide, Queries: an
// alias is in scope in every clause of its query, nested queries included.
//
// DATA (`data/fhir/`): p6 and p7 each have two conditions recorded in the year of one encounter, and one wholly
// within it at day precision.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Encounters With Two Conditions During":
  [Encounter] E
    where exists ([Condition] C
      where C.recordedDate during year of E.period
        and exists ([Condition] D where D.recordedDate during year of E.period and D.id !~ C.id))
    return E.id                                                           // p6's and p7's

define "Encounters Counting Conditions During":
  [Encounter] E
    where Count([Condition] C where C.recordedDate during day of E.period return distinct C.id) >= 1
    return E.id                                                           // p6's and p7's
