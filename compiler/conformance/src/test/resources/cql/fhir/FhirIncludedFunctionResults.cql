library FhirIncludedFunctionResults version '1.0.0'

// LANG-FUNCTION, LANG-QUERY-LET, LANG-INTERVAL, LANG-CHOICE-MODEL: the forms of FhirFunctionResultTiming,
// FhirChoiceParamProfiles and FhirSingletonUnionCode with the fluent functions in an included library. HL7 CQL 1.5.3
// Author's Guide, Libraries: a function of an included library is called as one of this library, and its result has
// its body's type.
//
// DATA: as those fixtures (ft*, co*, sc* in `data/qicore-constructs/`).
//   Early Findings, Soon After, Findings During Hospitalization, Surgeries During Hospitalization: as
//   FhirFunctionResultTiming
//   Onsets: as FhirChoiceParamProfiles   Visits For Dx: as FhirSingletonUnionCode
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include FhirTimingHelpersLib version '1.0.0' called Helpers

valueset "Skin Finding": 'http://example.org/fhir/ValueSet/cql-test-skin-finding'
valueset "Surgery": 'http://example.org/fhir/ValueSet/cql-test-surgery'
valueset "Dx": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'

context Patient

define "Early Findings":
  [Encounter] E
    let S: E.stay()
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() starts during Interval[start of S, start of S + 72 hours]
    return E.id

define "Soon After":
  [Encounter] E
    with [Procedure: "Surgery"] P
      such that start of P.performed.asInterval() 3 days or less after start of E.stay()
    return E.id

define "Findings During Hospitalization":
  [Encounter] E
    with [ObservationClinicalResult: "Skin Finding"] O
      such that O.effective.asInterval() starts during E.hospitalization()
    return E.id

define "Surgeries During Hospitalization":
  [Encounter] E
    with [Procedure: "Surgery"] P
      such that P.performed.asInterval() during E.hospitalization()
    return E.id

define "Onsets":
  ([ConditionEncounterDiagnosis: "Dx"] union [ConditionProblemsHealthConcerns: "Dx"]) X
    return X.onsetStart()

define "Visits For Dx":
  [Encounter] E
    where E.reasonCondition().code in "Dx" or E.reasonCode in "Dx"
    return E.id
