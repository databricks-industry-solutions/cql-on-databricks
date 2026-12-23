# Relational lowering

Status: settled in review (`DEC-RELATIONAL-LOWERING`). It is built behind the `lowering` key. The array lowering is
still the default. The requirements it settles are in the [compiler registry](../../compiler/docs/requirements.md).
The design is in [engine-design.md](../../compiler/docs/engine-design.md), section 10.

## Problem

The array lowering writes each list operation as a lambda, a higher-order function or a call to a catalog or SQL
user-defined function. Spark's analyzer and optimizer cost grows with each level of nesting. An opaque call hides
the shape from them.

Today's lowering, with `materialize.mode = costly`, stores 193 statements across the ten example measures. It emits
1,285 lambdas and 2,470 `cql_` calls. Its largest statement is 161 KB.

Each UDF also adds a session start. The timings of the current lowering include it.

## Decision

The compiler has one SQL lowering. It emits no lambda, no higher-order function and no catalog or SQL UDF.

One exception: Min and Max of Dates or DateTimes whose precision can vary are CQF's left fold, one `aggregate` whose
lambda reads only the running value and the next one. The fold's answer depends on the order of the values, and its
uncertain comparison (`@2012` against `@2012-05-01`) has no total order, so no aggregate without a lambda gives it.
The lambda is a leaf over two scalars, so it adds no nesting and no plan growth.

A second exception: Product is a left fold, one `aggregate` from one of the operand's type (Integer, Long or Decimal)
whose lambda is the running value times the next. The CQL Reference gives the exact product, and Spark SQL has no exact
product aggregate: a product by logarithms in DOUBLE loses the last digits of a wide product. A Decimal item is held
as `DECIMAL(17,8)`, because Spark keeps at most 6 places of a `DECIMAL(28,8)` times a `DECIMAL(28,8)`. An item of
10^9 or more raises an error before that cast, with ANSI mode on or off. Null items are a factor
of one, and a list with no value left gives null. The structure census allows exactly these two shapes.

A list that a computation iterates is a relation. Its key is the parent's key plus an ordinal. A list that is only
carried stays an array.

Dates and date-times are typed once, where a relation is read.

Statements are cut where the plan changes grain, or where a node has readers in two statements. They are never cut
by size. Each cut is its own recipe on every run path.

The lowering replaces the array lowering, its carriers, the SQL sharing pass and the UDF catalog.

### The decisions and their reasons

