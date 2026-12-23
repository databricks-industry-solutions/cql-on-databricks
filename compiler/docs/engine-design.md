# Engine design

The compiler is a multi-pass optimizer over a typed intermediate representation (IR). It emits a Spark SQL
script. [cql-to-sql-guide.md](cql-to-sql-guide.md) walks through the transform on a worked example.

The compiler has two lowerings, chosen by `lowering` (`EMIT-SQL-LOWERING-KEY`). The relational lowering (section 10)
is the default. The array lowering holds lists as arrays and computes over them with lambdas and `cql_*` functions. It
is selectable until it is removed.

## 1. Set-at-a-time evaluation

Each CQL define is evaluated across the whole subject set at once (`ARCH-SET-EVAL`), grouped by context
(`Patient`, `Practitioner` and so on). The engine steps over defines, and within each define treats
subjects as rows.

Each define keeps its natural grain (`ARCH-GRAIN`). A scalar is one value per subject. A list is rows at
the element grain (`__subject_id` + `__ordinal`), not an array. Same-grain consumers then filter and
project instead of joining and exploding.

## 2. Passes

```
ELM JSON
→ Load: lift into the sealed-ADT IR
→ Resolve: build the define graph, reject reference cycles
→ Normalize: inline functions, bind parameters, resolve codes and concepts, inline let-queries, fuse correlated
  filter sources
→ Optimize: retrieve pushdown (terminology, date range, Period range)
→ Lower, relational: plan the library (`plan/Planner.scala`), then write the SQL of the plan (`plan/PlanEmit.scala`)
→ Lower, arrays: one SQL statement per define (`transpiler/lower/`), ordered and cut by `passes/Schedule.scala`
→ SQL script
```

Load (ELM to IR) and Lower (IR to SQL) are the only steps that cross a representation. The rest are IR to
IR. Code: `passes/Pipeline.scala`, `passes/Optimize.scala`, `plan/RelationalLowering.scala`, `transpiler/lower/`.

The result type of every node is computed on demand (`TypeEncoding.typeOf`, `ARCH-TYPE-ATTR`), not
stored, so it can't go stale after a rewrite.

Load also keeps the type the CQL translator gave each expression, `Expr.elmResultType`
(`ARCH-TYPE-DIRECTED-LOWER`). It is an attribute beside the node's fields: equality ignores it, a rebuild with new
children keeps it (`IrNode.withNewChildren`), and a node a pass builds has none. `TypeAgreementSpec` compares the
computed type with it at every node of the corpus (`build/type-agreement.txt`) and fails when any node differs.

Normalize first binds each bare sort-key identifier (ELM `IdentifierRef`) to its query's source alias
(`passes/IdentifierRefResolver.scala`). Such an identifier reads a different value under each query, so it must not
reach a step that treats equal expressions as one value. Normalize then gives every query binder a name unique within
its define (`ARCH-RESOLVED-NAMES`,
`passes/BinderNames.scala`): a later binder of a used name becomes `<name>_<k>`, and `FunctionInliner` names each
inlined body's binders the same way. Two equal queries in one scope, and the bodies of calls with equal arguments,
keep equal names, so a pass that shares equal expressions (`SqlCse`) still shares them. A name then identifies its
binder, so no inlined body captures an argument's alias. The `ResolvedNames` verifier checks it after Normalize.

## 3. IR and rules

The IR is a sealed ADT that mirrors the ELM node set (`ir/Ir.scala`). Traversal is `transformUp` and
`transformDown` over partial functions (`ir/TreeNode.scala`): a rule names only the cases it rewrites.

Rewrites are grouped into batches run to a fixpoint with an iteration cap (`rules.RuleExecutor`).

A `let`, an inlined function argument or the source of a query over one value (which its null test reads too,
`LANG-QUERY`) is one IR node at every use, so an expression is a graph whose tree can be exponentially larger than it.
Each transform rewrites a node once per call and every path to it reads that rewrite (`ARCH-IR`). A pass that carries
a scope rewrites a node once per scope, and a check visits it once per scope. A scope is matched by a key of names,
paths and numbers, so matching one costs the names in it, not the data shapes they hold. Typing (`ARCH-TYPE-ATTR`) and lowering do the same per node object, so the compile is linear in the graph. Describe's walks do too: the retrieve demand, the retrieve catalog and the define graph.

