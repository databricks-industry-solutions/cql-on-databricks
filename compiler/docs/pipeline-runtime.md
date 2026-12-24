# Pipeline plans — `/compile-pipeline`

`/compile-pipeline` compiles a measure into a `PipelinePlan`: one SQL recipe per materialized define.
A caller builds and runs its own dataset graph from it. The compiler describes the plan; it doesn't run
it (`BUILD-COMPILE-SERVICE`, `PIPE-RUNTIME-COMPILE`). In this repository the client (`cql_databricks.result`) is
the caller: it runs each recipe on a SQL warehouse or cluster.

## 1. What a caller does — `PIPE-SQL-DAG-REUSE`

1. Describe once: `/describe` returns the `LibraryGraph`.
2. Compile once: `/compile-pipeline` returns the plan.
3. Check the compiler version in the response against the one it expects (`CORE-DETERMINISM`).
4. Build one dataset per recipe, wired by `recipe.reads`.

## 2. Recipes

`CompileService.compilePipeline` lowers the measure once and cuts the define graph at each materialized
define (`CompileService.cutPlan`). A reference to a materialized sibling becomes a read of that sibling's
published dataset, recorded in `reads`. Results are the same as the fully inlined script.

Each recipe (`DatasetRecipe`, Python `DatasetRecipe` in `providers.py`) has:

| Field | Meaning |
|---|---|
| `name` | The published dataset name |
| `target` | The define it computes |
| `reads` | The published siblings it reads, sorted (`PIPE-READS-SORTED`) |
| `statements` | The DDL script for the interactive path (`CREATE OR REPLACE TEMP VIEW`, and a temporary table or table per barrier) |
| `query` | The same logic as one `WITH … SELECT * FROM <target>`, with no DDL, for a declarative orchestrator |
| `library`, `libraryVersion`, `define` | The ELM coordinates, with the define's raw name |
| `sqlFile` | A deploy-ready `CREATE OR REFRESH MATERIALIZED VIEW` (or `VIEW`) statement (`PIPE-EMIT-SQL`) |
| `kind`, `valueColumn` | The row shape (`scalar`, `relation`, `resource`) and its payload column |
| `durable` | The durable identity, when the request asks for it (section 4) |

The row shape travels with the recipe, so a reader never probes the schema (`ARCH-NO-RUNTIME-SCHEMA`).
Scalars publish `(__subject_id, __val)`. Relations publish `(__subject_id, __ordinal, __val)`
(`EMIT-SQL-VALUE-COLUMN`). Under the arrays lowering, null sidecars are views that re-inline in each consumer.

### Dataset names

`SqlNames.datasetName` builds the published name: `{library}_{version}[_{paramHash}]__{define}`, all
lower-cased and sanitized. `paramHash` is the first 8 hex digits of a SHA-256 over the parameters, so the
same measure with different parameters publishes different datasets.

### String literals — `EMIT-SQL-LITERAL`

Spark reads backslash escapes inside a SQL string literal, and it reads `'it''s'` as two adjacent literals, `'it'`
and `'s'`, joined into `its`. So a string goes into SQL as one literal with each backslash written `\\` and each
quote written `\'` (`SqlExpr.quote` in the compiler, `relation.literal` in the client). A CQL string arrives
unescaped from the translator, so `'kg\'m'` in CQL is the four characters `kg'm` and reaches SQL as `'kg\'m'`.
The fixture `QuotedLiteral` covers each CQL escape, and a code, display, parameter and tuple element name.

### Shared reads as datasets — `PIPE-READ-DATASET`

`materialize.retrieves` (default `none`) can publish filtered retrieves as their own recipes: `costly`
publishes reads used at `materialize.retrieve_min_reuse` (default 2) or more call sites, `all` publishes
every filtered read. Bare retrieves are never published. A read recipe has `kind = "resource"`, payload
`__resource`, no `reads`, and a content-addressed name `read_<type>[_<filter>]_<hash8>`
(`passes/RetrieveReads.scala`). It is ordered before the define recipes. The relational lowering accepts only `none` and refuses any other value.

## 3. Libraries

`deps` carries the dependency ELM or CQL for one root library (`BUILD-COMPILE-LINK`).
`LibraryLinker.link` flattens root and dependencies into one library and `prune` drops what no root
needs. The service does no library lookup: the caller resolves the include closure and sends it. A
missing dependency fails the compile (`CORE-NO-SILENT-MISLOWER`).

## 4. Durable identity — `PIPE-DURABLE-IDENTITY`, `RUN-CLIENT-RESULT-IDENTITY`

With `durable: true`, each recipe carries a `durable` object: `format` (`cql-result-identity-v1`),
`fingerprint`, `reusable` and `parameters` (`service/DurablePlan.scala`).

- The fingerprint is a SHA-256 over the format, the recipe's query, the typed values of the parameters
  in the define's dependency closure, the `[read, fingerprint]` pairs of its upstream recipes and the bound
  data source's `catalog.schema`.
- The destination, the caller and the compiler version are not part of it (`DEC-RESULT-IDENTITY`).
- A durable compile that retrieves data needs a `data` binding for each retrieve call site, and each bound
  relation needs an identity (`BIND-CALL-SITE`, `CLIENT-RESOLVER-IDENTITY`). A retrieve the request does not
  bind fails, naming its site, because the result would have no source address.
- `reusable` is false for a define that uses `Now`, `Today`, `TimeOfDay` or `Random`, and for every define
  that reads one.

