library LetChainDepth version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

context Patient

// ARCH-STMT-CUT: lets that each read the let before them several times, under the dedup of a query's `return` and under
// the rows a `return all` publishes. Stored before the aggregate, the chain plans in time that does not grow with its depth.
// The brief's case is "Adjusted Supply Days" (twelve lets, each reading the one before seven times).

define "Adjusted Supply Days":
  [MedicationDispense] D
    let
      L0: D.daysSupply.value,
      L1: case when L0 > 90 then L0 / 3 when L0 > 30 then L0 / 2 when L0 > 7 then L0 - 1 else L0 end,
      L2: case when L1 > 90 then L1 / 3 when L1 > 30 then L1 / 2 when L1 > 7 then L1 - 1 else L1 end,
      L3: case when L2 > 90 then L2 / 3 when L2 > 30 then L2 / 2 when L2 > 7 then L2 - 1 else L2 end,
      L4: case when L3 > 90 then L3 / 3 when L3 > 30 then L3 / 2 when L3 > 7 then L3 - 1 else L3 end,
      L5: case when L4 > 90 then L4 / 3 when L4 > 30 then L4 / 2 when L4 > 7 then L4 - 1 else L4 end,
      L6: case when L5 > 90 then L5 / 3 when L5 > 30 then L5 / 2 when L5 > 7 then L5 - 1 else L5 end,
      L7: case when L6 > 90 then L6 / 3 when L6 > 30 then L6 / 2 when L6 > 7 then L6 - 1 else L6 end,
      L8: case when L7 > 90 then L7 / 3 when L7 > 30 then L7 / 2 when L7 > 7 then L7 - 1 else L7 end,
      L9: case when L8 > 90 then L8 / 3 when L8 > 30 then L8 / 2 when L8 > 7 then L8 - 1 else L8 end,
      L10: case when L9 > 90 then L9 / 3 when L9 > 30 then L9 / 2 when L9 > 7 then L9 - 1 else L9 end,
      L11: case when L10 > 90 then L10 / 3 when L10 > 30 then L10 / 2 when L10 > 7 then L10 - 1 else L10 end,
      L12: case when L11 > 90 then L11 / 3 when L11 > 30 then L11 / 2 when L11 > 7 then L11 - 1 else L11 end
    return L12

define "Adjusted Supply Days 8":
  [MedicationDispense] D
    let
      L0: D.daysSupply.value,
      L1: case when L0 > 90 then L0 / 3 when L0 > 30 then L0 / 2 when L0 > 7 then L0 - 1 else L0 end,
      L2: case when L1 > 90 then L1 / 3 when L1 > 30 then L1 / 2 when L1 > 7 then L1 - 1 else L1 end,
      L3: case when L2 > 90 then L2 / 3 when L2 > 30 then L2 / 2 when L2 > 7 then L2 - 1 else L2 end,
      L4: case when L3 > 90 then L3 / 3 when L3 > 30 then L3 / 2 when L3 > 7 then L3 - 1 else L3 end,
      L5: case when L4 > 90 then L4 / 3 when L4 > 30 then L4 / 2 when L4 > 7 then L4 - 1 else L4 end,
      L6: case when L5 > 90 then L5 / 3 when L5 > 30 then L5 / 2 when L5 > 7 then L5 - 1 else L5 end,
      L7: case when L6 > 90 then L6 / 3 when L6 > 30 then L6 / 2 when L6 > 7 then L6 - 1 else L6 end,
      L8: case when L7 > 90 then L7 / 3 when L7 > 30 then L7 / 2 when L7 > 7 then L7 - 1 else L7 end
    return L8

define "Adjusted Supply Days 10":
  [MedicationDispense] D
    let
      L0: D.daysSupply.value,
      L1: case when L0 > 90 then L0 / 3 when L0 > 30 then L0 / 2 when L0 > 7 then L0 - 1 else L0 end,
      L2: case when L1 > 90 then L1 / 3 when L1 > 30 then L1 / 2 when L1 > 7 then L1 - 1 else L1 end,
      L3: case when L2 > 90 then L2 / 3 when L2 > 30 then L2 / 2 when L2 > 7 then L2 - 1 else L2 end,
      L4: case when L3 > 90 then L3 / 3 when L3 > 30 then L3 / 2 when L3 > 7 then L3 - 1 else L3 end,
      L5: case when L4 > 90 then L4 / 3 when L4 > 30 then L4 / 2 when L4 > 7 then L4 - 1 else L4 end,
      L6: case when L5 > 90 then L5 / 3 when L5 > 30 then L5 / 2 when L5 > 7 then L5 - 1 else L5 end,
      L7: case when L6 > 90 then L6 / 3 when L6 > 30 then L6 / 2 when L6 > 7 then L6 - 1 else L6 end,
      L8: case when L7 > 90 then L7 / 3 when L7 > 30 then L7 / 2 when L7 > 7 then L7 - 1 else L7 end,
      L9: case when L8 > 90 then L8 / 3 when L8 > 30 then L8 / 2 when L8 > 7 then L8 - 1 else L8 end,
      L10: case when L9 > 90 then L9 / 3 when L9 > 30 then L9 / 2 when L9 > 7 then L9 - 1 else L9 end
    return L10

