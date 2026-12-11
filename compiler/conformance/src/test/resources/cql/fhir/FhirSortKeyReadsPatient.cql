library FhirSortKeyReadsPatient version '1.0.0'

// Gap (LANG-QUERY-SORT): a sort key that reads the Patient fails at lowering with an unresolved reference to
// `Patient`. HL7 CQL 1.5.3 Author's Guide, Queries, Sorting: a sort key may be any expression of the element. The
// larger example measures sort results by a time that, for an age-valued onset, is computed from the birth date.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Last Condition By Recorded Date Or Birth":
  Last([Condition] C
    sort by Coalesce(recordedDate, ToDateTime(Patient.birthDate)))
