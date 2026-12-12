library FhirDateComponent version '1.0.0'

// LANG-DATETIME-COMPONENT: components of FHIR dates and date-times. HL7 CQL 1.5.3 Reference, Date and Time Operators,
// Component From: null when the value is less precise than the component.
//
// DATA (`data/qicore/`): ub1 born in 1980, ub2 in July 1980, fl1 on 1970-03-04. fl1's admission starts
// 2026-02-01T08:00:00+00:00 and its follow-up 2026-03-01T08:00:00+00:00.
//   Birth Year:            ub1 1980   ub2 1980   fl1 1970
//   Birth Month:           ub1 null   ub2 7      fl1 3
//   Birth Day:             ub1 null   ub2 null   fl1 4
//   Encounter Months:      fl1 {2, 3}   fl2 {4}   fl3 {}
//   Encounter Start Hours: fl1 {8, 8}   fl2 {8}   fl3 {}
//   Born In Spring:        ub1 null   ub2 false   fl1 true
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Birth Year": year from Patient.birthDate

define "Birth Month": month from Patient.birthDate

define "Birth Day": day from Patient.birthDate

define "Encounter Months":
  ([Encounter] E return month from start of E.period) M sort asc

define "Encounter Start Hours":
  ([Encounter] E return all hour from start of E.period) H sort asc

define "Born In Spring": month from Patient.birthDate in Interval[3, 5]
