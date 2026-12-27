# Configuration

The compiler reads its settings from one immutable `Config` (`core/src/main/scala/com/databricks/cql/env/Config.scala`). A request supplies the keys as `overrides`, a map of dotted names to strings. `Config.resolve` applies each override over the default, and the result is frozen into the compile's `Env`. Keys not listed here are ignored. A key that is retired (`lower.project_fuse` and `lower.retrieve_views`) is refused with a 400 response, and a known key whose value does not parse fails the compile, naming the key and the value (`SVC-PROTOCOL`, `CORE-NO-SILENT-MISLOWER`).

The client sets some of these keys from its builder methods, as described in [the compiler service guide](compiler-service.md).

## Keys

| Key | Default | Effect |
|---|---|---|
| `evaluation.offset` | `+00:00` | The offset for a date-time with no offset, written `+hh:mm` or `-hh:mm`, at most `14:00` (`LANG-EVALUATION-OFFSET`). |
| `optimize.retrieve_pushdown` | `true` | Moves value-set, date, and Period predicates onto the retrieve (`ARCH-PUSHDOWN`). `false` runs the query as written. |
| `lower.cte_defs` | `true` | Parsed and recorded. The compiler does not read it. |
| `verifiers.enabled` | `true` | Runs the verifier checkpoints between passes (`CONF-VERIFIER`). |
| `emit.object_prefix` | empty | Prefixes the session object names, with each character outside letters, digits, and underscores replaced by `_` (`EMIT-SQL-OBJECT-PREFIX`). Set it when one session lowers more than one library, since two libraries that define the same name would otherwise overwrite each other's views. |
| `debug.dump_dir` | empty | Parsed and recorded. No compiler code reads it. The conformance tests write their artifacts under the `cqldatabricks.dumpDir` system property instead, which defaults to `build/dump`. |
| `materialize.mode` | `costly` | `costly` stores measure populations and defines that prune rows. `all` stores every define. `none` stores none. The reasons are in [barrier reasons](#barrier-reasons) (`DATA-MATERIALIZE-POLICY`). |
| `materialize.cost_threshold` | `8192` | Parsed and recorded. The compiler does not read it, because the barrier decision is the semantic classification in [barrier reasons](#barrier-reasons). |
| `materialize.skip_unfiltered_retrieves` | `true` | Under `costly`, a bare unfiltered retrieve stays a view (`DATA-SKIP-UNFILTERED`). Under `all`, the mode stores it anyway. |
| `materialize.retrieves` | `none` | Must be `none`, so no retrieve is stored. Any other value fails the compile, naming the setting (`DATA-RETRIEVE-BARRIER-OPT`). |
| `materialize.as` | `temp_table` | Where a barrier is stored. `temp_table` is a session temporary table, which only Databricks has. `table` is a table in `materialize.schema`, which any Spark runs (`DATA-MATERIALIZE-STORAGE`). |
| `materialize.schema` | empty | The `schema` or `catalog.schema` that `table` barriers are created in. Required with `table`, and limited to plain identifiers. |
| `materialize.boundaries` | `<cost>` when unset | Not a request key. Runtime mode sets an explicit set of barrier keys in code. When the set is unset, the classifier chooses the barriers (`BUILD-COMPILE-SERVICE`). |
| `terminology.adapter` | empty | Parsed and recorded. The compiler does not read it. The value sets a run uses come from the request's `terminology` field (`DATA-TERMINOLOGY-ADAPTER`). |

Two keys look like settings but are not read from a request. `optimizations` is always the full set of five optimizations, and no key turns one off (`ARCH-OPTIMIZATION-OPTIONAL`). The `recordedView` method writes every resolved value into the output, so a result can be traced to the settings that produced it (`TECH-DETERMINISM`).

## Barrier Reasons

A define is stored as a barrier when the materialize decision says so, and the decision has one reason term. The result reports the reason for each define (`SqlMaterialization.Decision`), which makes the policy easy to inspect.

| Reason | Set when |
|---|---|
| `population` | The define is a measure population. |
| `valueset` | A retrieve filters by a code or value set. |
| `date` | A retrieve has a folded date range or a Period scan window. |
| `profile` | A retrieve has a profile constraint (`LANG-RETRIEVE-PROFILE`). |
| `filter` | A query has a `where`, `with`, or `without`. |
| `passthru` | A bare unfiltered retrieve. It stays a view under `costly`. |
| `pushdown` | A query reads a sibling define that is already staged. It stays a view. |
| `scalar` | A scalar or reduction over one subject. It stays a view. |
| `base` | The base view, which stays a view. |
| `mode-all` | `materialize.mode = all` stores the define. |
| `mode-none` | `materialize.mode = none` makes the define a view. |

Under `costly`, a define is a barrier when any of the first five reasons applies, and a view otherwise.

Barriers are stored as configured by `materialize.as`. A `temp_table` barrier is created with `CREATE OR REPLACE TEMPORARY TABLE`. A `table` barrier runs `DROP TABLE IF EXISTS` first and then `CREATE TABLE`, so a run that creates `table` barriers replaces them. Every reference to a `table` barrier reads `<schema>.<name>`.

## System Properties

| Property | Default | Effect |
|---|---|---|
| `-Dcqldatabricks.dumpDir` | `build/dump` | Conformance tests only. Where the per-fixture artifacts are written. |
