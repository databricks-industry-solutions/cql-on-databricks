library FhirSortKeyReadsPatient version '1.0.0'

// A sort key that reads the Patient (LANG-QUERY-SORT). HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: a sort key
// may be any expression of the element, and the context resource is in scope.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Last Condition By Recorded Date Or Birth":
  Last([Condition] C
    sort by Coalesce(recordedDate, ToDateTime(Patient.birthDate)))
