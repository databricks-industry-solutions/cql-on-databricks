library AggregateProductEdges version '1.0.0'

// LANG-AGGREGATE-FUNCTIONS: products wider than a DOUBLE holds exactly, a list with no value, and a product with 8
// places. Expected values are in the comments.

// HL7 CQL 1.5.3 Reference, Aggregate Functions, Product: the exact product. A DOUBLE holds about 15.9 significant
// digits, so these products need the exact type.
define "ProductDecimalWide": Product({ 123456.789, 987654.321 })                    // 121932631112.635269
define "ProductLongWide": Product({ 3037000499L, 3037000499L })                     // 9223372030926249001L
// The largest square an Integer holds.
define "ProductIntegerEdge": Product({ 46340, 46340 })                              // 2147395600
// Aggregate Functions: a list with no value left gives null. A null item among values is covered by AggregateFunctions'
// ProductIgnoresNulls, where CQF 4.8.0 deviates.
define "ProductAllNull": Product({ null as Integer, null as Integer })               // null
define "ProductEmpty": Product(List<Decimal>{})                                      // null
define "ProductNegative": Product({ -2.5, 4.0, -1.5 })                               // 15.0
// A Decimal holds 8 places, and the product keeps them.
define "ProductEightPlaces": Product({ 1.23456789, 1.0 })                             // 1.23456789
