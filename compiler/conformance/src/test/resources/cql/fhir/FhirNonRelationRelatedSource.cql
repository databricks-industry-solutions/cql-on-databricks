library FhirNonRelationRelatedSource version '1.0.0'

// LANG-QUERY-WITH: the related source of `with` and `without` is a define that picks one element, a query over the
// union of two defines written as names, and a define written that way. HL7 CQL 1.5.3 Author's Guide, Queries,
// Relationships: a related source is any expression of list type, and a single value is promoted to a list of it
// (CQL Reference, Type Conversion, implicit list promotion of `with` sources is the translator's).
//
// DATA (`data/qicore-constructs/Procedure.ndjson`, `Encounter.ndjson`):
//   nr1: exams ended 2026-01-10 and 2026-03-10 (completed), a surgery 2026-02-05 (completed); visits 2026-02-01
//        to 02-10 and 2026-04-01 to 04-02
//   nr2: an exam 2026-05-05 (in progress); a visit 2026-05-04 to 05-06
//   nr3: none
//   Visits After Latest Exam:   nr1 {nr1-v2}   others {}
//   Visits With Either:         nr1 {nr1-v1}   nr2 {}  (a completed exam or surgery during the visit)
//   Visits With Either Define:  as Visits With Either
//   Visits Without Either:      nr1 {nr1-v2}   nr2 {nr2-v}
//   Visits With Any Of Five:    as Visits With Either, over a union of five filtered procedure queries
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Exam": 'http://example.org/fhir/ValueSet/cql-test-exam'
valueset "Surgery": 'http://example.org/fhir/ValueSet/cql-test-surgery'
valueset "Counseling": 'http://example.org/fhir/ValueSet/cql-test-counseling'
valueset "Thrombolysis": 'http://example.org/fhir/ValueSet/cql-test-thrombolysis'
valueset "Therapy": 'http://example.org/fhir/ValueSet/cql-test-therapy'

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Latest Exam":
  Last([Procedure: "Exam"] P where P.status = 'completed' sort by end of performed.asInterval())

define "Visits After Latest Exam":
  [Encounter] E
    with "Latest Exam" X such that end of X.performed.asInterval() before start of E.period
    return E.id

define "Exams":
  [Procedure: "Exam"]

define "Surgeries":
  [Procedure: "Surgery"]

define "Visits With Either":
  [Encounter] E
    with (("Exams" union "Surgeries") U where U.status = 'completed') X
      such that X.performed.asInterval() during E.period
    return E.id

define "Completed Either":
  ("Exams" union "Surgeries") U where U.status = 'completed'

define "Visits With Either Define":
  [Encounter] E
    with "Completed Either" X such that X.performed.asInterval() during E.period
    return E.id

define "Visits Without Either":
  [Encounter] E
    without "Completed Either" X such that X.performed.asInterval() during E.period
    return E.id

define "Visits With Any Of Five":
  [Encounter] E
    with (([Procedure: "Exam"] P1 where P1.status = 'completed')
      union ([Procedure: "Surgery"] P2 where P2.status = 'completed')
      union ([Procedure: "Counseling"] P3 where P3.status = 'completed')
      union ([Procedure: "Thrombolysis"] P4 where P4.status = 'completed')
      union ([Procedure: "Therapy"] P5 where P5.status = 'completed')) X
      such that X.performed.asInterval() during E.period
    return E.id
