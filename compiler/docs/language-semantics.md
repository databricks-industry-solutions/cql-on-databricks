# Language Semantics

This page states the CQL semantics that the compiler must keep. Mistakes with nulls, dates, and units give wrong rates without any error. The authority is the CQL Reference (the operator definitions), not the CQL Author's Guide.

The compiler applies CQL semantics through its own lowering rules, never straight onto Spark operators, because Spark's defaults differ from CQL on nulls, dates, and units. [relational-algebra.md](relational-algebra.md) explains the algebra those rules are written in, and why relational algebra alone can't express CQL. Requirement IDs (`LANG-*`) sit beside the rules they name. The registry is [requirements.md](requirements.md).

## 1. Three-Valued Logic

CQL booleans are `true`, `false`, or `null` (`LANG-3VL`). CQL's three-valued logic resembles SQL's but is not the same, so don't assume Spark's boolean semantics match. A conditional treats a null condition as not true and takes the `else` branch. The truth test is `cqlTrue(x)`, which is true only when `x` is exactly `true`. Its negation, `not cqlTrue(x)`, covers both `false` and `null`. Every boolean-producing CQL operator lowers through these rules (`sema/Bool3.scala`, and the lowering in `SqlColumnLowering`).

`=` (equality) and `~` (equivalence) are different operators, especially around nulls and precision.

### Equivalence

Equivalence (`~`) is total, so it never returns null (`LANG-EQUIV`). The per-type rules live in `SqlColumnLowering.equivAt`:

- **String:** Lower-cased, with each `[ \t\r\n]` treated as a space. `'a\tb' ~ 'a b'` is true. `'a b' ~ 'a  b'` is false, because runs aren't collapsed and ends aren't trimmed.
- **Decimal:** Rounded to 2 places.
- **Other types:** Null-safe equality on the canonical encoding.

`distinct` and `in` use equality, not equivalence (CQL Reference). So `'diabetes' in { 'Diabetes' }` is false.

Two FHIR resources of one type are compared by id (`LANG-EQUIV-RESOURCE`). CQL compares a structured value element by element (Comparison Operators, Equal and Equivalent). The data holds one resource of a type per id. Two resources with one id are therefore one resource, and resources with different ids differ. `E !~ F` over two retrieves of `Encounter` is true when they are different encounters. Ids are compared as written, so `~` doesn't fold their case.

The CQF reference (4.8.0) does no whitespace normalization in string equivalence. The compiler follows the spec and declares the difference on the fixture (`CONF-REF-DEVIATION`).

## 2. Lists

