library IntervalIsPointType version '1.0.0'

// LANG-CHOICE-MODEL, LANG-INTERVAL: `is` of an interval tests its point type. HL7 CQL 1.5.3 Reference, Type Operators,
// Is: true when the argument is of the type. An Interval<Quantity> is not an Interval<DateTime>, so a choice helper
// with the arms in QICoreCommon's order (DateTime, Interval<DateTime>, Quantity, Interval<Quantity>) gives an
// Interval<Quantity> its own arm. CQF 4.8.0 answers true for `Interval[50 'a', 51 'a'] is Interval<DateTime>`, and the
// fixture declares that (CONF-REF-DEVIATION).
//   Range Kind:     Interval<Quantity>
//   Period Kind:    Interval<DateTime>
//   Duration Kind:  Quantity

define function kind(c Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>):
  case
    when c is DateTime then 'DateTime'
    when c is Interval<DateTime> then 'Interval<DateTime>'
    when c is Quantity then 'Quantity'
    when c is Interval<Quantity> then 'Interval<Quantity>'
    else 'none'
  end

define "Range Kind": kind(Interval[50 'a', 51 'a'])
define "Period Kind": kind(Interval[@2026-01-01T00:00:00, @2026-01-02T00:00:00])
define "Duration Kind": kind(10 'd')
