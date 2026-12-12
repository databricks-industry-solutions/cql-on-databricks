library FhirNestedChoiceDose version '1.0.0'

// A FHIR choice element (`Dosage.doseAndRate.dose[x]`, a Range or a Quantity) read through `let` bindings and cast
// to each of its types (LANG-CHOICE-MODEL). HL7 CQL 1.5.3 Reference, Type Operators, As: a cast to a type the value
// is not of is null. FHIR R4, Dosage: `dose[x]` is a Range or a SimpleQuantity.
//
// DATA (`data/qicore/MedicationRequest.ndjson`): q1 a dose quantity of 2, q2 a dose range of 1 to 3, q3 no dosage.

using QICore version '6.0.0'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function dose(Request MedicationRequest):
  Request R
    let
      Dosage: First(R.dosageInstruction),
      DoseAndRate: First(Dosage.doseAndRate),
      Dose: Coalesce(end of (DoseAndRate.dose as Interval<Quantity>), DoseAndRate.dose as Quantity)
    return Dose.value

define "Dose Per Order":
  [MedicationRequest] M
    return M.dose()                                                                                  // q1 2, q2 3, q3 null
