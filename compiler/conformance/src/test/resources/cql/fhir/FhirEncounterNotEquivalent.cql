library FhirEncounterNotEquivalent version '1.0.0'

// LANG-EQUIV, LANG-QUERY-WITH, LANG-INTERVAL: `!~` between two Encounter resources in the `such that` of a `with`
// relationship. HL7 CQL 1.5.3 Reference, Comparison Operators, Equivalent: `a !~ b` is `not (a ~ b)`. HL7 CQL 1.5.3
// Author's Guide, Queries, Relationships: a `with` keeps the row whose `such that` is true. A `starts ... or more
// after` test on a null period is null, so the row is dropped.
//
// DATA (`data/qicore-constructs/Patient.ndjson`, `Encounter.ndjson`): the hv patients
//   hv1: two finished visits, 2026-02-01 and 2026-06-01 (120 days apart)
//   hv2: two finished visits, 2026-02-01 and 2026-03-01 (28 days apart)
//   hv3: one finished visit, 2026-02-01 (its only pair is itself, which is equivalent)
//   hv4: one finished visit, 2026-02-01, and one finished visit with no period
//   Has Two Encounters Apart:  hv1 true   hv2 false   hv3 false   hv4 false
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Has Two Encounters Apart":
  exists ( [Encounter] E
      with [Encounter] F
        such that E !~ F
          and F.period starts 90 days or more after day of end of E.period
  )
