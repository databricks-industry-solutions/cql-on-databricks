library FhirValueSetInCorrelatedValue version '1.0.0'

// A value-set membership inside a query used as one value, correlated with an outer alias (LANG-TERMINOLOGY,
// EMIT-SQL-CORRELATED-ARRAY). HL7 CQL 1.5.3 Reference, Terminology Operators, In (Codes): true when a coding of the
// code is in the value set, false for a null code. The membership sits in an `or`, so it is tested on each element
// of the correlated query, not folded into the retrieve.

using FHIR version '4.0.1'
include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Diabetes": 'http://example.org/vs/diabetes'

context Patient

define "Diabetes Or Undated Conditions Before Each Encounter":
  [Encounter] Visit
    return Tuple {
      id: Visit.id,
      count: Count([Condition] C
        where (C.code in "Diabetes" or C.recordedDate is null)
          and C.recordedDate before start of Visit.period)
    }
