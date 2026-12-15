library FhirChoiceIsNarrow version '1.0.0'

// LANG-CHOICE-MODEL, LANG-FUNCTION: an element read off a fluent parameter typed as a choice of two resource types, in
// the branch of a `case` whose `is` test picks the type that has the element. HL7 CQL 1.5.3 Author's Guide, Libraries,
// Functions: the argument is a resource of either type, so `P.lastOccurrence` is the AllergyIntolerance's
// `lastOccurrence` and `P.recordedDate` the Condition's (FHIR R4); each is null on the other type.
//
// DATA (`data/qicore-constructs/AllergyIntolerance.ndjson`, `Condition.ndjson`): the an* patients.
//   an1: an allergy last seen 2026-02-01T09:00 and a problem recorded 2025-11-01; an2: an allergy with no last
//   occurrence; an3: a problem recorded 2026-03-05
//   Last Seen: each allergy's last occurrence and each problem's recorded date
//   Allergy Last Seen: each allergy's last occurrence, read through the same kind of parameter bound to an allergy alone
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Allergen": 'http://example.org/fhir/ValueSet/cql-test-allergen'
valueset "Problem": 'http://example.org/fhir/ValueSet/cql-test-problem'

context Patient

define fluent function lastSeen(P Choice<AllergyIntolerance, ConditionProblemsHealthConcerns>):
  case
    when P is AllergyIntolerance then P.lastOccurrence
    when P is ConditionProblemsHealthConcerns then P.recordedDate
    else null as DateTime
  end

define "Last Seen":
  ([AllergyIntolerance: "Allergen"] union [ConditionProblemsHealthConcerns: "Problem"]) X
    return Tuple { id: X.id, seen: X.lastSeen() }

define fluent function lastOccurrenceOf(P Choice<AllergyIntolerance, ConditionProblemsHealthConcerns>):
  if P is AllergyIntolerance then P.lastOccurrence else null

define "Allergy Last Seen":
  [AllergyIntolerance: "Allergen"] X
    return Tuple { id: X.id, seen: X.lastOccurrenceOf() }