CQL lists are ordered and allow duplicates (`LANG-LIST`). The default encoding is a relation with one row per element. Spark has no row order across a shuffle, so every relation-encoded list has an `__ordinal` column, which every operator that makes or reads a list keeps. Some constructs force the array encoding. The encoding is tracked, and it is converted at boundaries with `explode` and `collect_list` ([data-contract.md](data-contract.md#physical-values)).

`in` and `contains` test membership with equality, and two nulls are equal. A null element is in a list that holds a null. A null list holds nothing, so the answer is false. An element whose equality with the given one is null is not a match (CQL Reference, List Operators, In).

### Null and Empty Lists

A relation-encoded list shows two different CQL values the same way, with no rows for the subject. An empty list has the subject with no elements. A null list means the define is null for that subject. A retrieve never yields a null list, only an empty one (`LANG-LIST-NULL`). A list can still be null, for example from `if C then [Encounter] else null`, and a few operators care about the difference.

Three states can be recovered without collecting elements per subject. Empty or not comes from row presence, through a semi-join or anti-join against the relation's subjects, as `exists` does. Null or not comes from the define's condition, a per-subject boolean that never needs the rows:

| Subject state | Null | Rows | List value |
|---|---|---|---|
| Condition false | `true` | None | Null |
| Condition true, no elements | `false` | None | Empty |
| Condition true, elements | `false` | One or more | Non-empty |

Only these consumers tell a null list from an empty one (`LANG-LIST-NULL-STATE`):

- `IsNull` and `IsNotNull` over a list, where `{} is null` is false.
- List `=` and `~` against a null operand.
- `Coalesce(list, …)`, where a null list falls through to the next operand and `{}` does not.
- The output boundary, which renders null or `[]`.

Every other list consumer treats null and empty the same. These include `exists`, `Count`, `First`, `Last`, `singleton from`, `in`, `Sum`, `Min`, `Max`, and `Avg`. `Count` is 0 for both.

Every `if C then [X]` with no `else` is nullable, because ELM fills in `else null`.

Many whole-list operators are relational reductions. They can run at subject grain, without boxing the list into an array (`ARCH-RELATION-REDUCE`). A box is still needed for a list inside a tuple, for a nested list, and for a positional `Indexer`. Only `Count` and `exists` run at relation grain today:

| Operator | At relation grain |
|---|---|
| `Count` | `count(__val)` per subject, or `count(DISTINCT __val)` after `return distinct`, and 0 for a subject with no rows |
| `exists` | A presence join |
| `First`, `Last` | Arg-min or arg-max by `__ordinal` per subject |
| `Sum`, `Min`, `Max`, `Avg` | `GROUP BY __subject_id` |
| `in` | A semi-join on `__val` |
| `union`, `intersect`, `except` | Relation set operations |

### Aggregate Functions

The CQL aggregate functions reduce a list to one value: `Count`, `Sum`, `Min`, `Max`, `Avg`, `Median`, `Mode`, `Variance`, `StdDev`, `PopulationVariance`, `PopulationStdDev`, `Product`, `GeometricMean`, `AllTrue`, and `AnyTrue` (`LANG-AGGREGATE-FUNCTIONS`). They ignore null elements. All of them except `Count`, `AllTrue`, and `AnyTrue` return null for an empty list or for a list with only nulls (CQL Reference, Aggregate Functions). `Count` is then 0, `AllTrue` is true, and `AnyTrue` is false. `Min` and `Max` compare with CQL ordering, so they work on dates, times, and quantities, not only numbers. An uncertain comparison, such as `@2012` against `@2012-05-01`, keeps the running value, as the reference does.

A list of quantities in one unit keeps that unit. A list in mixed units goes to its coarsest unit through the UCUM table (`sema/Ucum.scala`). For example, `Sum({ 1 'g', 500 'mg' })` is `1.5 'g'`. A unit that the table doesn't list gives null, unless the whole list shares it. `Product` and `GeometricMean` over quantities fail loudly (`UnsupportedNode`), because they need compound-unit algebra, which the compiler does not implement.

## 3. Intervals and Temporal Precision

CQL dates and times have a precision: year, month, day, or time. A comparison can be null when the precision is too coarse to decide. Spark `DATE` and `TIMESTAMP` values have no precision, so the compiler stores precision as data (`LANG-INTERVAL`). It implements temporal comparison and the interval algebra (`during`, `overlaps`, `meets`, `before`, `after`, `same X as`, `included in`, and the rest) itself, in SQL and in the runtime UDFs. It never maps them onto native Spark date operators. Intervals are typed, and each end can be open or closed.

An interval whose low and high are both null is null, as the CQF reference reads it. The rule reads the interval's own bounds and never the translator type. So it holds for a selector, for an interval rebuilt from a choice's bounds, and for an interval built from data alike. The Reference's Point From calls `Interval[null, null]` "the maximum interval." The compiler follows CQF so that its results match the reference engine that tests the measures. A single closed null bound still counts as the point type's minimum or maximum (Interval Operators, Start and End), where the Reference and CQF agree.

The translator converts an interval `X` to another point type, or an interval of a choice to an interval of one member, as `Interval[f(X.low), f(X.high)]` with `X`'s closedness. The IR holds that as `IntervalPromotion(X, interval)`. The compiler keeps `X`'s closedness, so the promoted bounds count as `f` of `X`'s start and end.

`collapse` merges the intervals of a list that overlap or meet, in order of their starts. Without `per`, two intervals meet when the next start is on or before the successor of the last merged end, at the point's own unit. With `per`, the next start and the last merged end are first cut to the `per` unit's precision. They join when the start is on or before the end plus the quantity. A merged interval keeps its own bounds.

The compiler supports `per` only where that rule and the CQF reference agree. A DateTime list supports `per 1` of a year, month, day, hour, minute, or second. A Date list supports `per 1 day`. It refuses every other `per` with `UnsupportedNode`: any Integer or Decimal `per`, a Date list per months, years, weeks, or more than 1 day, a DateTime list per N above 1, per weeks, or per milliseconds, and any `per` that is not a literal quantity.

The three sources differ outside those cases. The CQL Reference's pseudo-code aligns to `per`-sized partitions from the first start. CQF 4.8.0 adds `per` to each end, merges on overlaps or meets, and can keep the extended end. Only for a temporal `per 1` does it compare the original intervals at the unit's precision. So `collapse {[@2026-01-01, @2026-01-02], [@2026-01-05, @2026-01-06]} per 2 days` is one interval in CQF and two under the successor rule.

Two intervals are equal when their starts and ends are equal (Comparison Operators, Equal). `union`, `distinct`, `intersect`, and `except` over intervals of plain or temporal points compare them this way, and they keep the first of equal intervals. An interval with an unknown start or end equals no interval, because `Equal` of it is null, so each one is kept.

`expand` gives the unit intervals of size `per` that cover the intervals of a list, once each and in order, or the points of one interval. The compiler lowers a Date interval with no `per` or with `per 1 day`, and an Integer interval with no `per` or with `per 1`, where the CQL Reference and CQF agree. An interval with a null bound raises an error at run time, as it does in CQF, since it runs to the point type's maximum. The compiler refuses `expand` over DateTime intervals. The CQL Reference cuts both bounds to the `per` unit and keeps each unit from the first to the last. So `expand { Interval[@T10:00, @T12:30] } per hour` is three intervals. CQF 4.8.0 cuts the bounds and drops the last unit. A stay from `2026-03-01T10:00` to `2026-03-04T09:00` is therefore three days in CQF and four by the Reference.

### Named Precision

An interval operator or a point comparison can name a precision, as in `X during day of Y` or `X on or before day of Y` (`LANG-INTERVAL-PRECISION`). ELM gives the precision as an attribute on `IncludedIn`, `Overlaps`, `OverlapsBefore`, `OverlapsAfter`, `Includes`, `Starts`, `Ends`, `Before`, `After`, `SameOrBefore`, `SameOrAfter`, and `SameAs`. The precision belongs to the comparison, so both operands are truncated to it before they are compared. Without that truncation, a coarse bound against a fine value returns null, and two values on the same day compare by their times.

`X overlaps before Y` means that `X` starts before `Y` and overlaps it. `X overlaps after Y` means that `X` ends after `Y` and overlaps it. Both halves use the named precision (CQL Reference, Interval Operators).

### Uncertain Durations, Differences, and Ages

A date or time known only to some precision stands for every instant in that span (`LANG-INTERVAL-UNCERTAINTY`, CQL Reference, Date and Time Operators, Duration and Difference, and Clinical Operators, CalculateAgeAt).

- **Precise operands:** An operand at least as precise as the unit gives one value, with a missing component read as its first value. `years between @1980 and @2024-06-01` is 44, and `years between @1980-07-15 and @2024` is 43.
- **Coarse operands:** An operand less precise than the unit gives an uncertainty interval. Each operand is taken at the unit's precision. A finer operand is cut to it, and a coarser one takes its first or last value there. `months between @1980 and @2024-06-01` is 522 to 533.
- **Comparisons:** A comparison (`<`, `<=`, `>`, `>=`, `=`) or an `in` with the interval is true or false when every value agrees, and null otherwise. `>= 520` is true, and `>= 530` is null.
- **Arithmetic:** `+` and `-` move both ends. The reference refuses arithmetic on an uncertainty interval, so no conformance test checks it.
- **Other uses:** Any other use, including a define's returned value, gives the one value when the operands are precise enough for the unit, and null otherwise (`DEC-UNCERTAIN-INTEGER`). The reference returns the interval.
- **Years:** A count in years is always one value, since every date and time is at least year-precise. An age in years therefore lowers as it always did.
- **Smaller units:** An age in months, weeks, days, hours, minutes, or seconds is the duration in that unit between the birth date and the date given (CalculateAgeAt). A birth date known to the year gives an age in months that is an uncertainty interval. A birth date with no time gives an age in hours that is one value.

The `UncertaintyResolver` pass (Normalize) turns each such node into its two ends. Lowering then computes the ends from the operands' precision at run time.

### Components and Literals

`year from X`, `month from X`, and the other component extractors return one component of a date, time, or date-time as an Integer. They return null when `X` is null or less precise than the component (`LANG-DATETIME-COMPONENT`, CQL Reference, Date and Time Operators, Component From). A date, date-time, or time lowers as its ISO text, cut at its precision. So a component is the digits at its place when the text reaches that precision, and null when it does not.

### Date-Time Offsets

A date-time with no offset takes the offset of the evaluation request (CQL Reference, Types, DateTime). A run sets that offset with the `evaluation.offset` setting, written as `+hh:mm` or `-hh:mm`. It is `+00:00` when the run sets none. The client takes it from `evaluation_offset("+05:30")`, from the Spark conf `spark.cqldatabricks.evaluationOffset`, or from the environment variable `CQL_DATABRICKS_EVALUATION_OFFSET` (`LANG-EVALUATION-OFFSET`). The compiler writes it into the SQL as a literal. The compiler stores a date-time with no offset as a plain value in the evaluation offset. A define that reads another reads that plain value, and so does a stored result, which later runs take as an input (`LANG-DATETIME-OFFSET`).

A date-time can have an offset of its own. Examples are a FHIR date-time read from data, text converted with `ToDateTime` of a String, and a date-time literal with an offset, such as `@2024-03-01T23:30:00.000-05:00`. A literal whose offset is computed, not written, fails the compile. A comparison, an ordering, or a duration moves such a value to the evaluation offset first, when the value has hour precision or finer. So `2024-07-01T23:30:00-05:00` is `2024-07-02T04:30:00` in UTC. Two values in different offsets then compare, order, and subtract by instant, as the reference does. A value of day precision or coarser never moves.

The compiler holds a Date or DateTime as `STRUCT<ts, p, off>` (`plan/TemporalForms.scala`, `EXEC-CANON-TYPE`). `ts` is the value's own wall-clock time, and `off` is its own offset, which is null for the evaluation offset. The value keeps both while its define computes it:

- **Named precision below hour:** A comparison at a named precision below hour, such as `same day as` or `before day of`, compares each value in its own offset. So it compares each value's own calendar date, as the reference does.
- **Date from and components:** `date from` and the component extractors read the value in its own offset, as the reference does.
- **Everything else:** Every other comparison, ordering, or duration moves a value of hour precision or finer to the evaluation offset with `timestampadd`. So no form reads the session time zone.
- **Stored defines:** A define stores a date-time as its text in the evaluation offset, with no offset of its own. A define that reads it therefore reads the moved value, and `date from` reads the date in the evaluation offset. No conformance test checks that case against the reference.

`DateTimeOffsetPrecision` checks these rules over literals, and `FhirDateTimeOffsetData` checks them over data. The compiler matches the reference on every offset cell. Its one deviation in `FhirDateTimeOffsetData`, `Starts At 04:30 UTC`, concerns seconds and milliseconds (section 14). `DateTimeEvaluationOffset` runs at `+05:30`, and the compiler matches the reference there too.

A reader of a define's result reads through a read projection (`SqlValueRead`). Each define shape publishes it as `valueRead`, a SQL expression over `__val`. The projection appends the evaluation offset to each millisecond-precision date-time that the value's type reaches. Those are the value itself, an interval's bounds, a list's elements, and a tuple's elements. The offset is the run's evaluation offset, as a literal. A coarser date-time keeps no offset, as the reference renders it. The client's `exec()` frames and the conformance harness read through this projection (`DateTimeOffsetReturned` checks it). A date-time inside a Choice value reads with no offset.

## 4. Quantities and Units

A CQL quantity has a unit. Arithmetic and comparison need UCUM conversion (`LANG-QUANTITY`, `sema/Ucum.scala`). A quantity is a struct of `value` and `unit`.

A FHIR quantity becomes a System quantity the way FHIRHelpers 4.0.1 `ToQuantity` makes it. Its unit is its `code`, else its `unit`, else `'1'`. A UCUM duration code is read as its calendar unit (`ToCalendarUnit`: `d` is `day`, `wk` is `week`, and `a` is `year`). A comparison of a quantity whose unit is known only per row with one of a known unit scales the first to the second's unit. It is null when the two units are not commensurable.

ELM's `Instance` builds a typed value from named slots, usually in FHIRHelpers (`ToQuantity`, `ToRatio`, `ToCode`). The IR node keeps the declared type, so it types as the System type and lowers to the canonical struct (`LANG-INSTANCE`).

## 5. Terminology

Value sets are expanded outside the compiler. The compiler reads them as semi-joins against the value-set table, never as per-row service calls (`LANG-TERMINOLOGY`, `DATA-TERMINOLOGY-ADAPTER`). A value set can be passed as a function argument, and its binding survives inlining (`LANG-FUNCTION-TERMINOLOGY`).

A Concept is held as the CodeableConcept struct that FHIRHelpers' `ToConcept` keeps, with its codings and its text. A conditional that gives a Concept, such as `if M.medication is Concept then M.medication as Concept else null`, is a `CASE` over that struct. A null Concept has the same layout.

A membership test reads one expansion (`LANG-VALUESET-VERSION`). The CQL Author's Guide (Valuesets) says that "if the binding specifies a valueset version, then the expansion set must be derived from that specific version." So a declaration with `version '<v>'` reads only the rows whose `version` is `<v>`. With no version, the guide says to use "the most current published version." A version is free text with no order in the compiler, so the compiler cannot tell which version is most current. An unpinned value set must therefore hold one version. Several versions fail the run, rather than merge their codes or guess. A value set that no relation holds also fails the run. Otherwise it would match no code and under-count every population that retrieves through it. The check is in the emitted SQL. The rows are read through one aggregate that checks them and collects the codes, so it holds on every compute and for every relation, with no extra statement. The check fires whenever the membership is evaluated over data rows. With no data rows, the value set cannot change an answer. A membership test reads its value set from the first relation in the terminology precedence that holds it (`LANG-VALUESET-VERSION`). One library that declares a value set with different versions fails the compile.

## 6. Choice Types

A `Choice<T1, T2, …>` holds a value of one of several known types. Choices come from conditionals with different branch types, from `union` of differently typed lists, and from FHIR `value[x]` (`LANG-CHOICE`). A choice is encoded as typed slots, one per type, with one populated per row. `as`, `is`, and implicit conversions read the slot for the target type and give null on a mismatch.

A FHIR choice element used whole, such as `Condition.onset` passed to a function whose parameter is a choice, is the choice of the members its `value[x]` slots hold. Each slot is converted to its System type, and the populated slot is the value.

- **Model choices (`LANG-CHOICE-MODEL`):** `value[x]` slots are used only for an element that is a choice of its own type, as the model says. For example, `quantity` is a choice of ServiceRequest but a plain Quantity of MedicationDispense. A choice that a profile fixes to one primitive type, read for its `value` (`O.effective.value`), is the one of its primitive slots that is present. On a single-type element such as `Encounter.status`, `as` and `is` are ordinary navigation.
- **Quantities:** The compiler reads a FHIR Quantity as the System Quantity that FHIRHelpers makes of it. A value that the translator types as a FHIR Quantity, and that the plan already reads as a System Quantity, keeps the System type through a query's `return`, a `First`, and a define, and in the defines that read it. Range and Period keep the translator's type. So `C.value as Quantity` under the FHIR model, returned from a query over components and compared with `130 'mm[Hg]'`, is read once, as a System Quantity. `FhirComponentValueAsQuantity` pins it.
- **Other members:** An `as` to another member of a choice is null (Type Operators, As). For example, `(E as AllergyIntolerance)`, where `E` is a `Choice<AllergyIntolerance, Condition>` that holds a Condition, is null. An element read off that null is a null of the element's type. So `(E as AllergyIntolerance).verificationStatus ~ c` is false, and `... is not null` is false.
- **Conditionals:** The `then` of a conditional whose condition is `x is T` reads `x` as `x as T`, where the translator types that `then` as an interval of a choice. For example, `Interval[C.onset.low, C.onset.high)` under `C.onset is Interval<DateTime>` is an `Interval<DateTime>`. The conditional takes the one type of its branches. Any other `then` is planned as written.
- **Unreachable branches:** A branch is not planned when its condition is false for every value its operand can hold. A helper over `Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>`, called with a plain dateTime (`DeviceRequest.authoredOn`), tests `choice is Interval<Quantity>`. That test is false for any DateTime. CQL evaluates a branch's `then` only when its condition is true (Conditional Operators), so `choice.low` is never read. A condition that may hold for some value keeps its branch, so a refusal there still stops the compile. A conditional that the translator types as a choice, such as `if false then 1 else 'x'`, keeps every branch, because its branches are the choice's members.
- **Bounds:** `low` and `high` of a choice value are those of the interval member that it is (Interval Operators). These are a Range's quantities, or a Period's start or end. A member with no bounds, such as a Quantity or a DateTime, gives null. This holds for a FHIR choice element, for a FHIR choice read as a tagged value (`Timing.repeat.bounds[x]` passed to QICoreCommon's `toInterval`, whose `Interval<Quantity>` arm reads `choice.low as Quantity`), and for a choice that a conditional builds from a FHIR choice element branch.
- **System values:** A value of a System type is of no FHIR type. So `is FHIR.Timing`, `is FHIR.Period`, or `is FHIR.Quantity` of it is false (Type Operators, Is). CQF tests the value's class, and a System DateTime is no FHIR Timing. The System type is the translator's (`{urn:hl7-org:elm-types:r1}DateTime`) or a FHIRHelpers conversion's (`ToDateTime(R.authoredOn)`), not the plan's reading of an element. `Patient.birthDate` is a FHIR date that the plan reads as a Date, so `Patient.birthDate is FHIR.Timing` is still refused.
- **Profile-fixed choices:** A profile that fixes a choice element to one type has the translator convert the element itself. US Core's body height `value`, a Quantity, becomes `FHIRHelpers.ToQuantity(H.value)`. The relational lowering reads that as the choice's member of the result type, as `as` does.
- **Same type:** An `as` to the type the operand already has is the operand itself. A QI-Core profile reads as its FHIR resource type, so `(O as ObservationScreeningAssessment)` of an `ObservationScreeningAssessment` is `O`.
- **Resources (`LANG-CHOICE-RESOURCE`):** A choice member can be a whole resource. `[Encounter] union [Condition]` stays relation-encoded, with tagged rows.

## 7. Contexts

Defines evaluate in a context, and each context maps to a grouping key (`LANG-CONTEXT`). The compiler knows three contexts: Patient, Population, and Unfiltered. Only Patient groups by `__subject_id`. The CQL spec says, "When no context is specified, the default is Unfiltered." The precedence for a define's context is the caller's explicit context, then the library's declared context (`context Patient`), then Unfiltered (`LANG-CONTEXT-DEFAULT`). A context-free define, such as `define "One": 1 + 1`, compiles to a one-subject frame with no data. It never compiles to a `[Patient]` retrieve.

## 8. Runtime Conditions

CQL defines runtime results for conditions such as a `singleton from` over many elements, an invalid unit conversion, or a division by zero (`LANG-RUNTIME-COND`). These depend on the row, and the result is the one the spec defines, often null. They become per-row results and never a job failure, so one patient's data can't fail a population run. Compile-time failures are different. They fail the whole measure ([compiler-internals.md](compiler-internals.md)).

## 9. Queries

A query has a primary source, optional relationship clauses, a filter, a shaping clause, and ordering or aggregation. Every clause lowers to set-at-a-time operations that keep `__ordinal` (`LANG-QUERY`).

- **Where (`LANG-QUERY-WHERE`):** A filter through 3VL, so null excludes the row.
- **Define references (`LANG-QUERY-DEFREF`):** A clause can read another define. A per-subject scalar define joins onto the query's frame by `__subject_id`.
- **With and without (`LANG-QUERY-WITH`):** These are semi-joins and anti-joins with a 3VL `such that`. A related source that is no relation, such as a define that holds one value or a list held in a row, is tested in the `where` as `exists (R where such that)`, or as `(R where such that) is not null` for one value. A related source that reads the enclosing alias in the `where` of its union arms is each arm's source, and that `where` joins to the `such that`. A define that holds one resource or one tuple, named as a related source, is the list of that one value (Type Operators, ToList). A null is an empty list.
- **Reference follow (`LANG-REFERENCE-FOLLOW`, `LANG-REFERENCE-FOLLOW-VALUE`):** Resources with no subject, such as `Medication`, join on reference equality in `such that`, not on `__subject_id`. `singleton from ([Encounter] E where E.id = <ref>)` lowers to a left outer join.
- **Profiles (`LANG-RETRIEVE-PROFILE`):** A retrieve can name a profile. The constraint is tested at the scan against `meta.profile`, and resources that claim no profile are kept.
- **Return (`LANG-QUERY-RETURN`):** Projection. `return distinct` deduplicates by equality.
- **Sort (`LANG-QUERY-SORT`):** Reorders the list and rewrites `__ordinal`, with CQL ordering. ELM writes the direction as the CQL spells it: `asc` or `ascending`, and `desc` or `descending`. Each pair is one direction. An ascending sort puts nulls first, and a descending sort puts them last (CQL Author's Guide, Queries, Sorting).
- **Aggregate (`LANG-QUERY-AGGREGATE`):** A fold over the ordered elements, with an accumulator. It starts at the starting value, which is null when none is given, and an empty or null list gives that starting value. A running sum of numbers is the start plus a sum. Any other fold to one value is a recursive common table expression, with one step per row. So is `R union { e }` when `e` reads `R` only as `Last(R)`, as in `CumulativeMedicationDuration`'s `rolloutIntervals`. The union adds `e` only when no element of `R` equals it, so `Last(R)` is the last value added. In a step, `Min` and `Max` of a list literal are the reference's left fold over its elements. A fold fails to compile when it reads its list other than as `Last(R)`, when it has another list accumulator, when it needs a step deeper than one statement holds, or when it is an aggregate over several sources with a `return`, a `sort`, or `let`s.
- **Multiple sources (`LANG-QUERY-MULTISOURCE`):** A Cartesian combination keyed by `__subject_id`. A query whose sources are all single values is one value, null when any source is null. The CQL Developer's Guide (Non-Retrieve Queries) says a query is a list only when a source is, and null when all its sources are null. CQF 4.8.0 treats a null single source as an empty list, so one null source is enough. With no `return`, the value is the tuple of the query's aliases. The relational lowering refuses a query that has both a list source and a single-value source.
- **Let (`LANG-QUERY-LET`):** A value scoped to one source row, inlined at each reference.
- **Single-value sources:** A query whose one source is a single value is null when that value is null, and its `where` and `return` are not evaluated. The CQL Developer's Guide says, "If all the sources of a query evaluate to null, the result is null." A query that inlines to its `return`, with the source substituted, reads `if S is null then null else ...`.

## 10. Functions

CQL doesn't allow recursive functions. Bounded recursion uses `aggregate` (CQL Developer's Guide, `LANG-FUNCTION`). The compiler inlines functions in Normalize (`FunctionInliner`). The ELM already resolves each `FunctionRef` to one `FunctionDef`, and the compiler inlines that target. The call graph is acyclic, so inlining ends. Each inlined body's query binders take names that the calling define does not use (`ARCH-RESOLVED-NAMES`). So a body that binds `E` and is called with the caller's `E` reads the caller's row, as CQL scoping requires. A circular reference is a compile error, found in Resolve.

## 11. No Implicit Includes

The compiler translates a library as written. It accepts a library when cqframework `cql-to-elm` does, and it never adds a `using`, `include`, or `library` header (`LANG-NO-IMPLICIT-INCLUDE`). A model is named, never inferred (CQL Developer's Guide), so `[Encounter]` with no `using` is not a FHIR retrieve. FHIRHelpers is included by the author and resolves from content, like any include (section 12). A library with no header is legal. It can use a model, but it can't use FHIRHelpers.

## 12. FHIRHelpers Is Content

HL7 publishes FHIRHelpers as a FHIR `Library`, and a published measure package ships its own copy. So the compiler bundles none. The CQL specification leaves supplying a referenced library to the implementation environment (Developer's Guide, Libraries). This is the rule `LANG-FHIRHELPERS-FROM-CONTENT` states.

- **Resolution:** `include FHIRHelpers version 'v'` resolves from the library sources that the caller supplies, which are cells, the library folder, or tagged knowledge. It resolves by name and exact version. The client ships FHIRHelpers in the include closure, as it does any other library.
- **Missing sources:** An include that no supplied source declares fails the translation, naming the library and version. `translate/SuppliedLibrarySourceProvider.scala` fails it before the cqframework loader can fall through to the providers on the classpath. The `org.cqframework:quick` jar registers one such provider, which serves FHIRHelpers 1.0.2 to 4.0.1 from the jar.
- **Lowering:** The compiler lowers each `FHIRHelpers.<function>` call directly, by name. It doesn't read the library's function bodies, and `LibraryLinker` never merges FHIRHelpers. A closure of only FHIRHelpers is not linked.

## 13. Strings

The CQL string operators follow the CQL Reference, String Operators, operator by operator, including its null rules (`LANG-STRING`). `Upper`, `Lower`, `Length` of a string, `StartsWith`, `EndsWith`, and `PositionOf` are each null when an operand is null. `Substring` is null when the string or the start is null. The CQF reference agrees, except for `Length` of a null computed by another expression, such as `Length(Lower(null as String))`. That case raises `InvalidOperatorArgument`. The harness has no deviation kind for a reference error (`CONF-REF-DEVIATION`), so the fixture checks only `Length(null as String)`. `&` treats a null operand as the empty string, and `+` on strings returns null when either operand is null. Indexes are zero-based.

`Length`, `Substring`, and `PositionOf` count UTF-16 code units, as the reference does, so a character outside the Basic Multilingual Plane counts as 2. `Substring` is null when its start is below 0, or at or past the end of the string. A null length, or a length past the end, reads to the end, as in the reference. A negative length gives the empty string. `PositionOf` is -1 when the pattern is absent, and 0 when the pattern is empty.

The compiler differs from the reference in two cases, and the `Strings` fixture declares both (`CONF-REF-DEVIATION`):

- A non-empty `Substring` that starts or ends between the two code units of a character outside the Basic Multilingual Plane is null. A Spark string can't hold half of a character, and one patient's text must not fail the run (`LANG-RUNTIME-COND`). The reference returns the half.
- When the start plus the length passes the Integer maximum, `Substring` reads to the end. The reference adds the two in 32 bits, so the end wraps, and it returns the empty string.

`LastPositionOf`, `Combine`, `Matches`, `ReplaceMatches`, and `SplitOnMatches` fail at Normalize with `UnknownExpr`, loudly. Indexing a string, as in `'abc'[0]`, fails in Spark at run time with `DATATYPE_MISMATCH`. `Split` takes only a constant separator. `Length` of a list fails at lowering (`UnsupportedNode`).

Regular expressions have no place in the SQL that the compiler and the client write over data rows. That SQL calls no regular expression function, with one exception. A CQL `Split` read as a list is Spark's `split` at the quoted separator, because Spark SQL has no other function that splits a string into an array. `Last` of a `Split` at a separator that cannot overlap itself is the text after its last occurrence. Date and date-time text is cut from its offset with fixed-position string functions. The offset is the last characters of the text, `Z`, `+hh:mm`, or `-hh:mm`, so text with a line terminator after its offset has no offset. The structure census asserts the rule on every corpus entry (`EMIT-SQL-NO-REGEX`, `CONF-GATE-STRUCTURE`).

## 14. Interval Bounds, Offsets, and Precision

These results are each pinned by a fixture.

- **Closed null bounds:** A closed null interval bound is the point type's minimum or maximum. The end of a FHIR Period with no end is `9999-12-31T23:59:59.999`, so a duration to it is a number. `FhirOpenPeriodEnd` pins this result.
- **Open null bounds:** An open null bound, such as a Period with no start, is unknown, so `collapse` keeps such an interval apart (`FhirUnknownStartCollapse`).
- **Null low and high:** An interval whose low and high are both null is null, as in CQF (section 3).
- **Offset cells:** The offset cells of `DateTimeOffsetPrecision` and `FhirDateTimeOffsetData` follow the evaluation offset (`LANG-EVALUATION-OFFSET`).
- **Seconds and milliseconds:** Seconds and milliseconds compare as one precision, as a decimal (Comparison Operators, Equal). A value to the second equals a value to the millisecond with the same seconds. CQF gives null there, so `FhirDateTimeOffsetData` declares it as a deviation.
- **Retrieve barriers:** A `materialize.retrieves` setting other than `none` fails the compile, so no retrieve is stored (`DATA-RETRIEVE-BARRIER-OPT`).
