library AggregateEdges version '1.0.0'

// LANG-AGGREGATE-FUNCTIONS: aggregates the relational lowering has no exact form for without a lambda. It refuses
// them at run time, and the array lowering answers as the reference does. Expected values are in the comments.

// HL7 CQL 1.5.3 Reference, Aggregate Functions, Min and Max: @2012 against @2012-05-01 is uncertain, so the reference's
// fold keeps its running value, the first element.
define "MaxMixedPrecisionUncertain": Max({ @2012, @2012-05-01 })                    // @2012
define "MinMixedPrecisionUncertain": Min({ @2012-05-01, @2012 })                    // @2012-05-01
define "MaxMixedPrecisionUncertainReversed": Max({ @2012-05-01, @2012 })
define "MinMixedPrecisionUncertainReversed": Min({ @2012, @2012-05-01 })

// Aggregate Functions, Product: the exact product. A DOUBLE holds about 15.9 significant digits, so the product of
// logarithms loses the last digits of a wide product.
define "ProductDecimalWide": Product({ 123456.789, 987654.321 })                    // 121932631112.635269
define "ProductLongWide": Product({ 3037000499L, 3037000499L })                     // 9223372030926249001L
// Within the exact range: the largest square an Integer holds.
define "ProductIntegerEdge": Product({ 46340, 46340 })                              // 2147395600
