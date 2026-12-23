# Language semantics

The CQL semantics the compiler must keep. Mistakes with nulls, dates and units give wrong rates without
any error. The authority is the CQL Reference (the operator definitions), not the Author's Guide.

CQL semantics go through the compiler's own lowering rules, never straight onto Spark operators, because
Spark's defaults differ from CQL on nulls, dates and units.

Sections carry `LANG-*` IDs. The registry is
[requirements.md](requirements.md).

## 1. Three-valued logic — `LANG-3VL`

CQL booleans are `true`, `false` or `null`.

- CQL's 3VL resembles SQL's but is not the same. Don't assume Spark's boolean semantics match.
- A conditional treats a null condition as not true and takes the `else` branch. The truth test is
  `cqlTrue(x)`, true only when `x` is exactly `true`. Its negation, `not cqlTrue(x)`, covers `false` and
  `null`.
- `=` (equality) and `~` (equivalence) are different operators, especially around nulls and precision.

Every boolean-producing CQL operator lowers through the 3VL rules (`sema/Bool3.scala`, the lowering in
`SqlColumnLowering`).

### 1.1 Equivalence — `LANG-EQUIV`

Equivalence (`~`) is total: it never returns null. The per-type rules live in
`SqlColumnLowering.equivAt`:

- `String`: lower-cased, and each `[ \t\r\n]` treated as a space. `'a\tb' ~ 'a b'` is true. `'a b' ~ 'a  b'`
  is false: runs aren't collapsed and ends aren't trimmed.
- `Decimal`: rounded to 2 places.
- Other types: null-safe equality on the canonical encoding.

`distinct` and `in` use equality, not equivalence (CQL Reference). `'diabetes' in { 'Diabetes' }` is
false.

`LANG-EQUIV-RESOURCE`: two FHIR resources of one type are compared by id. CQL compares a structured value element by
element (Comparison Operators, Equal and Equivalent). The data holds one resource of a type per id, so two resources
with one id are one resource, and resources with different ids differ. `E !~ F` over two retrieves of `Encounter` is
true when they are different encounters. Ids are compared as written, so `~` does not fold their case.

The CQF reference (4.8.0) does no whitespace normalization in string equivalence. The compiler follows the
spec and declares the difference on the fixture (`CONF-REF-DEVIATION`).

## 2. Lists — `LANG-LIST`

CQL lists are ordered and allow duplicates.

- The default encoding is a relation, one row per element. Spark has no row order across a shuffle, so
  every relation-encoded list carries `__ordinal`, kept by every operator that makes or reads a list.
- Some constructs force the array encoding ([data-format.md](data-format.md) section 3). The encoding is
  tracked and converted at boundaries with `explode` and `collect_list`.
- `in` and `contains` test membership with equality, and two nulls are equal. A null element is in a list that
  holds a null. A null list holds nothing, so the answer is false. An element whose equality with the given one
  is null is not a match (CQL Reference, List Operators, In).

### 2.1 Null list and empty list — `LANG-LIST-NULL`, `LANG-LIST-NULL-STATE`

A retrieve never yields a null list, only an empty one. A list can still be null, for example from
`if C then [Encounter] else null`. Only some operators can tell null from empty (`IsNull`, list `=`
against null, `Coalesce`, output). For those, the compiler carries a per-subject `__is_null` sidecar.
Every other consumer treats null and empty the same. See [list-null-tristate.md](list-null-tristate.md).

### 2.2 Aggregate functions — `LANG-AGGREGATE-FUNCTIONS`

The CQL aggregate functions reduce a list to one value: `Count`, `Sum`, `Min`, `Max`, `Avg`, `Median`, `Mode`,
`Variance`, `StdDev`, `PopulationVariance`, `PopulationStdDev`, `Product`, `GeometricMean`, `AllTrue` and
`AnyTrue`. They ignore null elements, and all but `Count`, `AllTrue` and `AnyTrue` return null for an empty list
or one with only nulls (CQL Reference, Aggregate Functions). `Count` is then 0, `AllTrue` true and `AnyTrue`
false. `Min` and `Max` compare with CQL ordering, so they work on dates, times and quantities, not only numbers.
An uncertain comparison (`@2012` against `@2012-05-01`) keeps the running value, as the reference does.