### Common subexpressions in a statement — `ARCH-SQL-CSE`

This section is the array lowering's. The relational lowering writes a value read twice as one column (section 10).

The lowering inlines a function at every call and a relation query's `let` at every reference, so one SELECT can hold
many copies of one value. The statement pass `SqlCse` binds each repeated value once, inside the expression that reads
it, in a one-element carrier array: `element_at(transform(array(named_struct('__sh0', <value>)), v -> <expression>),
1)`. A value of the row is bound at the expression, and a value of a lambda's variable at that lambda. The binding is
never a projected column: Spark's optimizer substitutes a column into each filter it pushes below the projection, and
adds a constraint per alias, so a column per value would be copied back and its constraints would explode.

A binding costs Spark's analyzer passes (the bound value resolves before the expression that reads it), so a statement
binds only what its size needs: one over 256 KB binds the values that save the most, until it is 256 KB or less. A value
that can raise an error (`raise_error`, a division, an `element_at` out of range, a numeric cast) is bound only where one
of its uses is evaluated whenever the expression is. Copies that differ only in lambda variable names are one value.

## 4. Environment

State flows down the tree as an immutable `Env` (`env/Env.scala`, `ARCH-ENV`), never through mutable
fields or globals. It carries the scope chain, the current context, parameter bindings, terminology
handles and the engine configuration (`TECH-CONFIG`).

## 5. Purity

Lowering performs no Spark action, no I/O and no shared mutation. Schema comes from types and the static
FHIR model, never from a running Spark session (`ARCH-NO-RUNTIME-SCHEMA`).

The array lowering builds each retrieve and the context frame once and references them by name. The relational lowering builds the context frame once and writes a retrieve's scan in each statement that reads it (`ARCH-SCAN-SHARE`). Each define
is its own named statement (`CREATE OR REPLACE TEMP VIEW`, or a temporary table or table at a
materialization barrier, `DATA-MATERIALIZE-STORAGE`), referenced by name, not inlined.

## 6. Conditionals

`if C then A else B` lowers to:

```
(A where cqlTrue(C))  UNION ALL  (B where not cqlTrue(C))
```

Each branch is lowered on its own and projected into the shared output schema. Every subject lands in
exactly one branch (`ARCH-CONDITIONAL`, `ARCH-COND-UNION`).

## 7. Retrieve pushdown

The Optimize pass collects predicates from every consumer of a retrieve and pushes the non-lossy ones to
the scan (`ARCH-PUSHDOWN`): value-set membership, literal date ranges and Period ranges
(`rules.TerminologyPushdown`, `DateRangePushdown`, `PeriodRangePushdown`). The precise filters stay
downstream, so the pushed filter only has to be a superset. The whole-measure differential runs the
optimized path against the Java reference, which catches a wrong pushdown (`CONF-GATE-MEASURE`).

## 8. Robustness

1. Sealed ADTs force every node to be handled. An unsupported node raises `UnsupportedNode` at compile
   time, never a plausible wrong plan (`CORE-NO-SILENT-MISLOWER`).
2. CQL semantics (3VL, intervals, quantities) live in a semantic library tested on its own
   (`TECH-SEMANTIC-LIB`).
3. Verifier checkpoints run between passes (`CONF-VERIFIER`): `OnlyKernelNodes` (in every build) and
   `WellFormedLibrary` after Load, `DefineGraph.assertAcyclic` in Resolve, `WellTyped` and `ResolvedNames` after
   Normalize.
4. Compile-time failures fail the whole measure. CQL-defined runtime conditions become per-row results.
5. No dependence on hash-map order, the wall clock or shuffle order. `__ordinal` keeps lists
   reproducible (`TECH-DETERMINISM`).

## 9. Extension points

- New data model: a new retrieve binding and model binding (`ARCH-SEAMS`, [data-model.md](data-model.md)).
- New terminology source: a new value-set table. The compiler doesn't change.
- New optimization: a rule added to a batch.
- New operator: an IR node, its lowering and a conformance test.

Spark SQL is the only lowering target (`ARCH-EXECUTE-NOT-TRANSPILE`).

