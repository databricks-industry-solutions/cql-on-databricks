library FhirUnionRelatedSource version '1.0.0'

// LANG-QUERY-WITH: a union define as the related source of `with` and `without`, one whose member is a query
// with `not exists` over another define, and a define whose body only names the union define. HL7 CQL 1.5.3
// Author's Guide, Queries, Relationships: the related source may be any list expression.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`):
//   un1: finished un1-f (2026-01-01 to 01-03), in-progress un1-i (01-02 to 01-05), cancelled un1-c (01-04 to 01-06),
//        planned un1-p (2026-02-01 to 02-02)
//   un2: planned un2-p (2026-02-01 to 02-02), cancelled un2-c (02-02 to 02-03)
//   Overlapping:           un1 {un1-f, un1-i, un1-c}         un2 {}
//   Overlapping Other:     un1 {un1-f, un1-i, un1-c}         un2 {}
//   Clear Of Both:         un1 {un1-p}                       un2 {un2-p, un2-c}
//   Overlapping Mixed:     un1 {un1-f, un1-i, un1-c}         un2 {un2-p, un2-c}
//   Overlapping Both Again: as Overlapping
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Finished":
  [Encounter] E where E.status = 'finished'

define "In Progress":
  [Encounter] E where E.status = 'in-progress'

define "Both":
  "Finished" union "In Progress"

define "Planned When None Finished":
  [Encounter] P where P.status = 'planned' and not exists "Finished"

define "Mixed":
  "In Progress" union "Planned When None Finished"

define "Both Again":
  "Both"

define "Overlapping":
  [Encounter] T with "Both" V such that T.period overlaps V.period
    return T.id

define "Overlapping Other":
  [Encounter] T with "Both" V such that T.period overlaps V.period and V.id != T.id
    return T.id

define "Clear Of Both":
  [Encounter] T without "Both" V such that T.period overlaps V.period
    return T.id

define "Overlapping Mixed":
  [Encounter] T with "Mixed" V such that T.period overlaps V.period
    return T.id

define "Overlapping Both Again":
  [Encounter] T with "Both Again" V such that T.period overlaps V.period
    return T.id
