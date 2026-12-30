/*
@description: The payer category of each patient in the ![](<#Measurement Period>) measurement period: Medicaid, Medicare, Commercial, or Other or none.
@intent: One definition of payer category, so the measures that split their results by payer agree on each patient's category. Written for this repository. Not taken from a published measure.
@guidance: Every patient gets exactly one category. When a patient has more than one active coverage in the period, Medicaid wins, then Medicare, then commercial.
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
@description: A coverage that meets all of these:
@include:
  - the coverage is [active](#L2)
  - its period [overlaps](#L3) the ![](<#Measurement Period>) measurement period
@guidance: Overlap is checked by time, not by day. A coverage that ends before the period starts does not count. The run finds ![](<#Coverage In Period?unit=records>) coverages.
*/
define "Coverage In Period":
  [Coverage] Plan
    where Plan.status = 'active'
      and Plan.period overlaps "Measurement Period"

/*
@description: Each patient gets exactly one category. The first of these that applies sets it:
  - `Medicaid` when a [coverage in the period](<#Coverage In Period>) has a [Medicaid payer](<#Medicaid Payer>) type
  - otherwise `Medicare` when a coverage in the period has a [Medicare payer](<#Medicare Payer>) [type](#L3)
  - otherwise `Commercial` when a coverage in the period has a [commercial payer](<#Commercial Payer>) [type](#L4)
  - otherwise `Other or none`
@guidance: The four categories cover every patient, so the run counts ![](#Payer) patients, each with one of them.
*/
define "Payer":
  case
    when exists ("Coverage In Period" Plan where Plan.type in "Medicaid Payer") then 'Medicaid'
    when exists ("Coverage In Period" Plan where Plan.type in "Medicare Payer") then 'Medicare'
    when exists ("Coverage In Period" Plan where Plan.type in "Commercial Payer") then 'Commercial'
    else 'Other or none'
  end