| Topic | Decision | Reason |
|---|---|---|
| Starting point | The archived first cut is read-only. New work starts on a branch off `main`. No code is copied from it. | The archive gave correct answers on the ten measures. It also gave a wrong answer from a name capture, and it stored 6.5 times as many statements. Its ideas and tests are rewritten. |
| `aggregate` clause | A running sum is a sum. Any other fold to one value, and `R union { e }` read by `Last(R)`, is a recursive CTE over (key, ordinal) with a relational step, `MAX RECURSION LEVEL 2147483647` and `LIMIT ALL`. Any other aggregate fails the compile. | A fold's answer depends on every step before it, so it has no form as a join, an aggregate or a window. A closed form of the rolloutIntervals fold exists for day-precision Dates with no null element, but a null element, a repeated value and a coarser precision each change `Last(R)`, so it is not exact. The recursive step is the scalar lowering of the CQL step, with the same null rules. A row limit or a level limit would fail a run for every subject because of one subject's data. |
| `singleton from` over several elements, `Message` with severity `Error` | Null, with a per-row runtime-condition flag. This is a declared deviation from CQF, which raises. | One statement computes every subject at once. A raised error would fail the run for every subject because of one subject's data. Null plus a per-row flag keeps the other subjects' results and still shows the condition. |
| Run path | One recipe per cut, on every run path. | Every stored statement costs about 2 s on the warehouse, whatever its form. The count decides the cost, so one recipe per cut stands. |
| `materialize.mode` | Chooses only which define results are published as tables. Cuts follow `ARCH-STMT-CUT` under every mode. | Cuts keep each statement inside the analyzer bound and the time limit, so a publishing choice must not remove them. Before relational defines were stored, `OlderAdultPreventiveCare` took the whole 7-minute budget. Before the cut rule, `EmergencyReturnWithin72Hours` reached the analyzer's 100 iterations. |
| Rule tiers | Correctness, feasibility and optimization (`ARCH-FEASIBILITY-REPRO`, `ARCH-OPTIMIZATION-OPTIONAL`). Gates check correctness and feasibility. Counts, bytes, statements stored twice and the reference-SQL budget are reports. | A smaller plan alone is not a reason for a rule. The archive stored 6.5 times as many statements and ran 3 to 3.3 times slower, so a count is a report to read, and a hard limit is the gate. |
| Statement depth | A frame's levels are stored once they would pass 16 analyzer iterations (`ARCH-STMT-CUT`). | A chain of dependent values is one level each, so a statement grows as deep as the chain. Spark analyses N levels in about N + 3 iterations against a bound of 25. The depth is the hard limit, so the cut is by depth, not by size or node count. `nested-single-value` stopped at N = 32 without it and reaches N = 32 with it. |
| Root independence | One scan per resource type and owning library. A define's identity covers only the scan columns it reads, named by their content. | A result is identified by what it computes (`DEC-RESULT-IDENTITY`). |
| `describe` wire name | The name "carrier encoding" stays. | It is a wire contract with clients. A rename would change the protocol without changing its meaning. |
| Old `cql_*` functions | The first deploy after removal drops them from the runtime schema. | After removal, nothing calls these functions. The deploy drops them, so no unused function stays in the runtime schema. |
| Time limits | Five minutes per statement's analysis and planning, and per run, everywhere (`CONF-RUN-TIME-LIMIT`). A limit hit is a result. | A statement check that runs after the statement returns cannot stop a hung statement (`CONF-PERF-STATEMENT-LIMIT`). The limit cancels it. The limit is never raised to get a pass. |

## Rejected alternatives

| Alternative | Why it was rejected | Measured fact |
|---|---|---|
| UDFs as a sharing device | A Unity Catalog Scala function is refused inside a lambda and in some join conditions. A plan of opaque calls grows about four times every two levels. Each session pays a cold start. | Not measured. |
| SQL UDFs | Spark inlines them, so they do not shrink the plan. | Not measured. |
| Raising `spark.sql.analyzer.maxIterations` | It moves the limit and keeps the growth. | Shared values read twice under a predicate cost about N + 3 iterations, and about 65 times more plan per doubling: 4 KB at N = 4, 270 KB at N = 8, server out of heap at N = 16. The session accepts the setting. |
| Cuts by size or node count | They hide the shape that grows, and they depend on thresholds. | A smaller largest statement did not make the archive faster. The archive's largest statement is 48 KB, against 161 KB today, yet it stored 6.5 times as many statements and ran 3 to 3.3 times slower. The count dominates the cost. |
| A recipe that folds its cuts into one `WITH` query | Spark inlines common table expressions, so the cuts do nothing. | Not measured. |
| Two lowerings side by side | `AGENTS.md` allows one implementation path per feature. | Not measured. |

## Measured facts

Each table gives its date and where it ran. Numbers are copied from the measurements. A version is given only where
the record gives one.

### Spark shapes (2026-12-16, Spark 4.1.2, local Spark Connect on the conformance server)

The least `spark.sql.analyzer.maxIterations` that still analyses N levels of each shape:

| Shape | Iterations | Optimized plan |
|---|---|---|
| Nested `SELECT` levels: projections, filters, subqueries, windows, `USING` joins under `SELECT *` | about N + 3 | linear |
| N left joins written flat in one `FROM` | 3, whatever N | grows faster than linear (559 KB at N = 200), analysis stays fast |
| `posexplode` chain (`LATERAL VIEW`) | about 2N + 4 | linear |
| `inline` generator chain | about 3N | linear |
| Shared values read twice by the next level, under `WHERE`, inner `ON`, semi `ON` or `HAVING` | about N + 3 | about 65 times per doubling: 4 KB at N = 4, 270 KB at N = 8, server out of heap at N = 16 |
| The same values as grouping keys or window keys | about N + 3 | linear to N = 200 |
| Lambdas nested in lambdas | about N + 3 | linear, but N = 64 fails in the Connect transport (protobuf nesting) |

