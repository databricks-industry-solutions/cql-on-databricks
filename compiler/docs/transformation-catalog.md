# Transformation catalog

Each transformation the compiler applies, by stage, with the requirement behind it. For one program traced
through every stage, see [pipeline-walkthrough.md](pipeline-walkthrough.md).

## Normalize — IR rewrites

1. Library linking (`CONF-MEASURE-LINK`): flatten the dependency closure into one library, qualify
   cross-library references, drop unreachable definitions (`LibraryLinker`). Each overload of a function name is
   kept or dropped on its own, by the overload a call resolves to (`BUILD-COMPILE-LINK`).
2. Function inlining (`LANG-FUNCTION`): replace each function call with its body, arguments bound. An
   overloaded name resolves to the overload whose operand types are the ELM call's signature
   (`FunctionInliner.resolve`).
3. Let-query inlining (`LANG-QUERY-LET`): collapse a correlated query over a single source into its body, each
   read of its alias, `P` or `P.rank`, replaced by the source (`LetQueryInliner`).
4. Parameter binding (`LANG-PARAMETER`): substitute the default or the caller's override, at the
   parameter's declared precision (`ParameterResolver`).
5. Code and concept resolution (`LANG-TERMINOLOGY`): resolve codes and concepts to literals. A code used as a
   value becomes its System.Code (`CodeValue`); one in a retrieve filter or a membership test stays a reference
   (`ConceptResolver`).
6. Precision `In` (`LANG-INTERVAL-PRECISION`): a point `in` (or `during`) a container at a named precision is the
   point's unit interval included in it at that precision, when the container is an interval. The ELM's type says
   so where it has one; otherwise the typed IR does. Over any other container it fails loudly
   (`PrecisionInResolver`).
7. Model extension values (`BUILD-MODEL-EXTENSIONS`, `DATA-MODEL-SCHEMA`): a model element backed by an extension
   (`Patient.race`, its `ombCategory`) reads the `value[x]` slots the model's value type names, generated from the
   model info ([data-model.md](data-model.md) section 3.1, `ExtensionValueResolver`).
8. Uncertain durations, differences and ages (`LANG-INTERVAL-UNCERTAINTY`, `DEC-UNCERTAIN-INTEGER`): each becomes its
   low and high end (`UncertainEnd`), one value when its operands are as precise as the unit. A comparison or `in`
   decides the pair three-valued, `+` and `-` move both ends, and any other use reads its one value, null when an
   operand is coarser than the unit. A count in years is always one value. An age at any other precision is the
   duration in that unit (`UncertaintyResolver`, [language-semantics.md](language-semantics.md) section 3.1.1).
9. Type and encoding attribution (`ARCH-TYPE-ATTR`): each node's type, nullability and list encoding,
   computed on demand (`TypeEncoding`).

## Optimize — retrieve pushdown

10. Terminology pushdown (`ARCH-PUSHDOWN`): move value-set predicates from consumers onto the retrieve
   (`TerminologyPushdown`).
11. Date-range pushdown (`ARCH-PUSHDOWN`): fold date predicates into a literal range on the retrieve
   (`DateRangePushdown`).
12. Period-range pushdown (`ARCH-PUSHDOWN`): a coarse Period pre-filter as string comparisons, a
   non-lossy superset (`PeriodRangePushdown`).

## Lower — IR to Spark SQL

13. Schema from the model (`ARCH-NO-RUNTIME-SCHEMA`): every schema comes from types and the FHIR model,
    never from Spark.
14. Relation or array (`DATA-LIST-ENCODING`, `ARCH-GRAIN`): the relational lowering keeps lists as rows with `__ordinal`. It boxes to an array only at forced boundaries. The arrays lowering boxes each list define unless `lower.grain_first` is on.
15. Boxing boundaries (`ARCH-CONDITIONAL`): convert between relation and array where the type forces it. The relational lowering does this with `collect_list` and `posexplode`.
16. Empty, not null, by default (`LANG-LIST-NULL`): a list with no rows is empty. Under the arrays lowering, the `__is_null` sidecar marks a null list where it can be observed.
17. Multi-source order (`LANG-QUERY-MULTISOURCE`): carry `__ordinal` through joins and unions.
18. 3VL (`LANG-3VL`): boolean operations follow CQL's three-valued logic. `WHERE null` drops the row.
19. Conditionals (`ARCH-CONDITIONAL`): under the relational lowering, a list-valued `if` or `case` lowers to `UNION ALL` of branches filtered by
    `cqlTrue(condition)` and `not cqlTrue(condition)`. A scalar one lowers to `CASE`.
