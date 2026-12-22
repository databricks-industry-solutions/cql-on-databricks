library ListReductionsOverArrays version '1.0.0'

// LANG-LIST: exists, Count, First, Last, the indexer, In and singleton from over a list value: a null list, null
// elements, an index out of range, and a define's list of Dates and DateTimes. HL7 CQL 1.5.3 Reference, List
// Operators. Expected values are in the comments.

// The array lowering answers the two below null and true, a declared arrays-only deviation.
define "ExistsNullList": exists (null as List<Integer>)                              // false
define "ExistsOnlyNulls": exists { null as Integer, null as Integer }                // false
define "ExistsSomeValue": exists { null, 1 }                                         // true
define "CountNullList": Count(null as List<Integer>)                                 // 0
define "CountSkipsNulls": Count({ null, 1, null, 2 })                                // 2
define "FirstIsNull": First({ null, 2 })                                             // null
define "LastIsNull": Last({ 1, null })                                               // null
define "IndexPastEnd": ({ 1, 2, 3 })[5]                                              // null
define "IndexNegative": ({ 1, 2, 3 })[-1]                                            // null
define "IndexNullElement": ({ 1, null })[1]                                          // null
define "NullInListWithNull": (null as Integer) in { 1, null }                        // true
define "NullInListWithoutNull": (null as Integer) in { 1 }                           // false
define "InNullList": 2 in (null as List<Integer>)                                    // false
define "InSkipsNullElement": 3 in { 1, null, 3 }                                     // true
define "SingletonOfEmpty": singleton from List<Integer>{}                            // null
define "SingletonOfNull": singleton from { null as Integer }                         // null
define "SingletonOfOne": singleton from { 7 }                                        // 7

// A define's list of Dates and of DateTimes, read whole by a reader.
define "Dates": { @2020-01-15, @2021-02-03, @2022-03-04 }
define "FirstDate": First("Dates")                                                   // @2020-01-15
define "LastDate": Last("Dates")                                                     // @2022-03-04
define "SecondDate": "Dates"[1]                                                      // @2021-02-03
define "DateTimes": { @2020-01-15T10:00:00.000, @2020-01-16T11:30:00 }
define "FirstDateTime": First("DateTimes")                                           // @2020-01-15T10:00:00.000
define "LastDateTime": Last("DateTimes")                                             // @2020-01-16T11:30:00

// Each row's own list: a list element of a tuple, one of them null.
define "Rows": { Tuple { l: { 1, null, 3 } }, Tuple { l: null as List<Integer> } }
define "CountPerRow": "Rows" R return all Count(R.l)                                 // { 2, 0 }
// The array lowering answers this one { true, null }, a declared arrays-only deviation.
define "ExistsPerRow": "Rows" R return all exists R.l                                // { true, false }
define "FirstPerRow": "Rows" R return all First(R.l)                                 // { 1, null }
define "ThreeInPerRow": "Rows" R return all (3 in R.l)                               // { true, false }
define "SingletonPerRow": "Rows" R return all singleton from (R.l R2 where R2 = 3)    // { 3, null }
