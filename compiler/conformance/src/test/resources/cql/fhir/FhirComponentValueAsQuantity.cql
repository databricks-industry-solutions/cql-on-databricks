library FhirComponentValueAsQuantity version '1.0.0'

// LANG-CHOICE-MODEL, LANG-QUANTITY: a component's value, `as Quantity` under the FHIR model, returned whole from a
// query over the components and compared with a System Quantity, as the blood pressure study in the examples reads it.
// The value is a FHIR Quantity, which the comparison converts with FHIRHelpers' ToQuantity.
// o1's component is 120 mm[Hg] (p1) and o3's is 135 mm[Hg] (p2). p3's Observations have no component, so its value is
// null and the comparison is null.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Systolic":
  First([Observation] O
    where exists O.component
    return First(O.component C
      where C.code ~ Code { system: 'http://loinc.org', code: '8480-6' }
      return C.value as Quantity))

define "Systolic Below 130":
  "Systolic" < 130 'mm[Hg]'
