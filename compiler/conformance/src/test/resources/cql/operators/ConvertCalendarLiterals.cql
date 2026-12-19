library ConvertCalendarLiterals version '1.0.0'

// LANG-QUANTITY: a conversion from a calendar keyword is null. FHIRHelpers' ToQuantity gives a UCUM duration code its
// calendar name (`d` is `day`), and CQF's UCUM service rejects the name, so its convertQuantity returns null. The CQL
// translator writes a calendar target as its UCUM symbol (`'day'` is `'d'`), so CQF converts to it and a target
// keyword never reaches the conversion. See QuantityForms.convert.

define "DaysToDaysSymbol": convert 30 days to 'd'        // null
define "WeeksToDaysSymbol": convert 2 weeks to 'd'       // null
define "DaysSymbolToDayName": convert 30 'd' to 'day'    // 30 'd': the target is written as 'd'
