library FhirEarliestDispenseEpisode version '1.0.0'

// LANG-QUERY-LET, LANG-QUERY-SORT, LANG-INTERVAL, LANG-QUANTITY: an episode that starts at the earliest dispense in a window of months
// that straddles the start of the measurement period, with a diagnosis and a visit near that date, and the days a
// set of dispenses supply, each dispense's supply computed from its quantity and a once-daily dosage when it has no
// days supply. HL7 CQL 1.5.3 Author's Guide, Queries: `First` of a sorted query is its earliest element, and a `let`
// binds an expression for the rest of the query. CQL Reference, Interval Operators: `collapse` merges overlapping
// intervals, so each day counts once.
//
// DATA (`data/qicore-constructs/MedicationDispense.ndjson`, `Condition.ndjson`, `Encounter.ndjson`, `Patient.ndjson`):
//   ep1: dispenses 2025-12-15 (90 tablets, once daily) and 2026-03-20 (90 tablets); visit 2025-12-10 with the diagnosis
//   ep2: dispenses 2026-02-10 and 2026-03-15 (30 tablets each, once daily); visit 2026-01-20 with the diagnosis
//   ep3: dispenses 2025-03-01 and 2026-06-01, both outside the window; a visit with the diagnosis on 2026-06-01
//   ep4: a dispense 2025-10-01; its visit with the diagnosis is 2025-06-01, 122 days before
//   ep5: a dispense 2026-01-05 with a days supply of 100 (60 tablets, twice daily); visit 2026-01-05 with the diagnosis
//   ep6: born 2010, a dispense 2026-01-05 and a visit with the diagnosis; under 18
//   ep7: a dispense 2026-01-05 and a visit 2026-01-06 whose diagnosis is on another visit
//   Index Date:          ep1 2025-12-15   ep2 2026-02-10   ep3 null   ep4 2025-10-01   ep5 2026-01-05   ep6 2026-01-05
//                        ep7 2026-01-05
//   Initial Population:  true for ep1, ep2, ep5; false for ep3, ep4, ep6, ep7
//   Dispense Periods:    each dispense from its date: its days supply, else its quantity over the daily dose
//                        (ep1 2025-12-15 to 2026-03-14 and 2026-03-20 to 2026-06-17; ep5 2026-01-05 to 2026-04-14)
//   Index Date By Period: as Index Date
//   Initial Population By Period: true for ep1, ep2, ep5, ep7 (no diagnosis needed); false for ep3, ep4, ep6
//   Acute Days:          ep1 109 (90 days, then 19 of the second)   ep2 60   ep5 100   ep4, ep6, ep7 30
//                        ep3 60: no index date, so the window's closed bounds are both null, which the CQL Reference
//                        reads as unbounded (Interval Operators, Start and End); a declared deviation
//   Acute Phase:         true for ep1, ep5; false for the rest
//   Continuation Phase:  true for ep1 (180 days); false for the rest
using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Episode Medication": 'http://example.org/fhir/ValueSet/cql-test-episode-medication'
valueset "Episode Diagnosis": 'http://example.org/fhir/ValueSet/cql-test-episode-diagnosis'
valueset "Episode Visit": 'http://example.org/fhir/ValueSet/cql-test-episode-visit'

parameter "Measurement Period" Interval<DateTime>
  default Interval[@2026-01-01T00:00:00.000Z, @2027-01-01T00:00:00.000Z)

context Patient

define fluent function supplyDays(D MedicationDispense):
  D X
    let Dosage: First(X.dosageInstruction),
      Repeat: Dosage.timing.repeat,
      Dose: First(Dosage.doseAndRate).dose as Quantity,
      PerDay: if Repeat.periodUnit = 'd' then Repeat.frequency / Repeat.period else null as Decimal
    return Coalesce(X.daysSupply.value, X.quantity.value / (Dose.value * PerDay))

define fluent function supplyPeriod(D MedicationDispense):
  D X
    let Start: date from Coalesce(X.whenHandedOver, X.whenPrepared),
      Days: Truncate(X.supplyDays())
    return Interval[Start, Start + Quantity { value: Days - 1, unit: 'day' }]