20. Singleton query source (`LANG-QUERY`): a query over a one-row source (the context resource)
    projects columns, with no scan or join. A query over one value that is null returns null.
21. Choice type (`LANG-CHOICE`): typed slots, as in FHIR `value[x]`. A FHIR choice element used whole (passed
    to a choice parameter, then returned, or read off each element of a list) is the choice of its populated slot,
    each converted to its System type, an `instant` a DateTime, and a FHIR type with no System member (`Timing`)
    kept as that type. A choice cast whose members are all one type, two QI-Core profiles of one resource, is
    dropped (`ChoiceArgumentCast`). An `is` a static type decides is a constant, and a `case` or `if` branch it
    rules out is not emitted.
22. `value[x]` projection (`LANG-CHOICE-MODEL`): only for genuine FHIR choice elements.
23. Typed-slot dispatch (`LANG-CHOICE-RESOURCE`): a bare `value[x]` reads the slot for the declared type. A
    heterogeneous choice can range over whole resources.
24. Lineage (`DATA-EXPORT`): a resource's identity is its type and its own `id`; a mixed list's handle carries
    `__resource_type` and `__resource_id`.
25. Code cardinality: read from the model whether a code element is single or a
    list, and lower membership to match.
26. Static type tests (`LANG-CHOICE-MODEL`): resolve `as` and `is` on `value[x]` against the model and
    fold the resulting literal tests, so no dead branch reaches the SQL.
27. Conditional as union over relations (`ARCH-COND-UNION`): a list-valued conditional with
    relation-valued branches lowers to `UNION ALL` of filtered branches, with no boxing. The relational lowering always does this. The arrays lowering does it only when `optimize.conditional_union` is on.
28. Value-set membership (`LANG-TERMINOLOGY`, `DATA-ENVIRONMENT-LAYOUT`): `in ValueSet(…)` is a semi-join
    against the value-set table. A list in a value set (ELM `AnyInValueSet`) is true when any element is. A list
    property returned as itself (`Encounter.type in "VS"`) is one membership test over the property. Any other list
    (a define, a query with a `where`, a query that returns another value) loads as `exists (codes X where X in
    "VS")`, so its `where` and `return` apply (`ElmCodec`).
29. System.Code (`LANG-TERMINOLOGY`): one struct, `{system, version, code, display, userSelected}`, for a declared
    code, a `Code { … }` instance, `ToCode` of a FHIR Coding and each of a Concept's `codes`. `ToCode` leaves
    `userSelected` null, as FHIRHelpers does. `~` and `in ValueSet` read it as a Concept of its one coding
    (`asConcept`). `=` compares the code, system, version and display: null on both sides is equal, null on one
    side makes the answer null (`codeEq`).
30. `with` and `without` (`LANG-QUERY-WITH`): a semi-join or anti-join filtered by `cqlTrue(such that)`. Under the arrays lowering, on the array path (a query over one value, or a list held in a row), each is `exists` or `not exists` of the related
    query filtered by `such that`.
