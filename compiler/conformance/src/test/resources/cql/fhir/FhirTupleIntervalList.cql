library FhirTupleIntervalList version '1.0.0'

// LANG-LIST, LANG-INTERVAL, EXEC-CANON-TYPE: a list of tuples that hold intervals, stored in a tuple and read later.
// HL7 CQL 1.5.3 Reference, List Operators: a list in a tuple is a value like any other. A define's result holds a Date
// or DateTime as its text, inside a list in a tuple too, and a reader of the define reads the values again.
//
// DATA (`data/qicore-measure-forms/Encounter.ndjson`), finished visits of the "Visit" value set:
//   ct1-v 2026-03-01 09:00 to 12:00 (one visit), ct5-v1 and ct5-v2 (two visits), md4-v (one visit), ct7 (one visit)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'

context Patient

define "Visit Days":
  [Encounter: "Visit"] E
    return Tuple {
      visit: E.id,
      dayList: ({ 1, 2 }) N
        return Tuple { n: N, span: Interval[start of E.period + 24 hours * (N - 1), start of E.period + 24 hours * N) }
    }

define "Visit Day Count": "Visit Days" V return Count(V.dayList)

define "Second Day Starts":
  "Visit Days" V return First(V.dayList D where D.n = 2 return start of D.span)

define "Days During A Visit":
  "Visit Days" V
    return Count(V.dayList D where start of D.span during Interval[@2026-03-01T00:00:00.000Z, @2026-03-02T00:00:00.000Z))