A list of quantities in one unit keeps that unit. A list in mixed units goes to its coarsest unit
(`Sum({ 1 'g', 500 'mg' })` is `1.5 'g'`) through the UCUM table (`sema/Ucum.scala`). A unit the table does not
list gives null, unless the whole list shares it. `Product` and `GeometricMean` over quantities fail loudly
(`UnsupportedNode`): they need compound-unit algebra, which is not built.

## 3. Intervals and temporal precision — `LANG-INTERVAL`

- CQL dates and times carry a precision (year, month, day, time). A comparison can be null when the
  precision is too coarse to decide. Spark `DATE` and `TIMESTAMP` carry no precision.
- The compiler carries precision as data and implements temporal comparison and the interval algebra
  (`during`, `overlaps`, `meets`, `before`/`after`, `same X as`, `included in` and the rest) itself, in
  SQL and the runtime UDFs. It doesn't map them onto native Spark date operators.
- Intervals are typed and can be open or closed at either end.
- An interval whose low and high are both null is null, as the CQF reference reads it. The rule reads the interval's
  own bounds and never the translator type, so it holds for a selector, an interval rebuilt from a choice's bounds and
  an interval built from data alike. The Reference's Point From calls `Interval[null, null]` "the maximum interval".
  The compiler follows CQF so that its results match the reference engine the measures are tested with. A single
  closed null bound still counts as the point type's minimum or maximum (Interval Operators, Start and End), where
  the Reference and CQF agree.
- The translator converts an interval `X` to another point type, or an interval of a choice to an interval of one
  member, as `Interval[f(X.low), f(X.high)]` with `X`'s closedness (`lowClosedExpression: X.lowClosed`). The IR holds
  that as `IntervalPromotion(X, interval)`. The relational lowering keeps `X`'s closedness: the promoted bounds count
  as `f` of `X`'s start and end. The array lowering reads it as the closed interval of those bounds, as before the
  node existed; its `X.high` already reads the bound as it counts.
- `collapse` merges the intervals of a list that overlap or meet, in order of their starts. Without `per`, two
  intervals meet when the next start is on or before the successor of the last merged end, at the point's own
  unit. With `per`, the next start and the last merged end are first cut to the `per` unit's precision, and they
  join when the start is on or before the end plus the quantity. A merged interval keeps its own bounds.
- The compiler supports `per` only where that rule and the CQF reference agree: a DateTime list `per 1` year,
  month, day, hour, minute or second, and a Date list `per 1 day`. It refuses every other `per` with
  `UnsupportedNode`: any Integer or Decimal `per`, a Date list per months, years, weeks or more than 1 day, a
  DateTime list per N above 1, per weeks or per milliseconds, and a `per` that is not a literal quantity.