define "Adjusted Supply Days 16":
  [MedicationDispense] D
    let
      L0: D.daysSupply.value,
      L1: case when L0 > 90 then L0 / 3 when L0 > 30 then L0 / 2 when L0 > 7 then L0 - 1 else L0 end,
      L2: case when L1 > 90 then L1 / 3 when L1 > 30 then L1 / 2 when L1 > 7 then L1 - 1 else L1 end,
      L3: case when L2 > 90 then L2 / 3 when L2 > 30 then L2 / 2 when L2 > 7 then L2 - 1 else L2 end,
      L4: case when L3 > 90 then L3 / 3 when L3 > 30 then L3 / 2 when L3 > 7 then L3 - 1 else L3 end,
      L5: case when L4 > 90 then L4 / 3 when L4 > 30 then L4 / 2 when L4 > 7 then L4 - 1 else L4 end,
      L6: case when L5 > 90 then L5 / 3 when L5 > 30 then L5 / 2 when L5 > 7 then L5 - 1 else L5 end,
      L7: case when L6 > 90 then L6 / 3 when L6 > 30 then L6 / 2 when L6 > 7 then L6 - 1 else L6 end,
      L8: case when L7 > 90 then L7 / 3 when L7 > 30 then L7 / 2 when L7 > 7 then L7 - 1 else L7 end,
      L9: case when L8 > 90 then L8 / 3 when L8 > 30 then L8 / 2 when L8 > 7 then L8 - 1 else L8 end,
      L10: case when L9 > 90 then L9 / 3 when L9 > 30 then L9 / 2 when L9 > 7 then L9 - 1 else L9 end,
      L11: case when L10 > 90 then L10 / 3 when L10 > 30 then L10 / 2 when L10 > 7 then L10 - 1 else L10 end,
      L12: case when L11 > 90 then L11 / 3 when L11 > 30 then L11 / 2 when L11 > 7 then L11 - 1 else L11 end,
      L13: case when L12 > 90 then L12 / 3 when L12 > 30 then L12 / 2 when L12 > 7 then L12 - 1 else L12 end,
      L14: case when L13 > 90 then L13 / 3 when L13 > 30 then L13 / 2 when L13 > 7 then L13 - 1 else L13 end,
      L15: case when L14 > 90 then L14 / 3 when L14 > 30 then L14 / 2 when L14 > 7 then L14 - 1 else L14 end,
      L16: case when L15 > 90 then L15 / 3 when L15 > 30 then L15 / 2 when L15 > 7 then L15 - 1 else L15 end
    return L16

define "Adjusted Supply Days All":
  [MedicationDispense] D
    let
      L0: D.daysSupply.value,
      L1: case when L0 > 90 then L0 / 3 when L0 > 30 then L0 / 2 when L0 > 7 then L0 - 1 else L0 end,
      L2: case when L1 > 90 then L1 / 3 when L1 > 30 then L1 / 2 when L1 > 7 then L1 - 1 else L1 end,
      L3: case when L2 > 90 then L2 / 3 when L2 > 30 then L2 / 2 when L2 > 7 then L2 - 1 else L2 end,
      L4: case when L3 > 90 then L3 / 3 when L3 > 30 then L3 / 2 when L3 > 7 then L3 - 1 else L3 end,
      L5: case when L4 > 90 then L4 / 3 when L4 > 30 then L4 / 2 when L4 > 7 then L4 - 1 else L4 end,
      L6: case when L5 > 90 then L5 / 3 when L5 > 30 then L5 / 2 when L5 > 7 then L5 - 1 else L5 end,
      L7: case when L6 > 90 then L6 / 3 when L6 > 30 then L6 / 2 when L6 > 7 then L6 - 1 else L6 end,
      L8: case when L7 > 90 then L7 / 3 when L7 > 30 then L7 / 2 when L7 > 7 then L7 - 1 else L7 end,
      L9: case when L8 > 90 then L8 / 3 when L8 > 30 then L8 / 2 when L8 > 7 then L8 - 1 else L8 end,
      L10: case when L9 > 90 then L9 / 3 when L9 > 30 then L9 / 2 when L9 > 7 then L9 - 1 else L9 end,
      L11: case when L10 > 90 then L10 / 3 when L10 > 30 then L10 / 2 when L10 > 7 then L10 - 1 else L10 end,
      L12: case when L11 > 90 then L11 / 3 when L11 > 30 then L11 / 2 when L11 > 7 then L11 - 1 else L11 end
    return all L12
