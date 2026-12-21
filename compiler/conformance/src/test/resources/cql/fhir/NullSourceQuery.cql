library NullSourceQuery version '1.0.0'

// LANG-QUERY: a query over a single value that is null gives null, and its return clause does not run. CQL Developer's
// Guide, Non-Retrieve Queries: "If all the sources of a query evaluate to null, the result is null".
//
// DATA (`data/fhir-coverage/`): cv-ns-none has a Condition with no abatement; cv-ns-dt has one with an
// abatementDateTime; cv-ns-str has one whose abatement is a string, so `as dateTime` gives null.
using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function "Abatement Kind"(C Condition):
  (C.abatement as dateTime) A return if A is null then 'none' else 'some'

// A. The case as reported: a single-value query in a function, called per Condition. [null] for cv-ns-none.
define "Abatement Query Per Condition":
  [Condition] C return "Abatement Kind"(C)

// B. The same query written in the define, not through a function.
define "Abatement Query Inline":
  [Condition] C return ((C.abatement as dateTime) A return if A is null then 'none' else 'some')

// C. A single-value query over a null property of the patient, with a where that would keep it.
define "Deceased Query":
  (Patient.deceased as dateTime) D where true return 'dead'

// D. For contrast: a source that is not null, so the return clause runs.
define "Birth Date Query":
  (Patient.birthDate) B return if B is null then 'none' else 'some'
