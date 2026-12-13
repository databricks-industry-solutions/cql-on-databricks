library FhirRaceEthnicity version '1.0.0'

// DATA-MODEL-SCHEMA: QICore 6.0.0 `Patient.race` and `Patient.ethnicity` are the US Core race and ethnicity
// extensions, each with sub-extensions `ombCategory`, `detailed` and `text`. The QICore model info gives each
// sub-element its type, so it is read from the typed `value[x]` slot of the sub-extension with that url.
//
// DATA (`data/qicore/Patient.ndjson`, codes in the synthetic cql-test system):
//   ab1: race ombCategory race-a and race-b, detailed race-a-1, text "Race A and B"; ethnicity ombCategory
//        ethnicity-a, text "Ethnicity A"
//   ab2: race text "Declined" only
//   ab3: ethnicity ombCategory ethnicity-b, detailed ethnicity-b-1 and ethnicity-b-2, text "Ethnicity B"
//   every other patient: no race and no ethnicity
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Race":
  Patient.race R
    return Tuple { codes: R.ombCategory union R.detailed, display: R.text }

define "Ethnicity":
  Patient.ethnicity E
    return Tuple { codes: { E.ombCategory } union E.detailed, display: E.text }

define "Race Text": Patient.race.text
