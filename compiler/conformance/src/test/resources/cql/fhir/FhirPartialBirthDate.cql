library FhirPartialBirthDate version '1.0.0'

// LANG-INTERVAL-UNCERTAINTY: an age from a birth date known only to the year or the month. HL7 CQL 1.5.3 Reference,
// Clinical Operators, CalculateAgeAt: a birth date at least as precise as the unit gives one age, a missing component
// read as its first value, so a year-only birth date gives one age in years. An age in months from it is a range.
//
// DATA (`data/qicore/Patient.ndjson`): ub1 born in 1980, ub2 in July 1980, the others on a known day. As of
// 2024-06-01:
//   ub1: 44 years (born January 1 at the earliest)   ub2: 43 years   a1 (1986-01-01): 38 years
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define "Age In Years": AgeInYearsAt(@2024-06-01)

define "At Least 44": AgeInYearsAt(@2024-06-01) >= 44

define "Months Since Birth At Least 520": months between Patient.birthDate and @2024-06-01 >= 520

define "Months Since Birth At Least 530": months between Patient.birthDate and @2024-06-01 >= 530
