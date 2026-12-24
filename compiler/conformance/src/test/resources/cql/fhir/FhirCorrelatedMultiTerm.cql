library FhirCorrelatedMultiTerm version '1.0.0'

// LANG-QUERY-WITH, LANG-QUERY: a correlated `with`, `exists` and `Last(...)` whose condition has two or more
// terms that read only one alias. HL7 CQL 1.5.3 Author's Guide, Queries, Relationships: a `with` keeps a source row
// when the `such that` condition is true for some related row. Each term here reads only the outer alias `O`, or
// only the inner alias, beside one term that reads both.
//
// DATA (`data/qicore-measure-forms/`):
//   ct1: an active order inside a finished visit, 120 min before its end
//   ct2: the same with intent original-order        ct3: the same with status revoked
//   ct4: the order's visit is in progress; another finished visit has no order
//   ct5: visit v1 with qualifying orders 08:30 and 09:00 (end 14:00), a plan at 13:00 and a revoked order at 13:30;
//        visit v2 with a qualifying order 30 min before its end
//   ct6: v1 with its order 241 min before the end, v2 with its order 240 min before the end
//   ct7: a visit with no order
//   Two Inner Terms:            ct1 ct5 ct6 true; ct2 ct3 ct4 ct7 false
//   Two Inner Terms In Exists:  ct1 ct2 ct5 ct6 true; ct3 ct4 ct7 false
//   Late Orders:                ct5 {ct5-v1}, ct6 {ct6-v1}, every other patient {}
//   Visits With An Order:       ct1 {ct1-v}, ct5 {ct5-v1, ct5-v2}, ct6 {ct6-v1, ct6-v2}, every other patient {}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'
valueset "Order": 'http://example.org/fhir/ValueSet/cql-test-mf-order'

context Patient

define "Visits":
  [Encounter: "Visit"] E where E.status = 'finished'

define "Two Inner Terms":
  exists ([ServiceRequest: "Order"] O
    with "Visits" E such that O.authoredOn during E.period
      and O.status in { 'active', 'completed' }
      and O.intent = 'order')

define "Two Inner Terms In Exists":
  exists ([ServiceRequest: "Order"] O
    where exists ("Visits" E where O.authoredOn during E.period
      and O.status in { 'active', 'completed' }
      and O.intent in { 'order', 'original-order' }))

define fluent function hasOrderIn(E Encounter):
  exists ([ServiceRequest: "Order"] O
    where O.authoredOn during E.period
      and O.status in { 'active', 'completed' }
      and O.intent = 'order')

define "Visits With An Order":
  "Visits" E where E.hasOrderIn()

define fluent function lastOrderTime(E Encounter):
  Last([ServiceRequest: "Order"] O
    where O.authoredOn during E.period and O.intent = 'order' and O.status in { 'active', 'completed' }
    return O.authoredOn
    sort ascending)

define "Late Orders":
  [Encounter] E where E.lastOrderTime() 241 minutes or more before end of E.period