## 10. The relational lowering — `ARCH-PLAN-DAG`

`lowering = relational` (`EMIT-SQL-LOWERING-KEY`), the default, lowers through a logical plan. A construct it does not
plan fails the compile with `UnsupportedNode`, naming the define. It never falls back to the array lowering.

- `plan/Planner.scala` builds the plan. It is a pure function of the normalized library. It plans each IR node once,
  so a node read twice is one plan node, and plans nothing it does not lower. A node's type is the translator's
  where Load kept one (`ARCH-TYPE-DIRECTED-LOWER`), else the IR typer's.
- `plan/Plan.scala` holds the plan nodes. Each is an immutable value, so two equal nodes are one node. A scalar is a
  value per subject. A list a computation iterates is a relation (`Rel`): rows of an ordinal and a value per subject.
  A reduction (`Reduce`: `exists`, `Count`, `First`, `in`, an aggregate) turns a relation into a scalar. A query
  binds its alias to the element of the relation it iterates. A retrieve is a `Scan` of its mount, filtered by its codes and profile. A list of resources is
  stored as its rows, as the array lowering stores it, and a reader reads those rows (`Rows`).
- `plan/PlanEmit.scala` writes the SQL from the finished plan: the base view of the subjects, then one view per
  define with its value as `__val`. A list define's value is its array. Each statement computes its values over one
  input, the base view or a relation's rows, joined flat on the subject to each define value and reduction they
  read. A relation is a statement of `(__subject_id, __ordinal, __val)` rows, and a reduction groups them by
  subject. A value a shared form reads several times (`Substring`, `PositionOf`) is a column one level below its
  readers.
- `plan/TemporalForms.scala` holds the forms over Dates and DateTimes (`EXEC-CANON-TYPE`). A value is
  `STRUCT<ts TIMESTAMP_NTZ, p INT, off INT>`: its own wall-clock time, its precision and its offset in minutes, null
  for the evaluation offset. A FHIR date or dateTime is typed from its text where it is read. A named precision below
  hour compares each value's own time, and every other comparison moves a value of hour precision or finer to the
  evaluation offset first. The evaluation offset is the run's `evaluation.offset`, a literal in minutes, so no form
  reads the session time zone (`LANG-EVALUATION-OFFSET`). A define publishes a value in the array lowering's
  text encoding, and a reader types it again. An interval is a struct of its two closed bounds. A closed null bound is
  the point type's minimum or maximum value (HL7 CQL 1.5.3 Reference, Interval Operators, Start and End), and an open
  null bound is unknown: a null, and a comparison with it is null (`LANG-INTERVAL`). FHIRHelpers `ToInterval` makes a
  Period with no start an open null low and one with no end a closed null high. A retrieve's folded date range is the `in` it came from, over the
  scan's rows.
- A FHIR choice element (`performed[x]`) has no value of its own in the plan (`LANG-CHOICE-MODEL`). `is T` tests the
  slot that holds a `T` (`performedDateTime`), `as T` reads it, typed from FHIR, and a type with no slot is false or
  null. A choice a conditional builds answers `is` and `as` branch by branch. A FHIR Quantity read this way is a
  struct of its value and calendar unit (FHIRHelpers `ToQuantity`). A date plus such a quantity reads the unit per row.
