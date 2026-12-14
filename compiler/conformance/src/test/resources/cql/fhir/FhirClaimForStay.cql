library FhirClaimForStay version '1.0.0'

// DATA-MODEL-SCHEMA, LANG-QUERY-LET: FHIR R4 Claim, linked to an encounter through its items, and the diagnoses and
// procedures the items point at by sequence number. FHIR R4 Claim: `item.encounter` lists the encounters an item is
// for, `item.diagnosisSequence` and `item.procedureSequence` name `diagnosis.sequence` and `procedure.sequence`, and
// `diagnosis.diagnosis[x]` is a CodeableConcept or a Reference to a Condition.
//
// DATA (`data/qicore-constructs/Claim.ndjson`, `Encounter.ndjson`, `Condition.ndjson`):
//   cl1: a stay with an active claim whose item points at diagnoses 1 and 3 (dx-1 coded, dx-3 a Condition reference)
//        and procedure 1; diagnosis 2 (dx-2) has no item; diagnosis 1 was present on admission
//   cl2: a stay with a draft claim, and an active claim for another encounter
//   cl3: no claim
//   Stay Diagnosis Codes:   cl1 {dx-1, null}   cl2 {dx-2}   cl3 {}   (each diagnosis an active claim's item names)
//   Stay Diagnosis Refs:    cl1 {null, Condition/cl1-c}   cl2 {null}
//   Stay Diagnosis Types:   cl1 {principal, null}   cl2 {null}
//   Stay Procedure Codes:   cl1 {surgery-a}
//   Admission Diagnoses:    cl1 {1}
//   Claim Ids:              cl1 {cl1-x}   cl2 {cl2-x1, cl2-x2}
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

codesystem "ClaimPOA": 'http://terminology.hl7.org/CodeSystem/ex-diagnosis-on-admission'

code "Present On Admission": 'y' from "ClaimPOA"

context Patient

define "Claim Ids":
  [Claim] C return C.id

define fluent function stayDiagnoses(E Encounter):
  E X
    let Claims: [Claim] C
          where C.status = 'active' and C.use = 'claim'
            and exists (C.item I where EndsWith(I.encounter[0].reference, X.id)),
      DxSequences: flatten flatten (Claims C return C.item I return I.diagnosisSequence)
    return flatten (Claims C return all (C.diagnosis D where D.sequence in DxSequences))

define fluent function stayProcedures(E Encounter):
  E X
    let Claims: [Claim] C where C.status = 'active' and exists (C.item I where EndsWith(I.encounter[0].reference, X.id)),
      PxSequences: flatten flatten (Claims C return C.item I return I.procedureSequence)
    return flatten (Claims C return all (C.procedure P where P.sequence in PxSequences))

define "Stay Diagnosis Codes":
  flatten ([Encounter] E return all ((E.stayDiagnoses()) D return all (D.diagnosis as Concept).codes[0].code))

define "Stay Diagnosis Refs":
  flatten ([Encounter] E return all ((E.stayDiagnoses()) D return all (D.diagnosis as Reference).reference))

define "Stay Diagnosis Types":
  flatten ([Encounter] E return all ((E.stayDiagnoses()) D return all D.type[0].codes[0].code))

define "Stay Procedure Codes":
  flatten ([Encounter] E return all ((E.stayProcedures()) P return all (P.procedure as Concept).codes[0].code))

define "Admission Diagnoses":
  flatten ([Claim] C return all (C.diagnosis D where D.onAdmission ~ "Present On Admission" return D.sequence))