The client reads each sibling through an outer CTE over its current Delta table, and embeds the compiler
query unchanged. No compiler SQL is parsed or rewritten. This is calculation identity. It says nothing
about whether the source data changed: the data source serves as-of data.

## 5. Tests

- `SqlDagReuseSpec` (`PIPE-SQL-DAG-REUSE`): one recipe per materialized define, sibling reads declared,
  and per-subject results identical to the fully inlined script.

## 6. The interactive client — `BUILD-CLIENT-SESSION`, `BUILD-CLIENT-QUERY`, `BUILD-CLIENT-POPULATIONS`

`cql(source)` returns a lazy `CqlQuery`.

```python
q = client.cql("cql/MyMeasure.cql").with_measurement_period("2026-01-01", "2026-12-31")
q.elm()              # ELM JSON
q.dag()              # the LibraryGraph (an alias of describe())
q.populations()      # the measure population defines
q.exec("Numerator")  # one target: a DataFrame
q.exec()             # the populations: {define: DataFrame}
```

The result follows the call: one named target gives a DataFrame, and `exec()` with no targets always gives
a dict. A target may name a measure observation function, such as `q.exec("Minutes To First Glucose")`. The
compiler then builds a define of that name that applies the function to each member of the Measure Population
less the Measure Population Exclusions (`BUILD-CLIENT-OBSERVATION`). A ratio measure's observations observe its
Denominator and its Numerator instead. The Measure states which one in each observation's `cqfm-criteriaReference`,
and the client passes it on:

```python
from cql_databricks.result.insights import observed_populations

q = q.with_observations(observed_populations(measure))  # measure: the Measure resource, as a dict
q.exec("Denominator Observation")
```

When context and data model are unset, the compiler applies `LANG-CONTEXT-DEFAULT`. The emitted SQL is internal.

`exec()` runs the compiled statements only on a session with ANSI mode on (`EMIT-SQL-ANSI-MODE`). It reads
`spark.sql.ansi.enabled` before the first statement and refuses with an error that names the setting when it is not
`true`. Without ANSI mode Spark turns an integer overflow or a failed cast into a wrong value with no error. Spark 4 and
Databricks turn ANSI mode on by default. A pipeline's recipes run on the pipeline's own session, which the client does
not check.

The session picks how the compiler stores each barrier (`DATA-MATERIALIZE-STORAGE`, [data-format.md](data-format.md)
section 6.0). The client carries both settings in the request's overrides. Unset, the compiler stores temporary
tables.

| Builder | Conf | Env | Override |
|---|---|---|---|
| `materialize_as("table")` | `spark.cqldatabricks.materializeAs` | `CQL_DATABRICKS_MATERIALIZE_AS` | `materialize.as` |
| `materialize_schema("barriers")` | `spark.cqldatabricks.materializeSchema` | `CQL_DATABRICKS_MATERIALIZE_SCHEMA` | `materialize.schema` |

The session sets the evaluation offset the same way (`LANG-EVALUATION-OFFSET`). Unset, the compiler uses `+00:00`.

| Builder | Conf | Env | Override |
|---|---|---|---|
| `evaluation_offset("+05:30")` | `spark.cqldatabricks.evaluationOffset` | `CQL_DATABRICKS_EVALUATION_OFFSET` | `evaluation.offset` |

The session picks the SQL lowering the same way (`EMIT-SQL-LOWERING-KEY`). Unset, the compiler uses `relational`. The
compiler refuses any value but `arrays` or `relational`, and the run fails with its message.

| Builder | Conf | Env | Override |
|---|---|---|---|
| `lowering("relational")` | `spark.cqldatabricks.lowering` | `CQL_DATABRICKS_LOWERING` | `lowering` |

`run_inline` and `prepare_calculation` take the same setting as their `lowering=` argument, or read the environment
variable.

A `table` barrier's object is `<schema>.<object>`, and `exec` quotes each part of it. OSS Spark has no temporary
tables, so a local run uses `table`.

## 7. Library sources — `BUILD-LIBRARY-PROVIDER`

Three seams in the client:

| Seam | Answers | Built in |
|---|---|---|
| `CompileProvider` | How the request travels | `RemoteProvider` (HTTP) |
| `CredentialProvider` | How it authenticates | `NoAuth`, `StaticBearer`, `OAuth2TokenExchange` |
| `LibraryProvider` | Where CQL comes from | `FileLibraryProvider` |

Library resolution is in the client because the service only links what it's given.

```python
from cql_databricks.compiler import CqlClient
client = (CqlClient.builder()
          .endpoint("http://localhost:8080")
          .library_path("/Volumes/main/measures/my-measures", "./local-overrides")
          .spark(spark).build())
q = client.cql(library="MyMeasure")   # closure resolved
```

- Layouts, all scanned by default, in this order: `flat` (`*.cql`, `*.elm.json`), `ig` (`input/cql/**`),
  `fhir-library` (`Library-*.json`), `nested` (`*/*.cql`), then `tree` (every `.cql` and `.elm.json` at any
  depth). A file is indexed once, at the first layout that matches it, so a shallower copy wins. `**` never
  enters a directory whose name starts with `.`. Pick with `library_layout(...)`.
- Earlier roots win. An `include` resolves against the including library's own directory first. An exact
  `<Name>-<version>` match wins; otherwise any `<Name>`.
- A custom provider implements `resolve(ref)`. Pass it with `library_provider(...)`, or register it under
  the `cql_databricks.libraries` entry-point group and pick it with `library_provider_kind("name")`.
