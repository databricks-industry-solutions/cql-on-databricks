library AggregateProductEdges version '1.0.0'

// LANG-AGGREGATE-FUNCTIONS: products wider than a DOUBLE holds exactly. Expected values are in the comments.

// HL7 CQL 1.5.3 Reference, Aggregate Functions, Product: the exact product. A DOUBLE holds about 15.9 significant
// digits, so the product of logarithms loses the last digits of a wide product.
define "ProductDecimalWide": Product({ 123456.789, 987654.321 })                    // 121932631112.635269
define "ProductLongWide": Product({ 3037000499L, 3037000499L })                     // 9223372030926249001L
// Within the exact range: the largest square an Integer holds.
define "ProductIntegerEdge": Product({ 46340, 46340 })                              // 2147395600
