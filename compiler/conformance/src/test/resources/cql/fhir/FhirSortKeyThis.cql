library FhirSortKeyThis version '1.0.0'

// A sort key that calls a fluent function on `$this`, the element being sorted (LANG-QUERY-SORT). HL7 CQL 1.5.3
// Author's Guide, Queries, Sorting: a sort key may be any expression of the element.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

// The key is a CQL DateTime: the reference cannot order raw FHIR dateTime values.
define fluent function recordedOn(condition Condition):
  FHIRHelpers.ToDateTime(condition.recordedDate)

define "Last Condition Recorded":
  Last([Condition] C sort by $this.recordedOn())

define "Conditions By Recorded Date Descending":
  [Condition] C
    return C.id
    sort by $this desc