define function toQuantity(value Decimal, unit String):
  if value is null then null as Quantity else Quantity { value: value, unit: unit }

define function perDay(frequency Integer, period Quantity):
  case period.unit
    when 'h' then frequency * (24.0 / period.value)
    when 'd' then frequency / period.value
    when 'wk' then frequency / (period.value * 7)
    else null as Decimal
  end

define fluent function dispensePeriod(Dispense MedicationDispense):
  Dispense D
    let
      startDate: Coalesce(date from D.whenHandedOver, date from D.whenPrepared),
      supply: D.daysSupply,
      amount: D.quantity,
      dosage: First(D.dosageInstruction),
      rate: First(dosage.doseAndRate),
      repeat: dosage.timing.repeat,
      frequency: Coalesce(repeat.frequencyMax, repeat.frequency),
      period: toQuantity(repeat.period, repeat.periodUnit),
      dose: Coalesce(end of (rate.dose as Interval<Quantity>), rate.dose as Quantity),
      dosesPerDay: Coalesce(perDay(frequency, period), Count(repeat.timeOfDay) * 1.0, 1.0),
      dailyDose: dose.value * dosesPerDay
    return
      if startDate is not null and supply is not null then
        Interval[startDate, startDate + toQuantity(supply.value - 1, 'day')]
      else if startDate is not null and amount is not null and dailyDose is not null then
        Interval[startDate, startDate + toQuantity(Ceiling(amount.value / dailyDose) - 1, 'day')]
      else null

define "Intake Period":
  Interval[start of "Measurement Period" - 8 months, start of "Measurement Period" + 4 months)

define "Dispenses":
  [MedicationDispense: "Episode Medication"] D where D.status = 'completed'

define "Earliest Dispense":
  First("Dispenses" D where D.whenHandedOver during "Intake Period" sort by whenHandedOver)

define "Index Date":
  First(("Dispenses" D
      let P: D.supplyPeriod()
      where start of P during day of "Intake Period"
      return start of P) S
    sort asc)

define "Dispense Periods":
  "Dispenses" D return all D.dispensePeriod()

define "Earliest Dispense By Period":
  First("Dispenses" D
    where D.dispensePeriod() starts during day of "Intake Period"
    sort by Coalesce(whenHandedOver, whenPrepared))

define "Index Date By Period":
  start of "Earliest Dispense By Period".dispensePeriod()

define "Initial Population By Period":
  AgeInYearsAt(date from end of "Measurement Period") >= 18
    and "Earliest Dispense By Period" is not null
    and exists ([Encounter: "Episode Visit"] V
      where "Index Date By Period" is not null
        and V.period starts during day of Interval["Index Date By Period" - 60 days, "Index Date By Period" + 60 days])

define "Episode Visits":
  [Encounter: "Episode Visit"] V
    with [ConditionEncounterDiagnosis: "Episode Diagnosis"] C
      such that EndsWith(C.encounter.reference, V.id)
    where "Index Date" is not null
      and V.status = 'finished'
      and V.period starts during day of Interval["Index Date" - 60 days, "Index Date" + 60 days]

define "Initial Population":
  AgeInYearsAt(date from end of "Measurement Period") >= 18
    and "Earliest Dispense" is not null
    and "Index Date" is not null
    and exists "Episode Visits"

define function daysWithin(Window Interval<Date>):
  Coalesce(
    Sum((collapse ("Dispenses" D
      where D.supplyPeriod() overlaps Window
      return D.supplyPeriod() intersect Window)) P
      return all (duration in days of P) + 1),
    0)

define "Acute Days":
  daysWithin(Interval["Index Date", "Index Date" + 113 days])

define "Acute Phase":
  "Initial Population" and "Acute Days" >= 84

define "Continuation Phase":
  "Initial Population" and daysWithin(Interval["Index Date", "Index Date" + 230 days]) >= 180
