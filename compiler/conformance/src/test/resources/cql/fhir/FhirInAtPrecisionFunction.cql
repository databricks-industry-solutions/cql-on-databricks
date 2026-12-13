library FhirInAtPrecisionFunction version '1.0.0'

// LANG-INTERVAL-PRECISION: a point `during day of` an interval that a function returns. HL7 CQL 1.5.3 Reference,
// Interval Operators, In: a point in an interval at a precision. The translator types the function's result as an
// interval.
//
// DATA (`data/fhir/`): encounters with periods.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function span(encounter FHIR.Encounter):
  Interval[start of encounter.period, end of encounter.period]

define "Encounters Starting During Their Span":
  [Encounter] E
    where Coalesce(start of E.span(), @2023-01-01T00:00:00.000) during day of E.span()
    return E.id

define "Encounters Ending In 2023":
  [Encounter] E
    where Coalesce(end of E.span(), start of E.span()) during day of Interval[@2023-01-01T00:00:00.000, @2023-12-31T23:59:59.999]
    return E.id
