library UsCoreProfile version '1.0.0'

// DATA-MODEL-SCHEMA, LANG-FHIRHELPERS-FROM-CONTENT: `value` of a US Core vital-sign profile that QI-Core 6.0.0 uses
// (USCoreBodyHeightProfile), and its other elements.
//
// DATA (`data/fhir-coverage/`): cv-us-final has a final body height of 170 cm in the Measurement Period,
// cv-us-amended an amended one of 160 cm, cv-us-prelim a preliminary one, and cv-us-novalue one with no value.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

define "Heights": [USCoreBodyHeightProfile]

define "Heights With Value": [USCoreBodyHeightProfile] H where H.value is not null

define "Height Values": [USCoreBodyHeightProfile] H return H.value

define "Heights Over 165 cm": [USCoreBodyHeightProfile] H where H.value > 165 'cm'

define "Final Heights": [USCoreBodyHeightProfile] H where H.status in { 'final', 'amended' }

define fluent function finalOnly(Heights List<USCoreBodyHeightProfile>):
  Heights H where H.status in { 'final', 'amended' }

define "Final Heights By Function": ([USCoreBodyHeightProfile]).finalOnly()

define "Heights In Period":
  [USCoreBodyHeightProfile] H where (H.effective as DateTime) during "Measurement Period"
