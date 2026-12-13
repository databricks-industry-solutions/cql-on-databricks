library FhirUncertaintySingleValue version '1.0.0'

// LANG-INTERVAL-UNCERTAINTY: a duration from an operand less precise than its unit, returned by a define and by a
// function. HL7 CQL 1.5.3 Reference, Date and Time Operators, Duration and Difference: such a result is an
// uncertainty interval. DEC-UNCERTAIN-INTEGER: a returned value reads its one value, or null when the operands are
// not precise enough for the unit, where the reference returns the interval.
//
// DATA (`data/qicore-constructs/Patient.ndjson`): um1 born in 1980, um2 in July 1980, um3 on 1986-01-01. As of
// 2024-06-01:
//   Months Old, Months Old Via Function:  um1 null (the reference: 522 to 533)   um2 527   um3 461
//   Years Old As Decimal:                 um1 44.0   um2 43.0   um3 38.0
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

define function monthsOld(asOf Date):
  months between Patient.birthDate and asOf

define "Months Old":
  months between Patient.birthDate and @2024-06-01

define "Months Old Via Function":
  monthsOld(@2024-06-01)

define "Years Old As Decimal":
  ToDecimal(years between Patient.birthDate and @2024-06-01)
