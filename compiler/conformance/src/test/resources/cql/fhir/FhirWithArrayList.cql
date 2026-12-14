library FhirWithArrayList version '1.0.0'

// LANG-QUERY-WITH: `with` and `without` over a define that holds a filtered query, in a define, inside a fluent
// function and inside a nested query; and over a `return all` list of dates. HL7 CQL 1.5.3 Author's Guide, Queries,
// Relationships: a related source is any list; its elements need not be resources.
//
// DATA (`data/qicore-constructs/Procedure.ndjson`, `Encounter.ndjson`):
//   wa1: therapies 2026-02-02 (completed) and 2026-03-03 (stopped); visits 2026-02-01 to 02-05 and 2026-03-01 to 03-05
//   wa2: a therapy 2026-06-06 (completed); a visit 2026-07-01 to 07-02
//   wa3: none
//   Visits With Therapy:         wa1 {wa1-v1}   wa2 {}
//   Visits Without Therapy:      wa1 {wa1-v2}   wa2 {wa2-v}
//   Visit Has Therapy:           wa1 {true, false}   wa2 {false}   (the fluent function, per visit)
//   Any Visit With Therapy:      wa1 true   wa2 false
//   Visits On A Start:           wa1 {wa1-v1, wa1-v2}   wa2 {}   (any therapy's start, completed or not)
//   Visits Without A Start:      wa1 {}   wa2 {wa2-v}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Therapy": 'http://example.org/fhir/ValueSet/cql-test-therapy'

context Patient

define fluent function asInterval(choice Choice<DateTime, Interval<DateTime>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Starts":
  [Procedure: "Therapy"] P where P.status = 'completed'

define "Start Dates":
  [Procedure: "Therapy"] P return all start of P.performed.asInterval()

define fluent function hasTherapy(V Encounter):
  (V X with "Starts" S such that S.performed.asInterval() during X.period) is not null

define "Visits With Therapy":
  [Encounter] E with "Starts" S such that S.performed.asInterval() during E.period return E.id

define "Visits Without Therapy":
  [Encounter] E without "Starts" S such that S.performed.asInterval() during E.period return E.id

define "Visit Has Therapy":
  [Encounter] E return all E.hasTherapy()

define "Any Visit With Therapy":
  exists ([Encounter] E where exists ([Encounter] F with "Starts" S such that S.performed.asInterval() during F.period
    where F.id = E.id))

define "Visits On A Start":
  [Encounter] E with "Start Dates" D such that D during E.period return E.id

define "Visits Without A Start":
  [Encounter] E without "Start Dates" D such that D during E.period return E.id
