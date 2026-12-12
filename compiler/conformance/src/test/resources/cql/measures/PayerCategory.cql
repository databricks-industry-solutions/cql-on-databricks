/*
@description: The patient's payer category in the measurement period, for stratifying the larger example measures.
@intent: One definition of payer category. Written for this repository; not derived from any published measure
  library.
@scope: QI-Core 6.0.0 Coverage, typed with the Source of Payment Typology.
@guidance: When a patient has more than one active coverage in the period, Medicaid wins, then Medicare, then
  commercial.
*/
library PayerCategory version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Medicaid Payer": 'http://example.org/fhir/ValueSet/medicaid-payer'
valueset "Medicare Payer": 'http://example.org/fhir/ValueSet/medicare-payer'
valueset "Commercial Payer": 'http://example.org/fhir/ValueSet/commercial-payer'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: Active coverage that overlaps the measurement period.
*/
define "Coverage In Period":
  [Coverage] Plan
    where Plan.status = 'active'
      and Plan.period overlaps "Measurement Period"

/*
@description: The patient's payer category: Medicaid, Medicare, Commercial, or Other or none.
*/
define "Payer":
  case
    when exists ("Coverage In Period" Plan where Plan.type in "Medicaid Payer") then 'Medicaid'
    when exists ("Coverage In Period" Plan where Plan.type in "Medicare Payer") then 'Medicare'
    when exists ("Coverage In Period" Plan where Plan.type in "Commercial Payer") then 'Commercial'
    else 'Other or none'
  end
