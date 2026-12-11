library Flatten version '1.0.0'

// `flatten` (LANG-LIST). HL7 CQL 1.5.3 Reference, List Operators, Flatten: a list of lists becomes one list of their
// elements, in order; null when the argument is null. The Java CQF reference skips a null inner list.

define "FlattenLists": flatten { { 1, 2 }, { 3 }, List<Integer>{} }                                  // {1, 2, 3}
define "FlattenFromQuery": flatten (({ 1, 2 }) X return { X, X * 10 })                               // {1, 10, 2, 20}
define "FlattenEmpty": flatten List<List<Integer>>{}                                                 // {}
define "FlattenNullInner": flatten { { 1 }, null as List<Integer>, { 2 } }                           // {1, 2}
define "FlattenNull": flatten (null as List<List<Integer>>)                                          // null