The weights for the analyzer-depth estimate are 1 per nested `SELECT` level, 2 per `posexplode`, 3 per generator and
0 for a join in a flat `FROM`. Under a bound of 25, a statement holds about 22 nested levels.

Predicates are the shape that explodes: `WHERE`, `ON` of inner and semi joins, and `HAVING`. Grouping keys and window
keys did not explode on this Spark.

Plan text beyond about 64 levels is no longer printed. `EXPLAIN` returns a 154-character placeholder there, so plan
size was measured to N = 64.

Three ways to reduce a list that a row holds, over 2,000,000 rows of 1 to 8 structs: native array functions 0.61 s,
`posexplode` plus `GROUP BY` 0.78 s, and a correlated `LATERAL` subquery 1.69 s.

`date_trunc` on `TIMESTAMP_NTZ` returns `TIMESTAMP`. For `2024-03-10 01:30` it printed the same value in UTC,
`America/New_York` and `Asia/Kolkata`. A value inside a daylight-saving gap was not tested.

### Baselines on today's lowering (2026-12-16, 189 corpus entries, Spark version not recorded)

Every corpus entry lowers. 58 have no lambda, higher-order call or UDF call. In total there are 1,278 stored
statements, 190 views, 7.2 MB, 4,489 lambdas and 3,702 `cql_` calls. The largest statement is 159 KB
(`FhirWithSingletonDefine`).

Growth under an analyzer bound of 25 iterations, each family run for N = 1 to 32:

| Family | Stops at | Why | Bytes as N doubles |
|---|---|---|---|
| `let-chain` | reaches 32 | | linear |
| `function-calls` | reaches 32 | | linear, about 200 bytes per call |
| `shared-where` | N = 8 | a statement over 10 s | 1,090 at N = 2, 3,178 at N = 4 |
| `shared-with` | N = 8 | a statement over 10 s | 1,151 at N = 2, 3,239 at N = 4 |
| `nested-first` | N = 16 | the analyzer bound | linear in bytes, iterations grow |
| `nested-lists` | N = 16 | a statement over 10 s | 1,410 at N = 4, 15,201 at N = 8 |
| `choice-reads` | N = 1 | not lowered: the typer cannot type an element of a mixed list for `is` | |

### The IR typer against the translator (2026-12-16, Spark version not recorded)

Over every expression of the 189 corpus entries after Normalize, 17,855 nodes carry a translator type. In each node's
own scope, 15,820 agree, 1,992 are ones the typer knows less about, 43 are ones the translator says nothing about,
and 0 differ. Three typer bugs were fixed on the way (26 nodes). Typing with the translator's type is kept, as
`ARCH-TYPE-DIRECTED-LOWER` requires.

### Binder names (2026-12-16, Spark version not recorded)

Over 1,421 defines, 54 use a binder name more than once. A wrong answer on today's lowering came from a binder that
captured a caller's alias. The fixture `FhirFunctionArgumentCapture` showed it: `later` was 0 on every row of 19
patients, and CQF gives 2, 1, 0 for rk1. `ARCH-RESOLVED-NAMES` fixed it (commit `eb5a9fb9`). The
emitted SQL changed on 19 corpus entries, by 0.14 percent more bytes in total, and no stored-statement count changed.

### The archive's gates (2026-12-16, local conformance server, Spark version not recorded)

Each gate ran under a seven-minute alarm. The differential ran in 53 chunks.

| Gate | Measured | Pass | Fail | Not lowered | Time limit |
|---|---|---|---|---|---|
| Differential libraries | 186 | 119 | 19 | 48 | none |
| Operator cases | the cases it lowers | | 52 (34 comparison, 18 arithmetic) | not counted | none |
| Measure-score tests | 38 of 54 | 38 | 0 | | the run, after 7 measures |