- The three sources differ outside those cases. The CQL Reference's pseudo-code aligns to `per`-sized partitions
  from the first start. CQF 4.8.0 adds `per` to each end (Integer `+ n`, a temporal quantity add), merges on
  overlaps or meets, and can keep the extended end. Only for a temporal `per 1` does it compare the original
  intervals at the unit's precision. So `collapse {[@2026-01-01, @2026-01-02], [@2026-01-05, @2026-01-06]} per 2
  days` is one interval in CQF and two by the successor rule.
- Two intervals are equal when their starts and ends are (Comparison Operators, Equal). `union`, `distinct`,
  `intersect` and `except` of intervals of plain or temporal points compare them so, and keep the first of equal
  intervals. An interval with an unknown start or end equals no interval, since Equal of it is null, so each one is
  kept.
- `expand` gives the unit intervals of size `per` that cover the intervals of a list, once each and in order, or
  the points of one interval. The compiler lowers a Date interval with no `per` or `per 1 day`, and an Integer
  interval with no `per` or `per 1`, where the CQL Reference and CQF agree. An interval with a null bound raises an
  error at run time, as it does in CQF, since it runs to the point type's maximum.
- The compiler refuses `expand` over DateTime intervals. The CQL Reference cuts both bounds to the `per` unit and
  keeps each unit from the first to the last, so `expand { Interval[@T10:00, @T12:30] } per hour` is three
  intervals. CQF 4.8.0 cuts them and drops the last unit, so a stay from `2026-03-01T10:00` to `2026-03-04T09:00`
  is three days there and four by the Reference.

### 3.1 Named precision — `LANG-INTERVAL-PRECISION`

An interval operator or a point comparison can name a precision: `X during day of Y`, `X on or before day of Y`.
ELM carries it as a `precision` attribute on `IncludedIn`, `Overlaps`, `OverlapsBefore`, `OverlapsAfter`,
`Includes`, `Starts`, `Ends`, `Before`, `After`, `SameOrBefore`, `SameOrAfter` and `SameAs`. The precision belongs to
the comparison, so both operands are truncated to it before comparing. Without that, a coarse bound against a fine
value returns null, and two values on the same day compare by their times.

`A overlaps before B` is `A` starting before `B` and overlapping it. `A overlaps after B` is `A` ending after `B` and
overlapping it. Both halves use the named precision (CQL Reference, Interval Operators).

### 3.1.1 Uncertain durations, differences and ages — `LANG-INTERVAL-UNCERTAINTY`

A date or time known only to some precision stands for every instant in that span (CQL Reference, Date and Time
Operators, Duration and Difference; Clinical Operators, CalculateAgeAt).

- Operands at least as precise as the unit give one value, a missing component read as its first value.
  `years between @1980 and @2024-06-01` is 44, and `years between @1980-07-15 and @2024` is 43.
- An operand less precise than the unit gives an uncertainty interval. Each operand is taken at the unit's
  precision: a finer one is cut to it, and a coarser one takes its first or last value there.
  `months between @1980 and @2024-06-01` is 522 to 533.
- A comparison (`<`, `<=`, `>`, `>=`, `=`) or an `in` with the interval is true or false when every value agrees,
  and null otherwise. `>= 520` is true, `>= 530` is null.
- `+` and `-` move both ends. The reference refuses arithmetic on an uncertainty interval, so no conformance test
  checks this.
- Any other use, a define's returned value included, gives the one value when the operands are precise enough
  for the unit, and null otherwise (`DEC-UNCERTAIN-INTEGER`). The reference returns the interval.
- A count in years is always one value, since every date and time is at least year-precise. So an age in years
  lowers as it always did.
- An age in months, weeks, days, hours, minutes or seconds is the duration in that unit between the birth date and
  the date given (CQL Reference, Clinical Operators, CalculateAgeAt). So a birth date known to the year gives an age
  in months that is an uncertainty interval, and a birth date with no time gives an age in hours that is one.

`UncertaintyResolver` (Normalize) makes each such node its two ends, and lowering computes them from the operands'
precision at run time.

### 3.2 Date and time components — `LANG-DATETIME-COMPONENT`

`year from X`, `month from X` and the other component extractors return one component of a date, time or
date-time as an Integer, or null when `X` is null or less precise than the component (CQL Reference, Date and
Time Operators, "Component From").

A date, date-time or time lowers as its ISO text cut at its precision, so a component is the digits at its place
when the text reaches that precision, and null when it does not.

### 3.3 Date-time offsets — `LANG-DATETIME-OFFSET`, `LANG-EVALUATION-OFFSET`

A date-time with no offset takes the offset of the evaluation request (CQL Reference, Types, DateTime). A run sets
that offset with the `evaluation.offset` setting, `+hh:mm` or `-hh:mm`, and it is `+00:00` when the run sets none.
The client carries it from `evaluation_offset("+05:30")`, the Spark conf `spark.cqldatabricks.evaluationOffset` or the
environment variable `CQL_DATABRICKS_EVALUATION_OFFSET`. The compiler writes it into the SQL as a literal. The
compiler stores a date-time with no offset, as a plain value in the evaluation offset. A define that reads another
reads that plain value, and so does a stored result, which is an input to later runs.

A date-time can carry an offset of its own: a FHIR date-time read from data, text converted to a date-time
(`ToDateTime` of a String), and a date-time literal with an offset (`@2024-03-01T23:30:00.000-05:00`). A literal
whose offset is computed, not written, fails the compile. A comparison, an ordering and a duration move such a value
to the evaluation offset first when it is of hour precision or finer: `2024-07-01T23:30:00-05:00` is
`2024-07-02T04:30:00` in UTC. So two values in different offsets compare, order and subtract by instant, as the
reference does. A value of day precision or coarser is never moved.

The relational lowering, the default, holds a Date or DateTime as `STRUCT<ts, p, off>` (`plan/TemporalForms.scala`,
`EXEC-CANON-TYPE`). `ts` is the value's own wall-clock time and `off` its own offset, null for the evaluation
offset. The value keeps them while its define computes it:

- A comparison at a named precision below hour (`same day as`, `before day of`) compares each value in its own
  offset. So it compares each value's own calendar date, as the reference does.
- `date from` and the component extractors read the value in its own offset, as the reference does.
- Every other comparison, an ordering and a duration move a value of hour precision or finer to the evaluation offset
  with `timestampadd`. So no form reads the session time zone.
- A define stores a date-time as its text in the evaluation offset, with no offset. So a define that reads another
  reads the moved value, and `date from` of it reads the date in the evaluation offset. No conformance test checks
  that case against the reference.

The array lowering's native read casts the value with its offset to a timestamp and formats it in the session time
zone. Its `cql_to_interval` function, which reads a Period's bounds, uses its JVM's default zone, since a function
does not see the session. It also reads a `Z` literal as a value with no offset. The value keeps no record of its
own offset after that read. So `date from`, the component extractors and a named-precision comparison below hour read
the normalized date, while the reference reads each value's own calendar date. They differ only for a value whose
offset moves it across midnight. The array lowering's answers hold only at the evaluation offset `+00:00` in a UTC
session, which is the default on Databricks and on the conformance server.

`DateTimeOffsetPrecision` checks these rules over literals, and `FhirDateTimeOffsetData` over data. Both run under
each lowering. The relational lowering matches the reference on every offset cell. Its one deviation in
`FhirDateTimeOffsetData`, `Starts At 04:30 UTC`, is about seconds and milliseconds (section 14). The array lowering declares its
own-calendar cells as deviations: twelve in `DateTimeOffsetPrecision` and two in `FhirDateTimeOffsetData` (`Start
Dates`, `Starts Same Day As July 1`). `DateTimeEvaluationOffset` runs at `+05:30`. The relational lowering matches
the reference there, and the array lowering declares eight cells as deviations.

A reader of a define's result reads its value through a read projection (`SqlValueRead`). Each define shape
publishes it as `valueRead`: a SQL expression over `__val`. It appends the evaluation offset to each
millisecond-precision date-time the value's type reaches: the value itself, an interval's bounds, a list's
elements and a tuple's elements. The offset is the run's evaluation offset, a literal. A coarser
date-time keeps no offset, as the reference renders it. The client's `exec()` frames and the conformance harness
read through it. `DateTimeOffsetReturned` checks it.

A date-time inside a Choice value reads with no offset.

## 4. Quantities and units — `LANG-QUANTITY`

A CQL quantity has a unit. Arithmetic and comparison need UCUM conversion (`sema/Ucum.scala`, the
`cql_convert_quantity` UDF). A quantity is a struct of `value` and `unit`.

A FHIR quantity becomes a System quantity as FHIRHelpers 4.0.1 `ToQuantity` makes it: its unit is its `code`, else
its `unit`, else `'1'`, and a UCUM duration code is read as its calendar unit (`ToCalendarUnit`: `d` is `day`, `wk`
is `week`, `a` is `year`). A comparison of a quantity whose unit is known only per row with one of a known unit scales
the first to the second's unit, and is null when the two are not commensurable.

`LANG-INSTANCE`: ELM's `Instance` builds a typed value from named slots, usually in FHIRHelpers
(`ToQuantity`, `ToRatio`, `ToCode`). The IR node keeps the declared type, so it types as the System type
and lowers to the canonical struct.

## 5. Terminology — `LANG-TERMINOLOGY`

Value sets are expanded outside the compiler and read as semi-joins against the value-set table, never as
per-row service calls (`DATA-TERMINOLOGY-ADAPTER`). Value sets can be passed as function arguments; the
binding survives inlining (`LANG-FUNCTION-TERMINOLOGY`).

A Concept is held as the CodeableConcept struct FHIRHelpers' ToConcept keeps: its codings and its text. A conditional
that gives a Concept (`if M.medication is Concept then M.medication as Concept else null`) is a `CASE` over that
struct, and a null Concept has the same layout.

`LANG-VALUESET-VERSION`: a membership reads one expansion. The CQL Author's Guide (Valuesets) says that "if the
binding specifies a valueset version, then the expansion set must be derived from that specific version", so a
declaration with `version '<v>'` reads only the rows whose `version` is `<v>`. With no version the guide says to use
"the most current published version". A version is free text with no order here, so the compiler cannot tell which
version is most current: an unpinned value set must hold one version, and several fail the run rather than merge
their codes or guess. A value set no relation holds fails the run too; otherwise it would match no code and
under-count every population that retrieves through it. The check is in the emitted SQL: the rows are read through
one aggregate that checks them and collects the codes, so it holds on every compute and for every relation, with
no extra statement. It fires whenever the membership is evaluated over data rows; with none, the value set cannot
change an answer.

## 6. Choice types — `LANG-CHOICE`

A `Choice<T1, T2, …>` holds a value of one of several known types. Choices come from conditionals with
different branch types, from `union` of differently typed lists, and from FHIR `value[x]`.

A choice is encoded as typed slots, one per type, with one populated per row. `as`, `is` and implicit
conversions read the slot for the target type and give null on a mismatch.

A FHIR choice element used whole (`Condition.onset` passed to a function whose parameter is a choice, then returned
or passed on) is the choice of the members its `value[x]` slots hold. Each slot is converted to its System type, and
the populated one is the value.

- `LANG-CHOICE-MODEL`: `value[x]` slots are used only for an element that is a choice of its own type, as the model
  says (`quantity` is a choice of ServiceRequest but a plain Quantity of MedicationDispense). A choice a profile fixes
  to one primitive type, read for its `value` (`O.effective.value`), is the one of its primitive slots present.
  On a single-type element (`Encounter.status`), `as` and `is` are ordinary navigation.
- The relational lowering reads a FHIR Quantity as the System Quantity FHIRHelpers makes of it. A value the
  translator types as a FHIR Quantity and the plan already reads as a System Quantity keeps the System type through a
  query's `return`, a `First` and a define, and in the defines that read it. Range and Period keep the translator's
  type. So `C.value as Quantity` under the FHIR model, returned from a query over components and compared with
  `130 'mm[Hg]'`, is read once, as a System Quantity. `FhirComponentValueAsQuantity` pins it.
- An `as` to another member of a choice is null (Type Operators, As): `(E as AllergyIntolerance)` where `E`, a
  `Choice<AllergyIntolerance, Condition>`, holds a Condition. An element read off it is a null of the element's type,
  so `(E as AllergyIntolerance).verificationStatus ~ c` is false and `... is not null` is false.
- In the relational lowering, the `then` of a conditional whose condition is `x is T` reads `x` as `x as T`, where the
  translator types that `then` an interval of a choice: `Interval[C.onset.low, C.onset.high)` under
  `C.onset is Interval<DateTime>` is an `Interval<DateTime>`. The conditional is of its branches' one type. Any other
  `then` is planned as written.
- A branch is not planned when its condition is false for every value its operand can hold. A helper over
  `Choice<DateTime, Quantity, Interval<DateTime>, Interval<Quantity>>` called with a plain dateTime
  (`DeviceRequest.authoredOn`) tests `choice is Interval<Quantity>`, which is false for any DateTime. CQL evaluates
  that branch's `then` only when its condition is true (Conditional Operators), so its `choice.low` is never read. A
  condition that may hold for some value keeps its branch, so a refusal there still stops the compile. A
  conditional the translator types a choice (`if false then 1 else 'x'`) keeps every branch, as its branches are the
  choice's members.
- `low` and `high` of a choice value are those of the interval member it is (Interval Operators): a Range's
  quantities, a Period's start or end. A member with no bounds, a Quantity or a DateTime, gives null. This holds for
  a FHIR choice element, for a FHIR choice read as a tagged value (`Timing.repeat.bounds[x]` passed to QICoreCommon's
  `toInterval`, whose `Interval<Quantity>` arm reads `choice.low as Quantity`), and for a choice a conditional builds
  whose branch is a FHIR choice element (`Coalesce(X.prevalenceInterval(), X.effective.toInterval())` over a union of
  Conditions and Observations).
- A value of a System type is of no FHIR type, so `is FHIR.Timing`, `is FHIR.Period` or `is FHIR.Quantity` of it is
  false (Type Operators, Is). CQF tests the value's class, and a System DateTime is no FHIR Timing. The System type is
  the translator's (`{urn:hl7-org:elm-types:r1}DateTime`) or a FHIRHelpers conversion's (`ToDateTime(R.authoredOn)`),
  not the plan's reading of an element. `Patient.birthDate` is a FHIR date the plan reads as a Date, so
  `Patient.birthDate is FHIR.Timing` is still refused.
- A profile that fixes a choice element to one type (US Core's body height `value`, a Quantity) has the translator
  convert the element itself, `FHIRHelpers.ToQuantity(H.value)`. The relational lowering reads that as the choice's
  member of the result type, as `as` does.
- An `as` to the type its operand already has is the operand. A QI-Core profile reads as its FHIR resource type, so
  `(O as ObservationScreeningAssessment)` of an `ObservationScreeningAssessment` is `O`.
- `LANG-CHOICE-RESOURCE`: a choice member can be a whole resource. `[Encounter] union [Condition]` stays
  relation-encoded with tagged rows.

## 7. Contexts — `LANG-CONTEXT`

Defines evaluate in a context (Patient, Practitioner, Unfiltered), mapped to a grouping key
(`__subject_id`).

### 7.1 Default context — `LANG-CONTEXT-DEFAULT`

The CQL spec says: "When no context is specified, the default is Unfiltered." Precedence:

1. The caller's explicit context.
2. The library's declared context (`context Patient`).
3. The model's default context. Not built.
4. `Unfiltered`.

A context-free define (`define "One": 1 + 1`) compiles to a one-subject frame with no data, never a
`[Patient]` retrieve.

## 8. Runtime conditions — `LANG-RUNTIME-COND`

CQL defines runtime results for conditions such as a `singleton from` over many elements, an invalid unit
conversion, or division by zero. These depend on the row and give the result the spec defines (often
null). They become per-row results, never a job failure. One patient's data can't fail a population run.
Compile-time failures are different: they fail the whole measure ([engine-design.md](engine-design.md)
section 8).

## 9. Queries — `LANG-QUERY`

A query has a primary source, optional relationship clauses, a filter, a shaping clause, and ordering or
aggregation. Every clause lowers to set-at-a-time operations that keep `__ordinal`.

- `where` (`LANG-QUERY-WHERE`): a filter through 3VL, so null excludes the row.
- Define references (`LANG-QUERY-DEFREF`): a clause can read another define. A per-subject scalar define
  joins onto the query's frame by `__subject_id`.
- `with` / `without` (`LANG-QUERY-WITH`): semi- and anti-joins with a 3VL `such that`. A related source that is no
  relation (a define that holds one value, or a list held in a row) is tested in the `where` as
  `exists (R where such that)`, or `(R where such that) is not null` for one value. A related source that reads the
  enclosing alias in the `where` of its union arms is each arm's source, with that `where` joined to the `such that`.
  A define that holds one resource or one tuple, named as a related source, is the list of that one value
  (Type Operators, ToList), and a null is an empty list.
- Reference follow (`LANG-REFERENCE-FOLLOW`): resources with no subject (`Medication`) join on reference
  equality in `such that`, not on `__subject_id`. `LANG-REFERENCE-FOLLOW-VALUE`:
  `singleton from ([Encounter] E where E.id = <ref>)` lowers to a left outer join.
- Profiles (`LANG-RETRIEVE-PROFILE`): a retrieve can name a profile. The constraint is tested at the scan
  against `meta.profile`. Resources that claim no profile are kept.
- `return` (`LANG-QUERY-RETURN`): projection. `return distinct` deduplicates by equality.
- `sort` (`LANG-QUERY-SORT`): reorders and rewrites `__ordinal`, with CQL ordering semantics. ELM writes the
  direction as the CQL spells it, `asc` or `ascending`, `desc` or `descending`, and each pair is one direction. An
  ascending sort puts nulls first, and a descending sort puts them last (Author's Guide, Queries, Sorting).
- `aggregate` (`LANG-QUERY-AGGREGATE`): a fold over the ordered elements with an accumulator. It starts at the
  starting value (null when none is given), and an empty or null list gives it. A running sum of numbers is the start
  plus a sum. Any other fold to one value, and `R union { e }` whose `e` reads `R` only as `Last(R)`
  (CumulativeMedicationDuration's rolloutIntervals), is a recursive common table expression, one step per row. The
  union adds `e` only when no element of `R` equals it, so `Last(R)` is the last value added. In a step, Min and Max
  of a list literal are the reference's left fold over its elements. A fold that reads its list other than as
  `Last(R)`, another list accumulator, a step deeper than one statement holds, or an aggregate over several sources,
  with a `return`, a `sort` or `let`s, fails to compile.
- Multiple sources (`LANG-QUERY-MULTISOURCE`): a Cartesian combination keyed by `__subject_id`. A query whose
  sources are all single values is one value, null when any source is null (CQL Developer's Guide, Non-Retrieve
  Queries: a query is a list only when a source is, and null when all its sources are null. CQF 4.8.0 holds a null
  single source as an empty list, so one null source is enough). With no `return`, its value is the tuple of its
  aliases. The relational lowering refuses a query that has both a list source and a single-value source.
- `let` (`LANG-QUERY-LET`): a value scoped to one source row, inlined at each reference.
- A query whose one source is a single value is null when that value is null, and its `where` and `return` are not
  evaluated (CQL Developer's Guide, Non-Retrieve Queries: "If all the sources of a query evaluate to null, the result
  is null"). A query that inlines to its `return` with the source substituted reads `if S is null then null else ...`.

## 10. Functions — `LANG-FUNCTION`

CQL doesn't allow recursive functions. Bounded recursion uses `aggregate` (CQL Developer's Guide).

- Functions are inlined in Normalize (`FunctionInliner`). The call graph is acyclic, so inlining ends.
- The ELM already resolves each `FunctionRef` to one `FunctionDef`. The compiler inlines that target.
- Each inlined body's query binders take names the calling define does not use (`ARCH-RESOLVED-NAMES`). A body
  that binds `E` and is called with the caller's `E` therefore reads the caller's row, as CQL scoping requires.
- A circular reference is a compile error, found in Resolve.

## 11. No implicit includes — `LANG-NO-IMPLICIT-INCLUDE`

The compiler translates a library as written, and accepts it when cqframework `cql-to-elm` does. It never
adds a `using`, `include` or `library` header.

- A model is named, never inferred (CQL Developer's Guide). `[Encounter]` with no `using` is not a FHIR
  retrieve.
- FHIRHelpers is included by the author, and resolves from content like any include
  (`LANG-FHIRHELPERS-FROM-CONTENT`, section 12).
- A library with no header is legal. It can use a model but not FHIRHelpers.

## 12. FHIRHelpers is content — `LANG-FHIRHELPERS-FROM-CONTENT`

HL7 publishes FHIRHelpers as a FHIR `Library`, and a published measure package ships its own copy. So the
compiler bundles none. The CQL specification leaves supplying a referenced library to the implementation
environment (Developer's Guide, Libraries).

- `include FHIRHelpers version 'v'` resolves from the library sources the caller supplies: cells, the library
  folder, or tagged knowledge, by name and exact version. The client ships it in the include closure like
  any other library.
- An include that no supplied source declares fails the translation, naming the library and version.
  `translate/SuppliedLibrarySourceProvider.scala` fails it before cqframework's loader can fall through to
  the providers registered on the classpath: the `org.cqframework:quick` jar registers one that serves
  FHIRHelpers 1.0.2 to 4.0.1 from the jar.
- The compiler lowers each `FHIRHelpers.<function>` call directly, by name. It does not read the library's
  function bodies, and `LibraryLinker` never merges FHIRHelpers. A closure of only FHIRHelpers is not linked.

## 13. Strings — `LANG-STRING`

The CQL string operators follow the CQL Reference, String Operators, operator by operator, including its null
rules. `Upper`, `Lower`, `Length` of a string, `StartsWith`, `EndsWith` and `PositionOf` are each null when an
operand is null, as the spec says. `Substring` is null when the string or the start is null. The CQF reference
agrees, except for `Length` of a null computed by another expression (`Length(Lower(null as String))`): it raises
`InvalidOperatorArgument`. The harness has no deviation kind for a reference error (`CONF-REF-DEVIATION`), so the
fixture checks only `Length(null as String)`. `&` treats a null operand as the empty string, and `+` on strings
returns null when either operand is null. Indexes are zero-based.

`Length`, `Substring` and `PositionOf` count UTF-16 code units, as the reference does, so a character outside the
Basic Multilingual Plane counts 2. `Substring` is null when its start is below 0 or at or past the end of the
string. A null length, or one past the end, reads to the end, as in the reference. A negative length gives the
empty string. `PositionOf` is -1 when the pattern is absent and 0 when the pattern is empty.

The compiler differs from the reference in two cases, and the `Strings` fixture declares both
(`CONF-REF-DEVIATION`):

- A non-empty `Substring` that starts or ends between the two code units of a character outside the Basic
  Multilingual Plane is null. A Spark string cannot hold half of a character, and one patient's text must not fail
  the run (`LANG-RUNTIME-COND`). The reference returns the half.
- When the start plus the length passes the Integer maximum, `Substring` reads to the end. The reference adds them
  in 32 bits, so the end wraps and it returns the empty string.

Not built: `LastPositionOf`, `Combine`, `Matches`, `ReplaceMatches` and `SplitOnMatches` fail at Normalize
(`UnknownExpr`), loudly. Indexing a string (`'abc'[0]`) fails in Spark at run time (`DATATYPE_MISMATCH`). `Split`
takes only a constant separator. `Length` of a list fails at lowering (`UnsupportedNode`).

## 14. Results that change with the relational lowering — `EMIT-SQL-LOWERING-KEY`

The relational lowering is the default. Where it gives another result than the array lowering did, it gives the CQL
Reference's or the CQF engine's. Every kept result is recomputed once when a run first uses it.

- A closed null interval bound is the point type's minimum or maximum (Interval Operators, Start and End). The end of
  a FHIR Period with no end is `9999-12-31T23:59:59.999`, and a duration to it is a number, where the array lowering
  gave null. `FhirOpenPeriodEnd` pins it.
- An open null bound (a Period with no start) is unknown, so `collapse` keeps such an interval apart.
  `FhirUnknownStartCollapse` pins it.
- An interval whose low and high are both null is null, as in CQF (section 3). The array lowering kept the interval.
- The offset cells of `DateTimeOffsetPrecision` and `FhirDateTimeOffsetData` follow the evaluation offset
  (`LANG-EVALUATION-OFFSET`).
- Seconds and milliseconds compare as one precision, as a decimal (Comparison Operators, Equal). A value to the second
  equals a value to the millisecond with the same seconds, where CQF and the array lowering give null.
  `FhirDateTimeOffsetData` declares it for the relational lowering.
- `materialize.retrieves` other than `none` fails the compile (`DATA-RETRIEVE-BARRIER-OPT`). The relational lowering
  stores no retrieve barrier.
