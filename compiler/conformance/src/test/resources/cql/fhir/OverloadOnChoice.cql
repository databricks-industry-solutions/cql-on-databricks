library OverloadOnChoice version '1.0.0'

// LANG-CHOICE-MODEL, LANG-EQUIV: an `as` to one member of a choice-typed value, on a row that is another member (a
// Condition cast to AllergyIntolerance), is null; a CodeableConcept read off it is null, and `~` of a null concept and a
// code is false (CQL Reference, Comparison Operators, Equivalent). The overload is one way to reach the `as`: the
// translator resolves `Event.isConfirmed()` to the AllergyIntolerance overload through `As AllergyIntolerance`.
//
// DATA (`data/fhir-coverage/`): cv-oc-cond has a confirmed Condition; cv-oc-al-yes a confirmed AllergyIntolerance;
// cv-oc-al-no an unconfirmed one.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "AllergyVerification": 'http://terminology.hl7.org/CodeSystem/allergyintolerance-verification'
code "Allergy Confirmed": 'confirmed' from "AllergyVerification"

context Patient

define fluent function isConfirmed(Allergy AllergyIntolerance):
  Allergy.verificationStatus ~ "Allergy Confirmed"

define fluent function isConfirmed(Finding Choice<Condition, Observation>):
  Finding.status is not null

define fluent function confirmedEither(Event Choice<AllergyIntolerance, Condition>):
  Event.isConfirmed()

// A. The overload: a Condition reaches the AllergyIntolerance overload through an `as`. Empty for every patient.
define "Conditions Confirmed Either Way":
  [Condition] C where C.confirmedEither()

define fluent function confirmedViaAs(Event Choice<AllergyIntolerance, Condition>):
  (Event as AllergyIntolerance).verificationStatus ~ "Allergy Confirmed"

// B. The smallest form: the `as` written out, no overload. Empty for every patient.
define "Conditions Confirmed Via As":
  [Condition] C where C.confirmedViaAs()

define fluent function hasStatusViaAs(Event Choice<AllergyIntolerance, Condition>):
  (Event as AllergyIntolerance).verificationStatus is not null

// C. The same `as`, read with `is not null`. Empty for every patient.
define "Conditions With Status Via As":
  [Condition] C where C.hasStatusViaAs()

// D. The helper called with AllergyIntolerances: cv-oc-al-yes's allergy.
define "Allergies Confirmed Either Way":
  [AllergyIntolerance] A where A.confirmedEither()