- A relation that reads an enclosing query's row (a correlated `exists`, `First` or `Count`, a `with` or `without`)
  is planned per row of that query. Its rows carry the subject, one key column per enclosing row it depends on (`__k_<binder>`,
  that row's ordinal) and that row's value (`__v_<binder>`). The reduction depends on each row it reads, and on each row
  that decides which value an ordinal of its input stands for, such as the row whose list an unnest reads. A row no part
  depends on is no key, and the rows that then repeat are kept once. A part that reads no enclosing row is planned alone and
  joined to the enclosing rows on the subject. The reduction groups by the keys and joins back to its query's rows on
  the subject and the row's ordinal. This is decorrelation into joins: no correlated subquery and no lambda
  (`EMIT-SQL-CORRELATED-JOIN`). `with`
  and `without` are an `exists` and a `not exists` per row. A code in a value set is its codings as rows,
  semi-joined to the expansion. `union`, `except` and `distinct` of resources compare them by identity, and
  `flatten` unnests each row's list in order.
- A tuple is a struct of its elements, a list element its array. A query of several sources is an inner join of
  them on the subject (and the enclosing rows' keys), one tuple of the aliases per row. A plan value with several
  readers is one column below them in each statement that reads it, so its SQL is written once. A correlated
  reduction reads its frame's input through a common table expression, so that input's SQL is written once.
- Each define is a view or a stored barrier by the materialize policy both lowerings share
  (`SqlMaterialization.decide`: populations and defines that filter under `costly`, every define under `all`). A
  define stored as a `table` is `<schema>.<object>`: its readers read that name, and the result reports it in
  `storedObjects`, which consumers read through. On the pipeline cut (`compilePipeline`, durable or not) a reader
  reads a stored define by its published dataset name, so each stored define is its own recipe (`PIPE-SQL-DAG-REUSE`).
- A statement is cut where the plan changes key a second time (`ARCH-STMT-CUT`). A correlated reduction in a frame
  whose rows are already keyed by an enclosing row is a stored statement, `<define>_red_<hash>`, and the frame input
  it reads is one too, `<define>_in_<hash>`. Without the cut, each nested reduction re-reads its enclosing input, so a
  statement's analyzer depth grows with every level: `EmergencyReturnWithin72Hours`'s `Return Pairs` reached the
  analyzer's 100 iterations.
- A change of grain over a let chain is cut too (`ARCH-STMT-CUT`). Where a GROUP BY, a DISTINCT or a per-subject
  collect reads two or more levels in a row that each read a column the level below computes more than once, the chain
  is stored as `<define>_let_<hash>` and the aggregate reads it. A frame input the chain reads as a common table
  expression would then be written in two statements, so it is stored as `<define>_in_<hash>` and both read it. A cut
  equal to a stored define reads the define, and the reverse. A Databricks SQL warehouse that plans the aggregate
  over the chain inlined copies each level once per read, so its planning time grows with depth: a twelve-let chain
  under a query's dedup did not plan in five minutes. Over the stored chain it plans in about a second
  (`CONF-GATE-WAREHOUSE-PLAN`).
- A statement is cut by its analyzer depth too (`ARCH-STMT-CUT`). Spark analyses N nested levels in about N + 3
  iterations, and the bound is 25. Where a frame's next bound-column level would take its relation past 16 iterations,
  the levels below are stored as `<define>_deep_<hash>` and the level reads them. The estimate weighs 1 per nested
  SELECT, 2 per explode or posexplode and 3 per other generator, as measured on Spark. The 6 iterations left over
  are for what a statement's readers add on top. Without the cut, `nested-single-value` stopped at N = 32 on the
  analyzer bound (`CONF-GATE-GROWTH`). A frame input a deep cut reads as a common table expression is stored first,
  `<define>_in_<hash>`, and the cuts and the define's statement read it. Inlined, it was computed once per level
  cut: `EmergencyReturnWithin72Hours`'s `Return_Pairs` computed one input in five statements.
- On the pipeline cut each cut is a recipe of its own, of kind `cut`, so it is stored before its readers run
  (`EMIT-SQL-CUT-RECIPE`). Folded into its reader's `WITH` query it would cut nothing, since Spark inlines a common
  table expression.
- A System Quantity is a struct of its value and unit. A comparison converts two known units by the UCUM table, scales
  a unit known per row to a literal's (a native map lookup), and compares two units known per row only when they are
  equal.
- Every filter the relational lowering writes, the null filters of `collapse` and `Mode` too, reads its predicate as
  the one value of a generator (`LATERAL VIEW explode(array(<predicate>))`). Spark does
  not push a filter on a generated column below its generator, so the filter does not copy into itself the bound
  columns its predicate reads at each level below. Without it, a predicate over a deep chain of bound columns grew
  the optimized plan past the time limit.
- `collapse` is gaps and islands (`EVAL-COLLAPSE-ISLANDS`). Over the intervals in order of their starts, a running
  `max` keeps the latest end so far, and `lag` reads it for the next interval. An interval starts an island when it
  starts after the successor of that end, or with `per 1 <unit>` after that end plus one unit, both cut to the unit (a
  second cut drops the milliseconds). A running count of the starts numbers the islands, and each island is one
  interval from its least start to its greatest end. An interval with an unknown bound stays as it is, since whether
  it overlaps another is unknown: it is in a window partition of its own, where each row starts an island, so the
  input is read once. A null list gives null.
- Both lowerings share the SQL forms of scalar operators (`SqlScalarForms`) and the data and value-set sites
  (`SqlSites`), so each operator has one form.
- The relational lowering calls no `cql_` function and writes no lambda, but for the fold that takes the Min or Max of
  Dates or DateTimes (`EMIT-SQL-RELATIONAL`). An aggregate clause that is no running sum is a recursive common table
  expression with one step per row of its input, which is stored (`LANG-QUERY-AGGREGATE`, `ARCH-STMT-CUT`). `StructureCensusSpec` checks it on every fixture when
  `-Dcqldatabricks.structureGate=true`.
- Neither lowering writes a regular expression over data rows but Spark's `split` for a CQL Split whose parts are read
  as a list (`EMIT-SQL-NO-REGEX`). Spark SQL has no other function that splits a string into an array. `Last` of a
  Split at a separator that cannot overlap itself is `substring_index`, the text after the last separator. Date and
  date-time text loses its offset through `endswith`, `right`, `left` and `translate`, in two levels: the offset and
  the local part each read the text alone. The offset is the last characters of the text. Case-insensitive
  string equivalence reads tabs and line breaks as spaces through `translate`. `StructureCensusSpec` checks it on
  every fixture under both lowerings.

The relational lowering is the default (`EMIT-SQL-LOWERING-KEY`). `relational-ratchet.txt` lists the gate cases that
still fail under it (`CONF-RELATIONAL-RATCHET`), and the list is empty. CI runs the gates under the default, and again
under `arrays` until the array lowering is removed.

### Correctness, feasibility and optimization — `ARCH-FEASIBILITY-REPRO`, `ARCH-OPTIMIZATION-OPTIONAL`

A rule of the relational lowering is in one of three tiers.

- Correctness: the answer matches the CQL Reference.
- Feasibility: the plan stays within a hard limit on a supported engine. The hard limits are the run and plan time limit
  (`CONF-RUN-TIME-LIMIT`), Spark's analyzer bound, the statement text a warehouse accepts and a warehouse planning time
  that grows with depth (`CONF-GATE-WAREHOUSE-PLAN`). A feasibility rule is in the base lowering. It enters only with a
  reproduction that fails a hard limit without it, and it is the simplest general rule that clears the limit with
  margin. The cuts (`ARCH-STMT-CUT`) are feasibility rules.
- Optimization: the plan is only smaller or faster. Each one is in the optimization list (`Config.optimizations`). A
  run applies every one. `NoOptimizationsDifferentialSpec` runs the differential with the list empty
  (`CONF-GATE-NO-OPTIMIZATIONS`), so each is shown to change no answer.

The base lowering writes each construct one plain way, as a person writes SQL: a common table expression read several
times, joins, `GROUP BY`. Gates check correctness and feasibility. Statement counts, bytes, statements stored twice and
the reference-SQL budget are reports.

The optimization list. None has a measure at 1,000,000 patients on the warehouse yet. Each is dropped if such a
measure shows no gain.

| ID | Trigger | Gain | Measured need |
|---|---|---|---|
| `ARCH-OPT-ARRAY-REDUCTION` | an `exists`, `Count` or `First` over an array the row holds | no unnest, group and join back | measured on `StatinAfterCardiacEvent` on local Spark only |
| `ARCH-OPT-LIFT-READ-BINDERS` | a nested reduction whose lift has enclosing binders it does not read | smaller lifts: `nested-first` bytes at N = 32 | no hard limit on record |
| `ARCH-OPT-EQUAL-CUTS` | two cuts with equal SQL once binder columns are named by content | fewer statements: `ChildAsthmaEmergencyFollowUp` stored 58 without it, 28 with it | statement count on local Spark |
| `ARCH-OPT-EQUAL-DEFINES` | a define or cut whose SQL equals an earlier stored relation | one computation for both | statement count on local Spark |
| `ARCH-OPT-SHARED-FIELD` | a field of a computed value two readers share | the measures are 0.2 to 0.6 percent smaller | bytes on local Spark |
