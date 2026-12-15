library FhirRelatedSourceOuterAlias version '1.0.0'

// LANG-QUERY-WITH, LANG-QUERY-LET: a related source that reads the enclosing query's alias, and a query over a list a
// `return` yields whose own `let` reads that query's alias. HL7 CQL 1.5.3 Author's Guide, Queries: an alias is in scope
// in every clause of its query, the related sources and nested queries included.
//
// DATA (`data/qicore-constructs/Condition.ndjson`, `Encounter.ndjson`, `Location.ndjson`):
//   oa1: a visit 2026-02-01 to 02-03 at two locations; a problem with onset 2026-01-20 and an encounter diagnosis
//        recorded 2026-02-02, both active
//   oa2: a visit 2026-03-01 to 03-02; a problem with onset 2026-03-05, active
//   oa3: a visit 2026-04-01 to 04-02; a resolved problem with onset 2026-03-01
//   Visits After A Diagnosis:  oa1 {oa1-v}   oa2 {}   oa3 {}
//   Location References:       oa1 {Location/oa-l1, Location/oa-l2}   others {}
//   Visit Locations:           oa1 {{e: oa1-v, r: Location/oa-l1}, {e: oa1-v, r: Location/oa-l2}}   (the inner query's
//                              return reads the outer alias too)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ConditionClinical": 'http://terminology.hl7.org/CodeSystem/condition-clinical'

code "Active": 'active' from "ConditionClinical"

valueset "Dx": 'http://example.org/fhir/ValueSet/cql-test-onset-dx'

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>, String>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Visits After A Diagnosis":
  [Encounter] E
    with (([ConditionProblemsHealthConcerns: "Dx"] C where C.onset.asInterval() starts before end of E.period)
      union ([ConditionEncounterDiagnosis: "Dx"] C where C.recordedDate before end of E.period)) D
      such that D.clinicalStatus ~ "Active"
    return E.id

define "Location References":
  flatten ([Encounter] E
    let Ls: E.location
    return Ls L
      let R: L.location
      return R.reference)

define "Visit Locations":
  flatten ([Encounter] E
    let Ls: E.location
    return Ls L
      let R: L.location
      return Tuple { e: E.id, r: R.reference })
