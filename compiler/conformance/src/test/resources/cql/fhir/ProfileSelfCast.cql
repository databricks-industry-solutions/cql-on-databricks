library ProfileSelfCast version '1.0.0'

// LANG-RETRIEVE-PROFILE, LANG-CHOICE-RESOURCE: a QI-Core profile cast to its own type before a property is read. An `as` to the
// type the operand already has is the operand.
//
// DATA (`data/fhir-coverage/`): cv-psc-value has a screening assessment Observation with a valueQuantity,
// cv-psc-none has one with no value.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

// A. A QI-Core profile cast to its own type before a property is read.
define "Assessments With Value":
  [ObservationScreeningAssessment] O
    where (O as ObservationScreeningAssessment).value is not null

// B. For contrast: the same property read with no cast.
define "Assessments With Value Uncast":
  [ObservationScreeningAssessment] O
    where O.value is not null

// The value read through the cast.
define "Assessment Values":
  [ObservationScreeningAssessment] O
    return (O as ObservationScreeningAssessment).value as Quantity
