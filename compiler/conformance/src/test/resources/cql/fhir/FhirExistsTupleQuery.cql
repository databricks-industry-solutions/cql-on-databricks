library FhirExistsTupleQuery version '1.0.0'

// LANG-QUERY, LANG-FUNCTION: `exists` over a query that returns a tuple, inside a `where`. The inner query's source is a
// union of two retrieves, and its `where` reads a fluent function of the outer alias twice. HL7 CQL 1.5.3 Reference, List
// Operators, Exists: true when the list has an element, whatever its value.
//
// DATA (`data/qicore-measure-forms/`), an inpatient stay on 2026-06-01 from 10:30, after an emergency visit 08:00 to
// 10:00 (ox4 has none):
//   ox1: an active order of set A at 09:00         ox2: a completed order of set B at 07:30
//   ox3: an order at 06:00, and a procedure at 09:30   ox4: an order at 09:00 and no emergency visit
//   ox5: a plan of set B at 09:00
//   With Oxygen:            ox1 ox2 ox3; With Oxygen Order: ox1 ox2
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'
valueset "Emergency": 'http://example.org/fhir/ValueSet/cql-test-mf-ed'
valueset "Oxygen A": 'http://example.org/fhir/ValueSet/cql-test-mf-oxy-a'
valueset "Oxygen B": 'http://example.org/fhir/ValueSet/cql-test-mf-oxy-b'

context Patient

define fluent function edVisit(TheEncounter Encounter):
  Last([Encounter: "Emergency"] EDVisit
    where EDVisit.status = 'finished'
      and EDVisit.period ends 1 hour or less on or before start of TheEncounter.period
    sort by end of period)

define "Stays": [Encounter: "Visit"] E where E.status = 'finished'

define "With Oxygen Order":
  "Stays" Stay
    where exists (([ServiceRequest: "Oxygen A"] union [ServiceRequest: "Oxygen B"]) OxygenOrder
      where (OxygenOrder.authoredOn during Stay.edVisit().period
          or OxygenOrder.authoredOn 60 minutes or less before or on start of Stay.edVisit().period)
        and OxygenOrder.status in { 'active', 'completed' }
        and OxygenOrder.intent = 'order'
      return { StayId: Stay.id, OrderStatus: OxygenOrder.status, OrderTiming: OxygenOrder.authoredOn })
    return Stay.id

define "With Oxygen":
  "Stays" Stay
    where exists (([ServiceRequest: "Oxygen A"] union [ServiceRequest: "Oxygen B"]) OxygenOrder
        where (OxygenOrder.authoredOn during Stay.edVisit().period
            or OxygenOrder.authoredOn 60 minutes or less before or on start of Stay.edVisit().period)
          and OxygenOrder.status in { 'active', 'completed' }
          and OxygenOrder.intent = 'order'
        return { StayId: Stay.id, OrderStatus: OxygenOrder.status, OrderTiming: OxygenOrder.authoredOn })
      or exists ([Procedure: "Oxygen A"] Given
        where Given.performed.toInterval() starts during Stay.edVisit().period
          and Given.status = 'completed'
        return { StayId: Stay.id, EDTiming: Stay.edVisit().period, Status: Given.status })
    return Stay.id

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Timing then null as Interval<DateTime>
    else null as Interval<DateTime>
  end
