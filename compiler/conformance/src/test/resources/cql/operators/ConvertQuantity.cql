library ConvertQuantity version '1.0.0'

// LANG-QUANTITY: `convert` of a quantity to a commensurable unit. HL7 CQL 1.5.3 Reference, Quantity Operators,
// ConvertQuantity: the quantity in the target unit, null when the source is null.

define "WeeksToDays": convert 2 'wk' to 'd'                       // 14 'd'
define "DaysToDays": convert 30 'd' to 'd'                        // 30 'd'
define "HoursToDays": convert 36 'h' to 'd'                       // 1.5 'd'
define "NullToDays": convert (null as Quantity) to 'd'            // null
