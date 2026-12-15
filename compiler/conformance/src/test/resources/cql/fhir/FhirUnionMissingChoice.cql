library FhirUnionMissingChoice version '1.0.0'

// LANG-CHOICE-MODEL, LANG-QUERY: a choice element read through an alias over a union of two resource types where one
// type has the element and the other does not, and `medication[x]` read as a Reference through a union of
// MedicationRequest and MedicationAdministration. HL7 CQL 1.5.3 Author's Guide, Queries: an element of the union is one
// of the two types; reading an element its type does not have is null (FHIR R4: Encounter has no `performed[x]`).
//
// DATA: the uq* patients.
//   uq1: a counseling procedure at 2026-03-01T10:00 and a counseling visit 2026-03-02T09:00 to 09:30; uq2: a counseling
//   procedure over 2026-04-01T10:00 to 10:20
//   Counseling Times:  each procedure's performed interval, null for each visit
//   uq3: a request for medication Medication/med-1 and an administration of the therapy medication (a concept)
//   Medication Refs:   the medication reference of each request and administration, null for a concept
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Counseling": 'http://example.org/fhir/ValueSet/cql-test-counseling'
valueset "Counseling Visit": 'http://example.org/fhir/ValueSet/cql-test-counseling-visit'
valueset "Therapy Med": 'http://example.org/fhir/ValueSet/cql-test-therapy-med'

context Patient

define fluent function asInterval(choice Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when choice is DateTime then Interval[choice as DateTime, choice as DateTime]
    when choice is Interval<DateTime> then choice as Interval<DateTime>
    else null as Interval<DateTime>
  end

define "Counseling Times":
  ([Procedure: "Counseling"] union [Encounter: "Counseling Visit"]) V
    return V.performed.asInterval()

define "Medication Refs":
  ([MedicationRequest] union [MedicationAdministration]) X
    return (X.medication as Reference).reference