The archive's failing set is at least 119 keys: 67 differential libraries and at least 52 operator cases. No measure
test was seen to fail.

### Warehouse statement cost (2026-12-16, a serverless Pro warehouse, size Large, already warm)

Each chain is N statements, each reading the one before it. Each statement copies a 10,000-row table. The scratch
schema, the warehouse and its profile are not named here.

| Form | 1 | 10 | 50 | 200 |
|---|---|---|---|---|
| Temporary view (no barrier) | 0.36 s | 0.27 s each | 0.37 s each | Fails: `VIEW_EXCEED_MAX_NESTED_DEPTH`, the view nesting limit is 100 |
| Temporary table | 2.46 s | 1.99 s each | 2.00 s each | Time limit after 140 statements, 2.16 s each |
| Temporary tables in one `BEGIN ... END` request | 1.81 s | 1.79 s each | 1.68 s each | Time limit: the one request ran 300 s and the warehouse cancelled it |
| Managed table | 2.03 s | 2.02 s each | 1.95 s each | Time limit after 152 statements, 1.98 s each |

| Probe | Result |
|---|---|
| `SELECT 1` on a warm session | 0.16 to 0.20 s |
| Reading the last table of a chain | 0.33 to 0.67 s |
| Largest statement text accepted | 8 MiB (4.95 s). 16 MiB is refused: "Query text size exceeds limit" |
| 8 temporary tables, one at a time | 17.44 s |
| The same 8, four at a time in one session (`execute_async`) | 12.85 s, 1.36 times faster |

A scripting block saves about 0.2 to 0.3 s per statement. The form does not decide the cost. The count does.
Temporary views are not barriers, and a chain deeper than 100 fails.

### Example measures at synthetic scale (2026-12-17, Spark 4.1.2, local Spark Connect on one laptop)

Each run used a fresh server, the seven-minute alarm, the five-minute run limit and the harness default
`materialize.mode = all`.

| Measure | Patients | Lowering | Lower | Run | Stored | Bytes | Largest statement |
|---|---|---|---|---|---|---|---|
| `AdultFluImmunization` | 4,800 | arrays | 17 ms | 7.6 s | 7 | 58 KB | 31 KB |
| | 4,800 | relational | 18 ms | 11.5 s | 7 | 69 KB | 23 KB |
| | 96,000 | arrays | 17 ms | 12.3 s | 7 | 58 KB | 31 KB |
| | 96,000 | relational | 13 ms | 14.5 s | 7 | 69 KB | 23 KB |
| `EmergencyReturnWithin72Hours` | 1,200 | arrays | 46 ms | 19.7 s | 17 | 197 KB | 80 KB |
| | 1,200 | relational | 39 ms | 41.5 s | 26 | 232 KB | 34 KB |
| | 96,000 | arrays | 58 ms | 40.6 s | 17 | 197 KB | 80 KB |
| | 96,000 | relational | 40 ms | 65.0 s | 26 | 232 KB | 34 KB |
| `StatinAfterCardiacEvent` | 2,100 | arrays | 91 ms | 49.3 s | 53 | 876 KB | 82 KB |
| | 105,000 | arrays | 81 ms | 69.8 s | 53 | 876 KB | 82 KB |
| | any | relational | refused at compile: `Union`, "a list not yet planned" | | | | |

- No plan or run reached the limit on either lowering.
- `AdultFluImmunization` is near parity: the same 7 stored statements, and 1.19 times the wall time at 96,000 patients.
- `EmergencyReturnWithin72Hours` stores 26 statements under relational against 17 under arrays (1.53 times). It is
  21.8 s slower at 1,200 patients and 24.4 s slower at 96,000. The gap barely grows with the data. It is about 2.5 s
  per extra stored statement on local Spark.
- Statement count is the measured cost. The early check and the warehouse run both found it.
- `Numerator` and `Return Pairs` each plan their own reduction of `Visit.returnsWithin(72)`. Planning it once keyed by
  `Visit` alone would store it once.
