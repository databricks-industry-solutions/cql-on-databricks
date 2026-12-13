library FhirLetInAggregate version '1.0.0'

// LANG-QUERY-LET: a `let` in a query over a retrieve, inside an aggregate. HL7 CQL 1.5.3 Author's Guide, Queries,
// Let: a let binds a value per row that the query's other clauses read. `return all` keeps duplicate values, so
// the sum counts every encounter.
//
// DATA (`data/fhir/Encounter.ndjson`): p1 has two encounters of 4 days each, the other patients one or two.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function stayDays(encounter FHIR.Encounter):
  days between start of encounter.period and end of encounter.period

define "Total Stay Days":
  Sum([Encounter] E let D: E.stayDays() return all D)

define "Long Total Stay":
  Sum([Encounter] E let D: E.stayDays() return all D) > 5

define "Stay Days By Encounter":
  [Encounter] E let D: E.stayDays(), Doubled: D * 2 return Doubled
