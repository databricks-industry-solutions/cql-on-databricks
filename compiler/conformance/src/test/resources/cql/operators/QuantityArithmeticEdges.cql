library QuantityArithmeticEdges version '1.0.0'

// Arithmetic of quantities beyond `+`, `-`, `*` and `/` (LANG-QUANTITY): negation, absolute value, predecessor and
// successor act on the value and keep the unit, `mod` and `div` of two quantities in one unit give that unit, and a
// number used as a quantity is in unit '1'. A null quantity gives null, and so does a zero divisor. A
// unit read from a list element is known only per row.

define "NegateLiteral": -(2.5 'mg')
define "NegateNull": -(null as Quantity)
define "NegateRowUnit": -(First({ 3 'g', 1 'mg' }))
define "AbsRowUnit": Abs(First({ -2 'mg', 1 'g' }))
define "AbsNull": Abs(null as Quantity)
define "ModuloSameUnit": 10 'g' mod 3 'g'
define "ModuloByZero": 1 'g' mod 0 'g'
define "ModuloRowUnits": First({ 10 'g' }) mod First({ 4 'g' })
define "DivNegative": -7 'cm' div 2 'cm'
define "DivRowUnits": First({ 10 'g' }) div First({ 3 'g' })
define "PredecessorRowUnit": predecessor of First({ 1 'g' })
define "SuccessorLiteral": successor of 1.5 'cm'
define "QuantityDividedByInteger": 10 'g' / 4
define "QuantityTimesDecimal": 2 'g' * 2.5
define "QuantityDividedByNullInteger": 10 'g' / (null as Integer)
define "NegatedCompares": -(1 'cm') < 0 'cm'