- Lowering time is under 0.1 s for each measure on both lowerings.
- An earlier proposal allowed stored statements of at most 1.5 times today's count.

### Early check of the archive against today's lowering (2026-12-16, Spark version not recorded)

Counts are offline, over all ten measures, under `materialize.mode = costly`. Run times are local Spark Connect on the
conformance server, with each measure's own synthetic patients replicated with fresh ids.

| | Stored statements (10 measures) | Views | Total SQL | Largest statement | Lambdas | `cql_` calls |
|---|---|---|---|---|---|---|
| Today | 193 | 82 | 3,710 KB | 161 KB | 1,285 | 2,470 |
| Archive | 1,257 | 276 | 4,338 KB | 48 KB | 0 | 0 |

| Measure | Patients | Today | Archive | Archive stored statements (today's) |
|---|---|---|---|---|
| `AdultFluImmunization` | 4,800 | 7.2 s | 16.3 s | 32 (7) |
| `AdultFluImmunization` | 96,000 | 7.8 s | 23.6 s | 32 (7) |
| `StatinAfterCardiacEvent` | 2,100 | 45.5 s | 144.9 s | 241 (33) |
| `StatinAfterCardiacEvent` | 105,000 | 65.4 s | 216.8 s | 241 (33) |

The archive has no lambda and no UDF call, and its largest statement is smaller. It stores 6.5 times as many
statements, and it runs 3 to 3.3 times slower at about 100,000 patients. Per stored statement it is cheaper, at about
0.9 s against 2 s. At the warehouse floor of about 2 s per stored statement, the archive's 241 statements for
`StatinAfterCardiacEvent` are an estimate of about 8 minutes in sequence. This is an estimate from the floor, not a
warehouse run.

### Time zones (2026-12-17, Spark 4.1.2, local)

Each form below gave the same result under the session time zones `UTC`, `America/New_York` and `Asia/Kolkata`. The
set includes a value in New York's daylight-saving gap (`2024-03-10T02:30`). The forms are casts between text, `DATE`
and `TIMESTAMP_NTZ`, `year`, `month`, `day`, `hour`, `minute`, `second`, `make_timestamp_ntz`, `timestampadd`,
`timestampdiff`, and `TIMESTAMP_NTZ` plus `make_interval`, `make_ym_interval` or `make_dt_interval`. `date_trunc`
returns `TIMESTAMP`, so no form uses it. A cast of `TIMESTAMP_NTZ` to text drops zeros at the end of the fraction, so
the render adds one microsecond first.

The whole relational differential passes in `America/New_York` (177, 116 and 156 s, in three chunks) and in
`Asia/Kolkata` (152, 144 and 169 s). In `New_York`, the array lowering fails `DateTimeOffsetPrecision` and
`FhirAgeOnsetPrevalence`.

With an explicit evaluation offset of `+05:30`, the relational lowering passes all nine cells of
`DateTimeEvaluationOffset`. The array lowering differs on eight.

## Where it stands

- The `lowering` key picks the SQL lowering: `relational` (the default) or `arrays` (`EMIT-SQL-LOWERING-KEY`).
  `Config.Lowering` has both values. Any other value is a config error.
- `Lowering.lower` is the one entry every caller uses. It calls one lowering only. Neither lowering falls back to the
  other.
- The relational lowering plans each construct as it is built. A construct it does not plan yet fails the compile
  with `UnsupportedNode`.
- Cuts are recipes on the pipeline cut only (`EMIT-SQL-CUT-RECIPE`). The inline warehouse path and the
  session result store do not yet run under relational.
- No client code sets the `lowering` key. Client runs use the default, the relational lowering.
- `compiler/conformance/src/test/resources/relational-ratchet.txt` lists the gate cases that still fail under
  relational, and it is empty. CI runs the gates under the default and again under `arrays`.
- The relational lowering is the default. The array lowering, its carriers and the UDF catalog are removed in a later
  release. The `lowering` key goes with them.
