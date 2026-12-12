/*
@description: Medication supply logic for the larger example measures: how many days a medication order supplies,
  the span of dates it covers, and how many days of a window a set of orders covers.
@intent: One definition of medication coverage, so a measure can ask whether a patient was on a therapy, for how
  long, and for what share of a follow-up window. Written for this repository; not derived from any published
  measure library.
@scope: QI-Core 6.0.0 MedicationRequest. The days supplied come from the order's expected supply duration, else
  from its quantity and dosage. Refills multiply the supply.
@guidance: Overlapping supply periods count each day once. An order with no start date or no computable supply
  covers no days.
*/
library MedicationCoverage version '1.0.0'

using QICore version '6.0.0'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: How many doses a timing gives each day: the frequency over the period, converted to days.
@guidance: Returns null for a period unit it does not know.
*/
define function dosesPerDay(frequency Integer, period Decimal, unit String):
  case unit
    when 'min' then frequency * (1440.0 / period)
    when 'h' then frequency * (24.0 / period)
    when 'd' then frequency / period
    when 'wk' then frequency / (period * 7)
    when 'mo' then frequency / (period * 30)
    when 'a' then frequency / (period * 365)
    else null as Decimal
  end

/*
@description: A supply duration in days. A UCUM duration such as 90 'd' arrives as the calendar quantity 90 'day'.
@guidance: Returns null for a unit it does not know.
*/
define function inDays(Supply Quantity):
  case Supply.unit
    when 'd' then Supply.value
    when 'day' then Supply.value
    when 'wk' then Supply.value * 7
    when 'week' then Supply.value * 7
    when 'mo' then Supply.value * 30
    when 'month' then Supply.value * 30
    else null as Decimal
  end

/*
@description: The number of days a medication order supplies, refills included.
@guidance: The expected supply duration, in days, wins. Otherwise the dispensed quantity is divided by
  the daily dose: the dose (the high end of a dose range) times the doses per day.
*/
define fluent function daysSupplied(Request MedicationRequest):
  Request R
    let
      Dosage: First(R.dosageInstruction),
      Repeat: Dosage.timing.repeat,
      DoseAndRate: First(Dosage.doseAndRate),
      Dose: Coalesce(end of (DoseAndRate.dose as Interval<Quantity>), DoseAndRate.dose as Quantity),
      TimesOfDay: Count(Repeat.timeOfDay),
      PerDay: Coalesce(
        dosesPerDay(Coalesce(Repeat.frequencyMax, Repeat.frequency), Repeat.period, Repeat.periodUnit),
        if TimesOfDay > 0 then TimesOfDay * 1.0 else null),
      Fills: 1 + Coalesce(R.dispenseRequest.numberOfRepeatsAllowed, 0),
      PerFill: Coalesce(
        inDays(R.dispenseRequest.expectedSupplyDuration),
        R.dispenseRequest.quantity.value / (Dose.value * PerDay))
    return PerFill * Fills

/*
@description: The dates a medication order covers: from its validity start, else the date it was written, for the
  days it supplies.
*/
define fluent function supplyPeriod(Request MedicationRequest):
  Request R
    let
      StartDate: Coalesce(date from start of R.dispenseRequest.validityPeriod, date from R.authoredOn),
      Days: Truncate(R.daysSupplied())
    return
      if StartDate is null or Days is null or Days < 1 then null as Interval<Date>
      else Interval[StartDate, StartDate + Quantity { value: Days - 1, unit: 'day' }]

/*
@description: The number of days in a window covered by a set of supply periods, each day counted once.
*/
define function daysCovered(Periods List<Interval<Date>>, Window Interval<Date>):
  Coalesce(
    Sum((collapse (Periods Supply
      where Supply overlaps Window
      return Supply intersect Window)) Covered
      return (duration in days of Covered) + 1),
    0)

/*
@description: The share of a window's days covered by a set of supply periods, from 0 to 1.
*/
define function proportionOfDaysCovered(Periods List<Interval<Date>>, Window Interval<Date>):
  daysCovered(Periods, Window) / ((days between start of Window and end of Window) + 1)

/*
@description: The supply periods of a set of medication orders, leaving out orders with no computable period.
*/
define function supplyPeriods(Orders List<MedicationRequest>):
  Orders Order
    where Order.supplyPeriod() is not null
    return Order.supplyPeriod()

/*
@description: The first date in a list of supply periods.
*/
define function firstSupplyDate(Periods List<Interval<Date>>):
  Min(Periods Supply return start of Supply)
