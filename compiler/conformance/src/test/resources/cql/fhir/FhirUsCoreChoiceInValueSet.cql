library FhirUsCoreChoiceInValueSet version '1.0.0'

// LANG-TERMINOLOGY, LANG-CHOICE-MODEL: value-set membership of a choice element on a US Core profile QI-Core 6.0.0
// uses. The US Core pregnancy status observation's value is a CodeableConcept (US Core 6.1.0, Observation Pregnancy
// Status), and the translator types `value` there as a choice. HL7 CQL 1.5.3 Reference, Terminology Operators, In
// (ValueSet): a Concept is in a value set when one of its codes is.
//
// DATA (`data/qicore-us-core/`), pregnancy status observations only: an observation of no profile is one of every
// profile, and CQF fails on ToConcept of a value of another type:
//   pg1: pregnant          pg2: not pregnant       pg3: pregnant, and not pregnant later
//   pg4: no value          pg5: a code of another system with the same code text
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Pregnant": 'http://example.org/fhir/ValueSet/cql-test-mf-pregnant'

context Patient

define "Pregnancy Status":
  [USCoreObservationPregnancyStatusProfile] O return O.id

define "Is Pregnant":
  exists ([USCoreObservationPregnancyStatusProfile] O where O.value in "Pregnant")

define "Pregnant Observations":
  [USCoreObservationPregnancyStatusProfile] O where O.value in "Pregnant" return O.id

define "Not In Set":
  [USCoreObservationPregnancyStatusProfile] O where not (O.value in "Pregnant") return O.id
