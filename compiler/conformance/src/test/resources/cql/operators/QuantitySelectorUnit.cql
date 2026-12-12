library QuantitySelectorUnit version '1.0.0'

// Date-time arithmetic with a quantity built by a selector whose unit is a literal, `Quantity { value: n, unit:
// 'hour' }`, inside a query, where it lowers without a function call (LANG-QUANTITY). HL7 CQL 1.5.3 Reference, Date
// and Time Operators, Add: a date-time plus a time-valued quantity moves it by that many units.

define "PlusHoursInQuery":
  ({ 5, 30 }) N
    return hours between @2026-01-01T10:00:00.000 and (@2026-01-01T10:00:00.000 + Quantity { value: N, unit: 'hour' })
                                                                                 // {5, 30}
define "MinusDaysInQuery":
  ({ 2 }) N
    return @2026-03-01 - Quantity { value: N, unit: 'day' }                    // {@2026-02-27}
