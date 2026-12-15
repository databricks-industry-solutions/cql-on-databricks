library FhirChoiceParamProfiles version '1.0.0'

// LANG-CHOICE-MODEL, LANG-FUNCTION: a choice element read through a fluent function's parameter typed as a choice of
// two Condition profiles, called on an alias over a union of their retrieves. HL7 CQL 1.5.3 Author's Guide, Libraries,
// Functions: the argument is a resource of either profile, so `C.onset` is that resource's `onset[x]`, read from its
// typed slots (FHIR R4, Condition.onset[x]).
//
// DATA (`data/qicore-constructs/Condition.ndjson`):
//   co1: an encounter diagnosis with onset 2026-02-02T08:00 (dateTime), a problem with onset 2025-12-01 to 12-05
//        (Period), both active
//   co2: a problem with onset "childhood" (string), resolved
//   co3: none
//   Onsets:           co1 {2026-02-02T08:00, 2025-12-01T00:00}   co2 {null}   co3 {}
//   Statuses:         co1 {active}   co2 {resolved}
//   Earliest Onset:   co1 2025-12-01T00:00   co2 null
//   Onsets Of Defines: as Onsets, over a union of two defines   Onsets After 2025: co1 {co1-d, co1-p}
//   ap1: a problem from 2026-03-01 to 04-01; ap2: an encounter diagnosis from 2024-01-01 to 06-01; ap3: a problem
//        over 2025-12-01 to 12-05 that abated on 2026-01-10 (all in "Active Dx")
//   Active:           ap1 true   ap2 false   ap3 true   co1 false   (a condition whose prevalence, from its onset to
//                     its abatement, overlaps the measurement period, through two levels of fluent functions over a
//                     choice of profiles written with quoted names)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Dx": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'
valueset "Active Dx": 'http://example.org/fhir/ValueSet/cql-test-active-dx'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define fluent function onsetStart(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  start of C.onset.asInterval()

define fluent function status(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  C.clinicalStatus.codes[0].code

define "Onsets":
  ([ConditionEncounterDiagnosis: "Dx"] union [ConditionProblemsHealthConcerns: "Dx"]) X
    return X.onsetStart()

define "Statuses":
  ([ConditionEncounterDiagnosis: "Dx"] union [ConditionProblemsHealthConcerns: "Dx"]) X
    return X.status()

define "Encounter Diagnoses":
  [ConditionEncounterDiagnosis: "Dx"]

define "Problems":
  [ConditionProblemsHealthConcerns: "Dx"] P where P.clinicalStatus is not null

define "Onsets Of Defines":
  ("Encounter Diagnoses" union "Problems") X
    return X.onsetStart()

define "Onsets After 2025":
  ("Encounter Diagnoses" union "Problems") X
    where X.onsetStart() after @2025-06-01T00:00:00.000Z
    return X.id

define "Earliest Onset":
  Min(([ConditionEncounterDiagnosis: "Dx"] union [ConditionProblemsHealthConcerns: "Dx"]) X
    return X.onsetStart())

// A choice-to-interval helper of the shared-library style, with a `Timing` arm whose branch is a `Message`.
define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Timing then Message(null as Interval<DateTime>, true, 'NOT_SUPPORTED', 'Error',
      'An interval from a Timing value is not supported')
    else null as Interval<DateTime>
  end

define fluent function abatementInterval(C Choice<"ConditionEncounterDiagnosis", "ConditionProblemsHealthConcerns">):
  C.abatement.toInterval()

define fluent function prevalence(C Choice<"ConditionEncounterDiagnosis", "ConditionProblemsHealthConcerns">):
  Interval[start of C.onset.toInterval(), end of C.abatementInterval()]

define fluent function activeDuring(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  C.prevalence() overlaps "Measurement Period"

define "Active":
  exists (([ConditionEncounterDiagnosis: "Active Dx"] union [ConditionProblemsHealthConcerns: "Active Dx"]) X
    where X.activeDuring())
