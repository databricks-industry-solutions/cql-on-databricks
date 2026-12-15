library FhirWithSingletonDefine version '1.0.0'

// LANG-QUERY-WITH: `with` over a define that holds one element (`First` of a sorted query), inside `exists`, with a
// timing phrase at day precision. HL7 CQL 1.5.3 Author's Guide, Queries, Relationships: a single value as a related
// source is a list of that value, so `with "First B" B such that ...` keeps the rows the first B satisfies.
//
// DATA (`data/qicore-constructs/Condition.ndjson`): the wb* patients.
//   wb1: A from 2026-01-10, B from 2026-06-01 and 2027-03-01; wb2: A from 2026-01-10, B from 2027-06-01; wb3: A only;
//   wb4: A from 2026-01-10, B from 2025-12-01 and 2026-02-01
//   A Then B: true when the first B starts within a year on or after the day A starts (wb1)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Problem A": 'http://example.org/fhir/ValueSet/cql-test-problem-a'
valueset "Problem B": 'http://example.org/fhir/ValueSet/cql-test-problem-b'

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "First B":
  First([ConditionProblemsHealthConcerns: "Problem B"] C sort by start of onset.asInterval())

define "A Then B":
  exists ([ConditionProblemsHealthConcerns: "Problem A"] A
    with "First B" B
      such that B.onset.asInterval() starts 1 year or less on or after day of start of A.onset.asInterval())
