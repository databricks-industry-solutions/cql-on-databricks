library FhirMessageNullBranch version '1.0.0'

// LANG-QUANTITY, LANG-FUNCTION: a helper whose error branch is `Message(null, true, ...)`, an untyped null, read for a
// field, and `Sum` over the Decimals a fluent function returns from `convert` to days and `Coalesce` arithmetic. HL7
// CQL 1.5.3 CQL Reference, Nullological Operators, Message: it returns its source, here null, so the helper's result is
// null on that branch and the read of its `value` is null; Aggregate Functions, Sum: the sum of the non-null elements.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`):
//   mn1: requests with supply durations of 30 days and 2 weeks
//   mn2: a request with 60 tablets at 2 a day and no supply duration
//   mn3: none
//   Supply Days:        mn1 {30, 14}   mn2 {null}
//   Total Days:         mn1 44         mn2 30   mn3 null
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy Medication": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'

context Patient

define function inDays(Q Quantity):
  if Q is null then null
  else if Q.unit in { 'd', 'day', 'days' } then Q
  else if Q.unit in { 'wk', 'week', 'weeks' } then Quantity { value: Q.value * 7, unit: 'd' }
  else Message(null, true, 'E1', 'Error', 'bad unit')

define fluent function daysSupplied(M MedicationRequest):
  Coalesce(
    (convert M.dispenseRequest.expectedSupplyDuration to 'd').value,
    M.dispenseRequest.quantity.value / (First(First(M.dosageInstruction).doseAndRate).dose as Quantity).value
      / First(M.dosageInstruction).timing.repeat.frequency)

define "Supply Days":
  [MedicationRequest: "Therapy Medication"] M return all inDays(M.dispenseRequest.expectedSupplyDuration).value

define "Total Days":
  Sum([MedicationRequest: "Therapy Medication"] M return all M.daysSupplied())

define "Converted Supplies":
  [MedicationRequest: "Therapy Medication"] M return all (convert M.dispenseRequest.expectedSupplyDuration to 'd')

define "Days Supplied Each":
  [MedicationRequest: "Therapy Medication"] M return all M.daysSupplied()

define "Supply Units":
  [MedicationRequest: "Therapy Medication"] M return all M.dispenseRequest.expectedSupplyDuration.unit
