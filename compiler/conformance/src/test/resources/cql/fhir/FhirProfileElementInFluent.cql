library FhirProfileElementInFluent version '1.0.0'

// LANG-QUERY, LANG-CHOICE-MODEL: a list property (`category`) read inside a fluent function called on an alias over
// one QI-Core profile, and a `verificationStatus ~ <code>` comparison inside a fluent function called on a `with`
// alias over a union of two Condition profiles. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: an argument
// binds to a parameter of a choice type that includes the argument's type.
//
// DATA (`data/qicore-constructs/Condition.ndjson`, `Encounter.ndjson`):
//   up1: encounter diagnosis up1-d (confirmed, recorded 2026-02-01), problem up1-p (problem-list-item, unconfirmed)
//   up2: problem up2-p (problem-list-item, confirmed, recorded 2026-03-01), diagnosis up2-d (unconfirmed)
//   up1-v visit 2026-02-01, up2-v visit 2026-03-01
//   Listed Problems:            up1 {up1-p}   up2 {up2-p}
//   Visits With A Confirmed:    up1 {up1-v}   up2 {up2-v}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "CqlTest": 'http://example.org/fhir/CodeSystem/cql-test'

code "Problem List Item": 'problem-list-item' from "CqlTest"
code "Confirmed": 'confirmed' from "CqlTest"

context Patient

define fluent function isListed(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  exists (C.category K where K ~ "Problem List Item")

define fluent function isConfirmed(C Choice<ConditionEncounterDiagnosis, ConditionProblemsHealthConcerns>):
  C.verificationStatus ~ "Confirmed"

define "Listed Problems":
  [ConditionProblemsHealthConcerns] P where P.isListed() return P.id

define "Visits With A Confirmed":
  [Encounter] E
    with ([ConditionEncounterDiagnosis] union [ConditionProblemsHealthConcerns]) C
      such that C.isConfirmed() and C.recordedDate during day of E.period
    return E.id
