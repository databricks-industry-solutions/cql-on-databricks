library FhirSortKeyFunctionReadsPatient version '1.0.0'

// LANG-QUERY-SORT: a sort key that calls a fluent function whose body reads `Patient`. HL7 CQL 1.5.3 Author's Guide,
// Queries, Sort: a sort expression may be any expression of the element, and the context resource is in scope.
//
// DATA (`data/fhir/`): conditions with recorded dates; most patients have a birth date.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function sinceBirth(condition FHIR.Condition):
  Interval[ToDateTime(Patient.birthDate), condition.recordedDate]

define "Latest Condition By Span":
  First([Condition] C where C.recordedDate is not null sort by end of $this.sinceBirth() desc).id

define "Earliest Condition By Span Start":
  First([Condition] C where C.recordedDate is not null sort by start of $this.sinceBirth(), end of $this.sinceBirth()).id
