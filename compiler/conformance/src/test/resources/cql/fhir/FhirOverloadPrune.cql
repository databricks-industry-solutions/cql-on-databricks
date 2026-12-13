library FhirOverloadPrune version '1.0.0'

// BUILD-COMPILE-LINK: pruning a linked library keeps every overload a kept define calls, and every function those
// overloads call. HL7 CQL 1.5.3 Author's Guide, Libraries, Functions: overloads of one name are separate functions,
// told apart by their operand types.
//
// DATA (`data/qicore-constructs/Encounter.ndjson`, `Condition.ndjson`): the lt1 to lt3 visits and the up1, up2 problems.
//   Visits Begun In Period:    lt1 {lt1-ed}   lt2 {lt2-ed}   lt3 {}
//   Problems Begun In Period:  up1 {up1-p}    up2 {up2-p}   (up1 and up2 also have visits begun in the period)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers
include FhirOverloadPruneLib version '1.0.0' called Lib

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define "Visits Begun In Period":
  [Encounter] E where E.began() during "Measurement Period" return E.id

define "Problems Begun In Period":
  [ConditionProblemsHealthConcerns] C where C.began() during "Measurement Period" return C.id
