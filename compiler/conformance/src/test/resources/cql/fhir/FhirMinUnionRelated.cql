library FhirMinUnionRelated version '1.0.0'

// LANG-QUERY-WITH, LANG-AGGREGATE-FUNCTIONS: `Min` over a union of two list defines, used as a `with` source. A related
// source that is one value is the list of that value, and a null an empty list (HL7 CQL 1.5.3 Reference, Type
// Operators, ToList). `Min` ignores nulls and gives null for no values (Aggregate Functions, Min).
//
// DATA (`data/qicore-measure-forms/`), visits 2026:
//   md1: a screen issued 03-01, an order on 02-01, visits 03-01 and 03-10    md2: a screen 03-01, a visit 03-20
//   md3: an order 04-01, a visit the same day, which is not after it         md4: a visit only
//   md5: a screen with no issued date, an order 05-01, a visit 05-15
//   md6: an order 05-01, visits 05-31 (30 days after) and 06-01 (31 days after)
//   Visit Soon After First Date:   md1 md2 md5 md6 true; md3 md4 false
//   Visits Soon After First Date:  md1 {md1-w}, md2 {md2-v}, md5 {md5-v}, md6 {md6-v}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Screen": 'http://example.org/fhir/ValueSet/cql-test-mf-screen'
valueset "Drug": 'http://example.org/fhir/ValueSet/cql-test-mf-drug'
valueset "Visit": 'http://example.org/fhir/ValueSet/cql-test-mf-visit'

context Patient

define "Screen Dates": [ObservationScreeningAssessment: "Screen"] S return all date from S.issued

define "Order Dates": [MedicationRequest: "Drug"] M return all date from M.authoredOn

define "Visit Soon After First Date":
  exists ([Encounter: "Visit"] E
    with (Min("Screen Dates" union "Order Dates")) D
      such that date from start of E.period 30 days or less after D)

define "Visits Soon After First Date":
  [Encounter: "Visit"] E
    with (Min("Screen Dates" union "Order Dates")) D
      such that date from start of E.period 30 days or less after D
    return E.id

define "Visits Not Soon After First Date":
  [Encounter: "Visit"] E
    without (Min("Screen Dates" union "Order Dates")) D
      such that date from start of E.period 30 days or less after D
    return E.id
