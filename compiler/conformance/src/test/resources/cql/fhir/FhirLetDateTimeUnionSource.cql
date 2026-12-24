library FhirLetDateTimeUnionSource version '1.0.0'

// LANG-QUERY-LET, LANG-QUERY-DEFREF: a define of DateTime values used as a query source. It is the union of two queries
// that each bind three `let`s, a `First` over the collapsed intervals of the dosage timing bounds, a `First` of the
// `First` events of each dosage timing, and the `Min` of a list of those, and return the last (HL7 CQL 1.5.3 Reference,
// Interval Operators, Collapse; Aggregate Functions, Min, which ignores nulls).
//
// DATA (`data/qicore-measure-forms/`), orders of the "Drug" value set with a visit each:
//   ad1: authored 2026-02-10, bounds 02-01 to 08-01, a visit 02-01        ad2: authored 03-01, events 03-05 and 03-03, a visit 03-03
//   ad3: a stopped order on 03-03, a visit 03-03                          ad4: authored 04-01, bounds 04-10 to 06-01 and 04-05 to 04-20, a visit 04-05
// Service requests: ad1 on 02-15, ad2 on 02-20, ad4 on 04-05 15:00. "First Start At A Visit" is one DateTime, named as a
// related source (HL7 CQL 1.5.3 Reference, Type Operators, ToList: one value is the list of it).
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Drug": 'http://example.org/fhir/ValueSet/cql-test-mf-drug'
valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'
valueset "Order": 'http://example.org/fhir/ValueSet/cql-test-mf-order'

context Patient

define fluent function toInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, Timing>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    when choice is Quantity then Interval[Patient.birthDate + (choice as Quantity), Patient.birthDate + (choice as Quantity) + 1 year)
    when choice is Timing then null as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Active Start Dates":
  [MedicationRequest: "Drug"] Active
    let firstPeriod: First((collapse(Active.dosageInstruction.timing.repeat.bounds DoseTime
          return DoseTime.toInterval())) DrugPeriods
        sort by start of $this),
      firstEvent: First((Active.dosageInstruction.timing dosageTiming
          return First(dosageTiming.event dosageTimingEvents sort ascending)) firstEvents
        sort ascending),
      startTime: Min({ firstEvent, start of firstPeriod, end of firstPeriod })
    where Active.status in { 'active', 'completed' }
    return startTime

define "Order Start Dates":
  [MedicationRequest: "Drug"] Ordered
    let firstPeriod: First((collapse(Ordered.dosageInstruction.timing.repeat.bounds DoseTime
          return DoseTime.toInterval())) DrugPeriods
        sort by start of $this),
      startTime: Min({ Ordered.authoredOn, start of firstPeriod, end of firstPeriod })
    where Ordered.status in { 'active', 'completed' }
    return startTime

define "Visits": [Encounter: "Visit"] E where E.status = 'finished'

define "First Start At A Visit":
  First(("Active Start Dates" union "Order Start Dates") StartTime
    with "Visits" V such that StartTime during day of V.period
    sort ascending)

define "Start Times": ("Active Start Dates" union "Order Start Dates") StartTime return StartTime

define "Orders On Or After The First Start":
  [ServiceRequest: "Order"] O
    with "First Start At A Visit" FirstStart such that O.authoredOn on or after day of FirstStart
    return O.id
