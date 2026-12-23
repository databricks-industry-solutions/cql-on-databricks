library MultiSourceSingleValue version '1.0.0'

// A query whose sources are all single values is one value (LANG-QUERY-MULTISOURCE). CQL Developer's Guide,
// Non-Retrieve Queries: if any source is a list the result is a list, and if all sources are null the result is null.
// CQF 4.8.0 holds a null single source as an empty list, so the product of the sources is empty and the query is null
// when any one source is null, even where the return would not read it (the Coalesce cases).

define "Change":
  from (First({ 3, 7 })) A, (Last({ 10, 20 })) B
    let D: A - B
    return D                                                                     // -17
define "TupleSources":
  from (First({ Tuple { v: 3 }, Tuple { v: 9 } })) F, (Last({ Tuple { v: 10 }, Tuple { v: 20 } })) L
    let C: F.v - L.v
    return C                                                                     // -17
define "FirstNull":
  from (First(({ 3, 7 }) X where X > 10)) A, (Last({ 10, 20 })) B
    return Coalesce(A, B)                                                        // null
define "SecondNull":
  from (First({ 3 })) A, (Last(({ 10, 20 }) Y where Y < 0)) B
    return Coalesce(A, B)                                                        // null
define "BothNull":
  from (First(({ 3, 7 }) X where X > 10)) A, (Last(({ 10, 20 }) Y where Y < 0)) B
    return Coalesce(A, B, 0)                                                     // null
define "Kept":
  from (5) A, (7) B
    where A < B
    return A + B                                                                 // 12
define "Dropped":
  from (5) A, (7) B
    where A > B
    return A + B                                                                 // null
define "NoReturn":
  from (1) A, (2) B                                                              // Tuple { A: 1, B: 2 }
define "ThreeSources":
  from (1) A, (Last({ 10, 20 })) B, (First({ 100 })) C
    let S: A + B
    return S + C                                                                 // 121
