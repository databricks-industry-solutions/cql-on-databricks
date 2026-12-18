library FhirTupleUnionScalar version '1.0.0'

// LANG-LIST, LANG-QUERY-RETURN, LANG-QUERY-SORT: a union of two lists of tuples of scalars and dates, and the first of
// it sorted by two of its elements. HL7 CQL 1.5.3 Reference, List Operators, Union: the union of two lists is their
// distinct elements, so a tuple that both arms produce appears once. The second arm reads the finished encounters that
// have an end, which in this data is every finished encounter, so each tuple comes from both arms.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`): the finished encounters of every patient in that directory.
//   Per patient: one tuple per finished encounter, { kind: 'stay', endDate: the date its period ends, id: the
//   encounter id }, and no duplicates. A union that keeps duplicates gives each tuple twice.
//   First Stay: the tuple with the earliest end date, then the least id.
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Stays":
  ([Encounter] E where E.status = 'finished'
     return Tuple { kind: 'stay', endDate: date from end of E.period, id: E.id })
    union ([Encounter] E where E.status = 'finished' and end of E.period is not null
     return Tuple { kind: 'stay', endDate: date from end of E.period, id: E.id })

define "First Stay":
  First("Stays" S sort by endDate, id)

define "Stay Ids":
  "Stays" S return S.id
