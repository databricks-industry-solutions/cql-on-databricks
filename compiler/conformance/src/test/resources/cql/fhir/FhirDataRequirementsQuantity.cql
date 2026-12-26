library FhirDataRequirementsQuantity version '1.0.0'

// EMIT-DESCRIBE-DATA-REQUIREMENTS: FHIRHelpers ToQuantity reads the comparator, system, code and unit of a FHIR
// quantity. So a FHIR quantity passed as a System.Quantity is read whole, even when only its unit and value are used.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function daysOf(Supply System.Quantity):
  case Supply.unit
    when 'd' then Supply.value
    when 'wk' then Supply.value * 7
    else null as Decimal
  end

define "Supply Days":
  [MedicationRequest] R return daysOf(R.dispenseRequest.expectedSupplyDuration)
