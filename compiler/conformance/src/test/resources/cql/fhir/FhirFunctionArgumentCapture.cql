library FhirFunctionArgumentCapture version '1.0.0'

// LANG-FUNCTION, ARCH-RESOLVED-NAMES: two calls of one function with different arguments in one query, where the
// function's body binds the same alias name as the calling query. The argument reads the caller's alias, so inlining
// must not let the body's alias capture it. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: an operand is bound to
// its argument's value. Queries: an alias is in scope only in its own query.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   rk1: visits rk1-a 2026-02-01, rk1-b 03-01, rk1-c 04-01
//   un1: visits un1-f 2026-01-01, un1-i 01-02, un1-c 01-04, un1-p 02-01
//   xs1: visits xs1-e0 2025-12-01, xs1-e1 2026-02-01, xs1-c 02-02
//   Later Visit Counts: rk1 {a: later 2, b: 1, c: 0}, afterFirst 2 on every row
//                       un1 {f: 3, i: 2, c: 1, p: 0}, afterFirst 3
//                       xs1 {e0: 2, e1: 1, c: 0}, afterFirst 2
//   A capturing inline gives later 0 on every row.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function "Visits Started After"(e Encounter):
  [Encounter] E where start of E.period after start of e.period

define "First Visit":
  First([Encounter] E sort by start of period)

define "Later Visit Counts":
  [Encounter] E
    return Tuple {
      id: E.id,
      later: Count("Visits Started After"(E)),
      afterFirst: Count("Visits Started After"("First Visit"))
    }