31. `let` (`LANG-QUERY-LET`): under the arrays lowering, a carrier field per element on the array path. Under the relational lowering, a `let` is one value that its clauses read, written once as a column.
32. `return distinct` (`LANG-QUERY-RETURN`): dedupe with equality semantics.
33. `aggregate` (`LANG-QUERY-AGGREGATE`): fold the starting, step and result expressions in `__ordinal` order. The
    relational lowering writes a running sum of numbers as the start plus a sum. Any other fold to one value, and
    `R union { e }` from a null or empty start whose `e` reads `R` only as `Last(R)`, is a recursive common table
    expression over the input's rows numbered from 1 and stored. Step `n` joins the row step `n - 1` gave to input
    row `n`. A fold to one value carries the running value, and a fold that appends carries the last value added and
    the keys of the elements added, so a value equal to one is not added again. It refuses a fold that reads its list
    other than as `Last(R)`, any other list accumulator, a step deeper than one statement holds, and an aggregate over
    several sources, with a `return`, a `sort` or `let`s, and names each.
34. Mixed-precision comparison (`LANG-INTERVAL`): two dates or times compare at the precision both have. Equal
    there, and different in precision, is null (CQL Reference, Date and Time Operators).
35. Named precision (`LANG-INTERVAL-PRECISION`): a relation or point comparison that names a precision (`during
    day of`, `before day of`, `on or after day of`, `starts day of`) truncates both operands to it, then compares
    as above. `overlaps before` and `overlaps after` are an edge test and `overlaps`, both at the precision.
36. Discrete interval bounds (`LANG-INTERVAL`): turn open bounds on discrete types into closed ones, so
    every relation compares closed intervals (`sema/CqlInterval.scala`).
37. Quantities (`LANG-QUANTITY`): a `(value, unit)` struct. Arithmetic and comparison convert units.
38. Scan sharing (`ARCH-SCAN-SHARE`): under the array lowering each retrieve and the context frame are built once
    and read by name. The relational lowering shares the context frame only.
39. Hoisting (`ARCH-HOIST`, `ARCH-SQL-CSE`): a define read by several others is one view. A relationship's operands are columns of the side they read. The arrays lowering binds a repeated value once in the expression that reads it (`SqlCse`). The relational lowering makes a repeated value a column one level below its readers.
40. Context frame projection (`ARCH-GRAIN`): a define that reads the context resource projects only the
    fields it needs.
41. List membership (`LANG-LIST`): `in` and `contains` on a list are `exists` over it, with `<=>` for a primitive
    element and `codeEq` for a Code. A null element is in a list that holds a null, a null list holds nothing, and
    an element whose equality is null is not a match (CQL Reference, List Operators, In).
42. Date and time components (`LANG-DATETIME-COMPONENT`): `year from` and the others read the digits at the
    component's place in the ISO text, and null when the text is shorter than the component's precision.
43. A FHIR date's or dateTime's `.value` (`LANG-DATETIME-OFFSET`): read as FHIRHelpers.ToDate or ToDateTime reads
    it, at its own precision. A value at hour precision or finer is moved from its own offset to the evaluation
    offset. The model info reads some elements this way (`AdverseEvent.date`).
44. `collapse ... per` (`LANG-INTERVAL`): cut the next start and the last merged end to the `per` unit's precision,
    and join when the start is on or before the end plus the quantity. Both lowerings accept the same `per` forms. The arrays lowering computes the join with `make_interval`. Only a DateTime list
    `per 1 <unit>` and a Date list `per 1 day` lower. Every other `per` is refused.
46. `expand ... per` (`LANG-INTERVAL`): each point from an interval's low to its high, one unit apart, as a unit
    interval, over a list deduplicated and in order (`sequence`). Only a Date interval `per 1 day` and an Integer
    interval `per 1` lower. A DateTime interval and every other `per` is refused.
45. Measure observation targets (`BUILD-CLIENT-OBSERVATION`): after Load and before Normalize, a target that names a
    function gets a define of that name (`MeasureObservation`). An episode function is applied to each member of
    the population it observes less that population's exclusions, with `return all`: the population the request
    states for it (a ratio measure's Denominator or Numerator), else `"Measure Population" except "Measure Population
    Exclusions"`. A patient function is called with no argument. The function keeps its body under an internal name.

## Schedule

41. Deterministic order (`CORE-DETERMINISM`): sort the define graph in a stable order, ties broken by
    name.
42. Materialization (`DATA-MATERIALIZE`): pick which defines become stored barriers and which stay
    views ([data-format.md](data-format.md) section 6).
