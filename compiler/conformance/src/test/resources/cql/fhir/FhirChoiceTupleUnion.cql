library FhirChoiceTupleUnion version '1.0.0'

// LANG-CHOICE, LANG-LIST: `is DateTime` inside a fluent function on a tuple element filled from two resources' choice
// elements (MedicationAdministration.effective[x], Procedure.performed[x]) in a union of tuple-returning queries. HL7
// CQL 1.5.3 Author's Guide, Queries: a union of lists of tuples is a list of tuples whose elements have the types of
// the arms joined, so `effective` is a choice of the two elements' types and `is DateTime` tests the value it holds.
//
// DATA (`data/qicore-constructs/MedicationAdministration.ndjson`, `Procedure.ndjson`): the tu* patients.
//   tu1: an administration at 2026-04-01T10:00; tu2: a procedure over 2026-05-01T10:00 to 11:00; tu3: an
//   administration over 2025-12-31T23:00 to 2026-01-01T01:00 and a procedure at 2025-06-01T10:00
//   Given Or Done: every administration and procedure, as `{ id, effective }`
//   In Window:     the ids whose effective time is during the measurement period (2026)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Thrombolytic": 'http://example.org/fhir/ValueSet/cql-test-thrombolytic'
valueset "Thrombolysis": 'http://example.org/fhir/ValueSet/cql-test-thrombolysis'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Given Or Done":
  ([MedicationAdministration: "Thrombolytic"] A return Tuple { id: A.id, effective: A.effective })
    union ([Procedure: "Thrombolysis"] P return Tuple { id: P.id, effective: P.performed })

define "In Window":
  "Given Or Done" X
    where X.effective.asInterval() during "Measurement Period"
    return X.id
