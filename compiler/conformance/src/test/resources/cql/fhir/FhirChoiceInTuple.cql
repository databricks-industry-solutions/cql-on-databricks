library FhirChoiceInTuple version '1.0.0'

// LANG-CHOICE-MODEL, LANG-QUERY-RETURN: a FHIR choice element, and a list element, returned in a tuple. A choice read as
// a value is the System value FHIRHelpers 4.0.1 ToValue gives for the slot it holds (FHIR R4, Choice of Data Types), and
// a list element is the list of its values.
//
// DATA (`data/qicore-measure-forms/`), patients ch1 to ch5:
//   Observation.value: a Quantity (ch1), a string (ch2), a CodeableConcept (ch3), none (ch4), a time (ch5)
//   Observation.effective: a dateTime (ch1), a Period (ch2), an instant (ch3), none (ch4), a dateTime of a day (ch5)
//   Condition.onset: a dateTime (ch1), a Period (ch2), an Age (ch3), a Range (ch4), none (ch5)
//   MedicationAdministration.medication: a CodeableConcept (ch1), a Reference (ch2)
//   MedicationRequest.reported: a Reference to the patient (ch1) and to a practitioner (ch2), none (ch3). QI-Core
//   6.0.0 allows only a Reference there.
//   ServiceRequest.quantity: a Quantity (ch1), a Ratio (ch2), a Range (ch3), none (ch4)
//   Patient.telecom: two (ch1), one (ch2), none (ch3)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Values": [ObservationScreeningAssessment] S return { id: S.id, value: S.value }

define "Effective": [ObservationScreeningAssessment] S return { id: S.id, effective: S.effective }

define "Onsets": [ConditionProblemsHealthConcerns] C return { id: C.id, onset: C.onset }

define "Administered": [MedicationAdministration] A return { id: A.id, medication: A.medication }

define "Reported": [MedicationRequest] M return { id: M.id, reported: M.reported }

define "Order Quantity": [ServiceRequest] O return { id: O.id, quantity: O.quantity }

define "Telecom": [Patient] P return { id: P.id, telecom: P.telecom }
