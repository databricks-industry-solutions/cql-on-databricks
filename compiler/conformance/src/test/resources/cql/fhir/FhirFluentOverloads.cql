library FhirFluentOverloads version '1.0.0'

// LANG-FUNCTION: fluent functions overloaded by operand type, one overload calling another of the same name and
// arity. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: a function may be overloaded by operand type, and a call
// resolves to the overload whose operand types match. A call from one overload to another is not recursion.
//
// DATA (`data/fhir/Encounter.ndjson`): each encounter's subject is `Patient/<its patient>`.
using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define fluent function referencedId(ref FHIR.Reference):
  Last(Split(ref.reference.value, '/'))

define fluent function referencedId(refs List<FHIR.Reference>):
  refs R return R.referencedId()

define fluent function isFor(ref FHIR.Reference, id String):
  ref.referencedId() = id

define fluent function isFor(ref FHIR.Reference, patient FHIR.Patient):
  ref.isFor(patient.id.value)

define "Subject Ids":
  [Encounter] E return E.subject.referencedId()                     // the patient's own id, once per encounter

define "Subject Id Lists":
  [Encounter] E return { E.subject, E.subject }.referencedId()        // a list of two ids per encounter

define "Encounters For Patient":
  [Encounter] E where E.subject.isFor(Patient) return E.id           // every encounter of the patient

define "Encounters For Another Id":
  [Encounter] E where E.subject.isFor('nobody') return E.id          // none
