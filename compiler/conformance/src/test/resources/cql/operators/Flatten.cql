library Flatten version '1.0.0'

// Gap (LANG-LIST): `flatten` fails at Normalize (`UnknownExpr(Flatten)`). HL7 CQL 1.5.3 Reference, List Operators,
// Flatten: a list of lists becomes one list of their elements, in order. The larger example measures use it to
// gather the encounters that follow each index visit.

define "FlattenLists": flatten { { 1, 2 }, { 3 }, List<Integer>{} }                                  // {1, 2, 3}
define "FlattenFromQuery": flatten (({ 1, 2 }) X return { X, X * 10 })                               // {1, 10, 2, 20}
define "FlattenEmpty": flatten List<List<Integer>>{}                                                 // {}
