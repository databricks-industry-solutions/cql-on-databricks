library ChoiceBranchCodings version '1.0.0'

// LANG-CHOICE-MODEL, LANG-FUNCTION: a fluent function over a choice of two resource types and a list of visits, called
// with a union of two retrieves of one of the types, whose `is` branch for the other type is never taken. The branch
// tests a coding element with `is null or ~` and reads two more elements of the type it names.
//
// DATA (`data/qicore-constructs/`): the oa* patients (problems with an onset dateTime and one visit each) and cs1
// (problems with an onset dateTime, a period and none, and one visit).
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "AllergyVerification": 'http://terminology.hl7.org/CodeSystem/allergyintolerance-verification'
code "Confirmed": 'confirmed' from "AllergyVerification"

valueset "Code A": 'http://example.org/fhir/ValueSet/cql-test-code-a'
valueset "Onset Diagnosis": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Interval<Quantity> then Interval[Patient.birthDate + (choice.low as Quantity), Patient.birthDate + (choice.high as Quantity) + 1 year)
    else null as Interval<DateTime>
  end

define fluent function seenDuringAny(Event Choice<AllergyIntolerance, ConditionProblemsHealthConcerns>, Visits List<Encounter>):
  AnyTrue(Visits V
    return case
      when Event is AllergyIntolerance then
        (Event.verificationStatus is null or Event.verificationStatus ~ "Confirmed")
          and (Event.onset.toInterval() overlaps V.period or Event.lastOccurrence during V.period)
      when Event is ConditionProblemsHealthConcerns then Event.onset.toInterval() overlaps V.period
      else false
    end)

// A. The reported shape: the union of two Condition retrieves, each tested against every visit.
define "Problems Seen During A Visit":
  ([ConditionProblemsHealthConcerns: "Onset Diagnosis"] union [ConditionProblemsHealthConcerns: "Code A"]) P
    where P.seenDuringAny([Encounter])

// B. A union of the two Condition profiles, so the element is itself a choice when it reaches the function.
define "Diagnoses Seen During A Visit":
  ([ConditionEncounterDiagnosis: "Onset Diagnosis"] union [ConditionProblemsHealthConcerns: "Onset Diagnosis"]) P
    where P.seenDuringAny([Encounter])

define fluent function seenDuringAnyIf(Event Choice<AllergyIntolerance, ConditionProblemsHealthConcerns>, Visits List<Encounter>):
  AnyTrue(Visits V
    return if Event is AllergyIntolerance
      then (Event.verificationStatus is null or Event.verificationStatus ~ "Confirmed")
        and (Event.onset.toInterval() overlaps V.period or Event.lastOccurrence during V.period)
      else Event.onset.toInterval() overlaps V.period)

define fluent function seenDuringAnyExists(Event Choice<AllergyIntolerance, ConditionProblemsHealthConcerns>, Visits List<Encounter>):
  exists (Visits V
    where case
      when Event is AllergyIntolerance then
        (Event.verificationStatus is null or Event.verificationStatus ~ "Confirmed")
          and (Event.onset.toInterval() overlaps V.period or Event.lastOccurrence during V.period)
      else Event.onset.toInterval() overlaps V.period
    end)

// C. The branch as an if.
define "Problems Seen During A Visit By If":
  ([ConditionProblemsHealthConcerns: "Onset Diagnosis"] union [ConditionProblemsHealthConcerns: "Code A"]) P
    where P.seenDuringAnyIf([Encounter])

// D. The visits read with exists and a where.
define "Problems Seen During A Visit By Exists":
  ([ConditionProblemsHealthConcerns: "Onset Diagnosis"] union [ConditionProblemsHealthConcerns: "Code A"]) P
    where P.seenDuringAnyExists([Encounter])

// E. The function's result returned, not filtered on.
define "Problem Visit Flags":
  ([ConditionProblemsHealthConcerns: "Onset Diagnosis"] union [ConditionProblemsHealthConcerns: "Code A"]) P
    return P.seenDuringAny([Encounter])
