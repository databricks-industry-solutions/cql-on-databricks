library FhirRelatedElementFluentCall version '1.0.0'

// LANG-QUERY, LANG-REFERENCE-FOLLOW: inside `with ... such that`, a query over a list element of the outer alias
// reads the related alias and calls a fluent function on its own alias's element. HL7 CQL 1.5.3 Author's Guide,
// Queries: every alias of the enclosing queries is in scope in a nested query.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`, `MedicationAdministration.ndjson`, `Location.ndjson`):
//   rl1: visit rl1-v at a ward (2026-03-01T08:00 to 12:00) then a clinic (12:00 to 18:00); a dose starting 09:00
//   rl2: visit rl2-v at the same ward and clinic times; a dose starting 13:00
//   rl3: visit rl3-v at the clinic only; no dose
//   Given Outside Ward:      rl2-v
//   Given In Ward:           rl1-v
//   First Located At A Ward: rl1-v, rl2-v (a follow of a context-less Location read in the outer `where`)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Ward Types": 'http://example.org/fhir/ValueSet/cql-test-code-a'

context Patient

define fluent function getLocation(reference Reference):
  singleton from ([Location] Loc where Loc.id = Last(Split(reference.reference, '/')))

define "Given Outside Ward":
  [Encounter] E
    with [MedicationAdministration] M
      such that (M.effective as Interval<DateTime>) starts during E.period
        and not exists (E.location L
          where L.location.getLocation().type in "Ward Types"
            and (M.effective as Interval<DateTime>) starts during L.period)
    return E.id

define "Given In Ward":
  [Encounter] E
    with [MedicationAdministration] M
      such that (M.effective as Interval<DateTime>) starts during E.period
        and exists (E.location L
          where L.location.getLocation().type in "Ward Types"
            and (M.effective as Interval<DateTime>) starts during L.period)
    return E.id

define "First Located At A Ward":
  [Encounter] E
    where (First(E.location)).location.getLocation().type in "Ward Types"
    return E.id
