library FhirQuantityQuotient version '1.0.0'

// LANG-QUANTITY: a product of quantities divided by a quantity, compared with a quantity in the quotient's unit. HL7
// CQL 1.5.3 CQL Reference, Arithmetic Operators, Divide: dividing quantities gives a quantity whose unit is the
// quotient of the units (UCUM), so `(Dose * Count) / 1 'd'` with `Dose` in `mg` is in `mg/d` and compares with
// `10 'mg/d'`.
//
// DATA (`data/qicore-constructs/MedicationRequest.ndjson`): the qq* patients' requests, a dose in mg and a frequency.
//   qq1: 5 mg twice a day (10 mg/d), qq2: 4 mg three times a day (12 mg/d), qq3: 3 mg once a day (3 mg/d)
//   Daily Rates:     each request's dose times its frequency per day
//   High Daily Dose: the requests over 10 mg/d
//   Literal Above, Hourly Rate: the same arithmetic on literals, compared (CQF 4.8.0 returns a quotient in base units
//   rounded to 8 places, `1.1E-7 'g.s-1'` for `10 'mg/d'`, so the fixture compares quotients rather than return them)
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Daily Dose Med": 'http://example.org/fhir/ValueSet/cql-test-daily-dose-med'

context Patient

define "Daily Rates":
  [MedicationRequest: "Daily Dose Med"] M
    let Dose: First(M.dosageInstruction).doseAndRate[0].dose as Quantity,
      Count: Quantity { value: ToDecimal(First(M.dosageInstruction).timing.repeat.frequency), unit: '1' }
    return Tuple { id: M.id, rate: (Dose * Count) / 1 'd' }

define "High Daily Dose":
  [MedicationRequest: "Daily Dose Med"] M
    let Dose: First(M.dosageInstruction).doseAndRate[0].dose as Quantity,
      Count: Quantity { value: ToDecimal(First(M.dosageInstruction).timing.repeat.frequency), unit: '1' }
    where (Dose * Count) / 1 'd' > 10 'mg/d'
    return M.id

define "Literal Above": (5 'mg' * 2 '1') / 1 'd' > 9 'mg/d'
define "Hourly Rate": 48 'mg' / 2 'h' > 20 'mg/h'
