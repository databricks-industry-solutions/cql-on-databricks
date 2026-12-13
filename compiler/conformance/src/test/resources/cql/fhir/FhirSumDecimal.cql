library FhirSumDecimal version '1.0.0'

// LANG-AGGREGATE-FUNCTIONS: `Sum` over a list of Decimals. HL7 CQL 1.5.3 Reference, Aggregate Functions, Sum: the sum of the
// non-null elements, null when there are none.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`):
//   sd1: requests for 30 days and 15.5 days
//   sd2: one request with no expected supply duration
//   Total Supply Days:  sd1 45.5   sd2 null   others null (no request) or the sum of theirs
//   Total Supply Days Via Function: as Total Supply Days (a fluent function written as a query over one request)
//   Constant Sum:       3.75
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function supplyDays(R MedicationRequest):
  R X
    let Supply: X.dispenseRequest.expectedSupplyDuration
    return Supply.value

define "Supply Days":
  [MedicationRequest] M return M.dispenseRequest.expectedSupplyDuration.value

define "Total Supply Days":
  Sum("Supply Days")

define "Total Supply Days Inline":
  Sum([MedicationRequest] M return M.dispenseRequest.expectedSupplyDuration.value)

define "Constant Sum":
  Sum({ 1.5, 2.25, null as Decimal })

define "Total Supply Days Via Function":
  Sum([MedicationRequest] M return M.supplyDays())
