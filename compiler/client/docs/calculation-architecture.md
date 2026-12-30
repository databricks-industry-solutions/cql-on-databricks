# Durable Calculations

How `materialize()` decides what to compute and where results go (`RUN-CLIENT-DURABLE`). `exec()` reads kept results but writes none. `materialize()` writes each define to a Delta table you own.

## The Client

This section covers the parts of the client that every run uses, before the durable calculation itself. The Python client reaches the compiler through three seams (`BUILD-LIBRARY-PROVIDER`):

- **`CompileProvider`:** Sends each request to the compiler. `RemoteProvider` is the HTTP implementation.
- **`CredentialProvider`:** Supplies the bearer token for a request. The shipped implementations are `NoAuth`, `StaticBearer`, and `OAuth2TokenExchange`.
- **`LibraryProvider`:** Resolves library sources. `FileLibraryProvider` is the built-in one, over a search path. Library resolution lives in the client, because the service links only the libraries it is given.

### Library Locations and Layouts

A library's address is `(location, name, version)` (`RUN-ADDRESS-LOCATION`). The location is an environment's knowledge, written `store:<catalog>.<schema>`, which is the schema of its `library` table. It can also be a folder, written `folder:<path>`. With no location, the run uses its environment's knowledge. A store location reads the root from that environment and prefers its copy of each include. A folder location reads through a `LibraryFiles`, which is the local filesystem or the Workspace API as the signed-in user. It holds every CQL and ELM file under the folder at any depth, except in directories whose name starts with `.`. A shallower copy wins over a deeper one. An include resolves from the folder first, sibling-first, and then from the environment's knowledge. A calculation request records its location, so a reopen resolves from the same place.

A `FileLibraryProvider` scans each root of its search path for the layouts that the builder selects with `library_layout(...)`. Layouts are additive, so a provider scans the union of its selected layouts. By default it scans all five, in this order:

- **`flat`:** `*.cql` and `*.elm.json` at the root.
- **`ig`:** `input/cql/**` for a FHIR IG source tree.
- **`fhir-library`:** `Library-*.json` resources, in `input/resources/library/` or at the root.
- **`nested`:** `*/*.cql` and `*/*.elm.json`, one directory per measure.
- **`tree`:** every `.cql` and `.elm.json` at any depth.

A file is indexed once, at its first layout that matches it, and the index order is the precedence, so a shallower copy wins. Earlier roots win over later ones. An include resolves against the including library's own directory first. An exact `<Name>-<version>` match wins, and otherwise the first source named `<Name>` resolves. A custom provider implements `resolve(ref)`, and the builder takes it with `library_provider(...)`. It can also be registered under the `cql_databricks.libraries` entry-point group and selected by name with `library_provider_kind("name")`.

### The Interactive Client

`cql(source)` returns a lazy `CqlQuery` (`BUILD-CLIENT-QUERY`). The source is raw CQL, raw ELM, a resource path, or a bound `Library`. Nothing is compiled until a method needs the result. `elm()` returns the ELM. `describe()`, which `dag` aliases, returns the neutral DAG of defines and their dependencies, and a pipeline reads it to build its own graph. `populations()` lists the measure population defines. `exec("Numerator")` runs one target and returns its DataFrame, and `exec()` with no targets returns a dictionary of the populations. A single target is sent to the compiler as `target`. Any other `exec` sends the defines it evaluates as `targets`. With no targets, `exec()` runs the measure population defines (`BUILD-CLIENT-POPULATIONS`).

A target may name a measure observation function. A ratio measure picks the populations that its observations observe with `with_observations(observed_populations(measure))`. This is explained under [Scoring a Measure](#scoring-a-measure) (`BUILD-CLIENT-OBSERVATION`).

## Write and Reuse Results

In a notebook, the environment's draft schema is the usual place for your results. `environments.draft_store(env)` reuses your own results, then the official ones, and writes what it computes to your draft tables. The Explorer's runs use the same store.

```python
from cql_databricks.data_bindings import spark_runner
from cql_databricks.result import materialize
from cql_databricks.resolvers import EnvironmentResolver

environments = EnvironmentResolver(spark_runner(spark))
env = environments.default()
query = client.cql(library="HypertensionBPControl").with_measurement_period("2026-01-01", "2026-12-31")
results = materialize(query, "Initial Population", "Numerator", spark=spark,
                      results=environments.draft_store(env))
results.read("Initial Population").display()
```

Pick what a run reuses and keeps by layering the stores. `Overlay(first, then)` asks `then` only for what `first` did not find, and it writes through `first` when `first` is a store (`CLIENT-RESOLVER-OVERLAY`):

| Reuse | Keeps what is computed | Store or resolver |
|---|---|---|
| Your own, then official | your draft tables | `environments.draft_store(env)` |
| Official only, read only | nothing: `resolve_results()`, inline runs | `SchemaResultResolver(env.official, spark=spark, reuse=OFFICIAL)` |
| This session, then official | the session's temporary tables | `Overlay(SessionResultStore(spark=spark), SchemaResultResolver(env.official, spark=spark, reuse=OFFICIAL))` |
| A schema of your own | your tables in that schema | `SchemaResultStore(("my_catalog", "my_results"), spark=spark)` |

- **Official results:** `results=` is official by construction: whoever the implementer grants write access decides what is there. Publishers write with `environments.official_store(env)`, which takes only a library from the environment's own knowledge over its own data and terminology. CQL text, a folder library, a volume, a DataFrame or a custom resolver is refused before it computes (`RUN-CLIENT-DRAFT-RESULTS`).
- **Session results:** `SessionResultStore(spark=spark)` keeps results as temporary tables for one session (`CLIENT-SESSION-RESULTS`). Nothing outside the session sees them, and they go when it ends.
- **Rebuilding:** Pass `mode="recompute"` to rebuild instead of reuse, or `computed_since=` to pass over older results.
- **Warehouses:** Pass `run=` with a SQL warehouse runner instead of `spark=` to run on a warehouse.
- **Later Sessions:** `resolve_results(query, ..., results=resolver)` reads results back without computing, and `store.search()` lists a store's results.

## What Runs

The client compiles the query. The compiler returns one definition per define, and per materialized retrieve, each with its fingerprint and whether it may be reused. The client runs only the closure of the defines you ask for. Each define starts as soon as the defines it reads are done, up to 4 at once by default (`parallelism=`), so a long define holds up only the defines that read it (`RUN-CLIENT-PARALLEL-DEFINES`). On a SQL warehouse they run side by side in your one session. On Spark, they run one at a time. The first failed write cancels every statement still running, starts nothing more, and is never recorded as complete. The run's one thread submits every define that is ready, and then polls the running ones in turn on the session's connection. The warehouse holds a status request until the statement's state changes or about 5 seconds pass, so a poll is also the wait. A finish can be noticed up to about 5 seconds late while a longer statement is being polled. The run reports the warehouse's own error for a failed statement (`RUN-CLIENT-PARALLEL-DEFINES`).

On a SQL warehouse, hold one `warehouse_session(...)` the way you hold a Spark session, pass it as `run=`, and close it when you finish (`RUN-CLIENT-SESSION-REUSE`). The session's statements share one connection, and the background tag writes use side connections. An App holds one session per signed-in user for its process (`cql_databricks_common.warehouse`), and its reads that are not part of a run (a figure, the environment lookup, a reopen) use the session's side connections, so a page's reads run beside each other and beside a run. A session borrows at most 4 side connections at once, and a read waits for one when all 4 are out. A read whose statements need no answer from each other passes them to `together`, which submits up to 4 at a time on one side connection and waits for each in turn, so the read takes about as long as its slowest statement. A side connection whose statement failed is closed, not reused. A second concurrent run by the same user shares the held session with the first. A held connection idle over 60 seconds is checked with `SELECT 1` before its next statement, and it is replaced if its session ended. No statement is retried (`RUN-CLIENT-SESSION-REUSE`).

Every statement sent to a SQL warehouse goes through that session. Nothing calls the Statement Execution API (`RUN-CLIENT-WAREHOUSE-CONNECTOR`). Rows come back typed, as Spark's do, except that ARRAY, STRUCT, and MAP values come back as JSON text. Cloud fetch is off, so rows read the same with or without `pyarrow`. A statement still running after 30 minutes fails, and every failure raises `ResolverError` with the statement's text. The observer receives every statement the warehouse accepted, failed or not (`RUN-CLIENT-WAREHOUSE-CONNECTOR`).

`exec()` runs the compiled statements only on a session with ANSI mode on (`EMIT-SQL-ANSI-MODE`). It reads `spark.sql.ansi.enabled` before the first statement and refuses, naming the setting, when it isn't `true`. Without ANSI mode, Spark turns an integer overflow or a failed cast into a wrong value with no error. Spark 4 and Databricks turn ANSI mode on by default. A pipeline's recipes run on the pipeline's own session, which the client does not check.

## Fingerprints and Reuse

The compiler computes each definition's fingerprint, a SHA-256 over (`RUN-CLIENT-RESULT-IDENTITY`):

- An identity format version.
- The define's emitted SQL.
- The values of the parameters it uses.
- The fingerprints of the defines it reads.
- The identities of the data and terminology resolvers bound.

The client then folds in a digest of the codes of each value set the define uses, read in one query (`CLIENT-RESOLVER-IDENTITY`). The digest covers the sorted `(system, code)` rows of the one version that the run reads, so a value set edited in place gets a new fingerprint (`LANG-VALUESET-VERSION`). Nothing else is part of it: not the destination, your identity, the compiler version, the library and define names, or a population label (`DEC-RESULT-IDENTITY`). A durable compile that retrieves data must bind a reusable data resolver. A non-deterministic define is never reused (`RUN-CLIENT-RESULT-IDENTITY`).

In `skip_if_computed` mode, the default, a completed result whose `cql_fingerprint` tag matches the whole fingerprint is reused. A table with the name and another fingerprint fails loud. The results it read are not checked, because freshness belongs to the data source. A non-deterministic define, and every define that reads one, is never reused. `recompute` mode always computes. `computed_since` sets a cutoff: a result completed before it is passed over.

The client doesn't watch your source data. Refresh when your data or value sets change (`RUN-CLIENT-REFRESH`).

## Builder Settings

The session picks how the compiler stores each barrier and its evaluation offset. The client sends each setting as a request override. Each one has a builder method, a Spark conf, an environment variable and an override name, and an unset setting takes the compiler's default.

| Builder | Conf | Environment variable | Override | Unset |
|---|---|---|---|---|
| `materialize_as("table")` | `spark.cqldatabricks.materializeAs` | `CQL_DATABRICKS_MATERIALIZE_AS` | `materialize.as` | `temp_table`, which the compiler stores as temporary tables (`DATA-MATERIALIZE-STORAGE`) |
| `materialize_schema("barriers")` | `spark.cqldatabricks.materializeSchema` | `CQL_DATABRICKS_MATERIALIZE_SCHEMA` | `materialize.schema` | Needed by `table`. The schema or `catalog.schema` must exist. A `table` barrier is dropped and created again at each run |
| `evaluation_offset("+05:30")` | `spark.cqldatabricks.evaluationOffset` | `CQL_DATABRICKS_EVALUATION_OFFSET` | `evaluation.offset` | `+00:00` (`LANG-EVALUATION-OFFSET`). The compiler refuses any form but `+hh:mm` or `-hh:mm` |

A `table` barrier's object is `<schema>.<object>`, and `exec` quotes each part. OSS Spark has no temporary tables, so a local run uses `table`. The session holds the endpoint, the auth, the resolvers, the context, and the data model, and it resolves the barrier storage settings through the precedence of `BUILD-RESOLVE` (`BUILD-CLIENT-SESSION`).

## Where Results Are Found and Written

Every result is found, and written, through the result resolver or store you pass (`CLIENT-RESULT-RESOLVER`). The shipped ones read one schema each, in one statement:

| Resolver | Reuses | Writes |
|---|---|---|
| `SchemaResultResolver(schema)` | your own: tables named with your digest that you own | nothing |
| `SchemaResultResolver(schema, reuse="official")` | anyone's, the latest first | nothing |
| `SchemaResultStore(schema)` | your own | your own, as you |
| `SessionResultStore()` | this session's | this session's, as temporary tables (`CLIENT-SESSION-RESULTS`) |

An environment's results are two layers (`RUN-CLIENT-RESULT-OWNERSHIP`):

1. **Your own**, in the environment's `draft_results` or the schema a store writes.
2. **The official ones**, in the environment's `results`, from anyone. The implementer decides who may write that schema. Whoever writes it must read the data unfiltered, since a result computed through a row filter or a column mask is a partial result that every reader reuses. The client does not check for this (`RUN-CLIENT-PUBLISHED`).

What isn't found is computed and written to the store's schema, as you. `resolve_results()` and inline runs read through a resolver and never compute on a miss.

| Store | Destination | Who uses it |
|---|---|---|
| `EnvironmentResolver.draft_store(env)` | the environment's `draft_results`, shared, with each user's tables their own | the Explorer |
| `EnvironmentResolver.official_store(env)` | the environment's `results`, only for the environment's own content | the implementer's publishing Jobs |
| `Overlay(SchemaResultStore((catalog, schema)), ...)` | a schema of your own | notebooks and Jobs |
| `Overlay(SessionResultStore(), ...)` | the session's temporary tables, gone when it ends | notebooks and Jobs |

- **Draft Limits:** Retention keeps the draft schema under its limit of 10,000 tables. A create refused because the schema is full fails and says to shorten retention or run the cleanup.
- **Draft Privacy:** A `BROWSE` grant on the draft schema shows table names, never rows.
- **Selection Address:** A selection's address includes the schema its result resolver is addressed by, and it reopens only through a resolver with that destination.
- **Not Kept:** Results from DataFrames, `%%cql` cells, and CQL with no `library` header are never kept.
- **Your Own Tables:** Result table names include a fingerprint, so they change when the inputs change. To build reports or dashboards on results, make your own tables from them.

## Tables and Tags

A result table is named `<library>_<define>_<16 hex digits of the fingerprint>_<8 hex digits of the writer's digest>` (`RUN-CLIENT-TABLE-NAMES`), so two identities computing one calculation write two tables.

Each table has four Unity Catalog tags, never CQL, parameters or patient values: `cql_result_format`, `cql_result_state`, `cql_computed_at` and `cql_fingerprint`. A table is marked complete only after its write succeeds, and marked pending before it is replaced (`RUN-CLIENT-CATALOG-CHECKPOINTS`).

Two runs of yours computing one result write the same table. Each looks the result up again just before it writes, and again if its write fails, and reuses it if the other run finished it. There is no distributed lock.

## Environments and Resolvers

A run is in exactly one environment, which is the set of Unity Catalog objects that three tags make members (`CLIENT-ENVIRONMENT`):

- **`cql_databricks_environment = <name>`:** Goes on a catalog or a schema, and everything under it inherits the name. A different name lower down is a conflict, so an object belongs to at most one environment.
- **`cql_databricks_role`:** Is `data`, `knowledge`, `draft`, or `official`. It goes on a schema or a table, and the nearest tag wins. `draft` and `official` go on a schema only, and a table inside such a schema cannot change its role. An object with no role is not a member, so a table that a user creates in a draft schema is a result.
- **`cql_databricks_environment_default = true`:** Goes on a catalog or a schema that has or inherits the name, and makes that environment the default.

An environment holds one data table or view for each FHIR type, named for the type in lower case, such as `condition`. Its `change_log` is optional. Its three knowledge tables are `library`, `measure`, and `valueset` (`DATA-ENVIRONMENT-LAYOUT`). An environment that breaks a rule fails when a run resolves it, naming each rule, and the other environments still resolve. The rules are a missing data table, a missing knowledge table, no draft or no official schema, more than one draft or official schema, one data or knowledge table found twice, a `draft` or `official` tag on a table, a name or default tag on a table, and a role that is not one of the four. There is no version tag. Binding checks each table's shape, and no result identity includes a version tag.

The client finds environments with one statement, as the caller, over `system.information_schema.catalog_tags`, `schema_tags`, and `table_tags`, and over the tables of each schema whose role is `data` or `knowledge`. So only what the caller can see is found, and there is no catalog scope. A client given nothing runs in the default environment. A notebook or a Job can name one with `connect(environment=)`, or pass its resolvers. A shared deploy makes the role and default keys governed tags. The name is free-form, so its key is a plain tag (`DEPLOY-ENVIRONMENT-TAG-POLICIES`). The client checks once per process, as the caller, and warns (`UngovernedEnvironmentWarning`) about each role or default key that is not governed, or that it could not read. A shared deploy's Apps refuse every lookup while one of those keys is known not to be governed, and they name it. A sandbox's Apps, notebooks, and Jobs only warn (`DEPLOY-SANDBOX`).

`EnvironmentResolver` finds environments, lists them with the rules that each breaks, and returns the default or one named environment. For an environment, it returns one resolver per role, and `resolvers(env, results)` returns a run's `Resolvers` (`CLIENT-ENVIRONMENT-RESOLVER`, `BIND-PUBLISHED-VIEW`). Its result stores are overlays over the official results:

- **`results(env)`:** Puts the caller's own results in the draft schema first, and writes nothing.
- **`draft_store(env)`:** Puts a store over the draft schema first, which writes the caller's own results there.
- **`official_store(env)`:** Puts a store over the official schema first. It takes only the environment's own content (`RUN-CLIENT-DRAFT-RESULTS`).
- **`reader(env, destination)`:** Reopens a result-set address written to the draft or the official schema, and fails for any other schema, naming it.

Two visible defaults fail, naming both environments. No visible default fails, naming the tag. A name that is not found fails, naming the names that are found. The Explorer, the agent, and Genie's MCP tools resolve through `EnvironmentResolver` on a SQL warehouse, as the user.

An App keeps the environments that each signed-in user can see for the life of its process, in one `EnvironmentCache` (`CLIENT-ENVIRONMENT-CACHE`). The cache is shared by the Explorer's picker, runs, knowledge reads, and Publish, and by the agent's tools. A list is kept under the email that the Apps platform forwards, which is also the key of the user's warehouse session, and it is never handed to another user. The cache holds environments, never a runner. A list is found again when it is older than 300 seconds, when the user reloads the picker or the knowledge, and once when a name, or a single default, is not in it, before that lookup fails. A page's reads arrive together, so a call that arrives while the user's list is being found waits for that one lookup, and shares its error if it fails. A newly tagged environment is found at once, and an object retagged while its old environment still exists is seen within 300 seconds. In a shared deploy, the cache refuses a list while the role or default key is not governed. A restart or another replica finds the lists again. A notebook or Job keeps its client's environments for the client's life and has no cache.

Discovery overlaps its lookups. `connect()` resolves the compiler App's endpoint while, unless every role has a resolver, the environments are read on the session in the background. A run waits for the environments when it first needs one. A failed discovery raises there, as the caller, and never at `connect()`. The governance check runs beside the environment query, and its warning is given on the thread that takes the list (`CLIENT-DISCOVERY-PARALLEL`).

### Resolvers

Every dependency of a run reaches it through a resolver, with one interface per role (`CLIENT-RESOLVERS`). A run takes its `Resolvers`, which hold its data, its terminology, its result resolver or none, and the name of the environment they came from. That name is a label that the run records and never reads back as an address. `prepare_calculation`, `run_inline`, and `open_selection` take a `Resolvers`. `materialize` and `resolve_results` take the result store or resolver. No run function takes an environment. The interfaces live in the client core, which imports no platform SDK. A custom resolver runs where its code runs, in notebooks and Jobs, while the Apps use `EnvironmentResolver`.

Reading and writing are separate interfaces. Only a `ResultStore` writes, so writing through a read-only resolver is a type error. `materialize` refuses a result resolver that is not a store before anything runs, and no resolver writes data, terminology, or knowledge (`CLIENT-RESOLVER-READ-WRITE`, `DEC-NO-CONTENT-PUBLISHING`).

- **Data:** `DataResolver` has `identity()` (`CLIENT-RESOLVER-IDENTITY`), `reusable` (false for a development resolver), and either `rule()`, the schema that serves every type, or `types()` with `retrieve(request)`, a relation for one call site. It also has `change_log()`, which is a relation or none (`DATA-CHANGE-LOG-PERIODS`). A retrieved type outside `types()` fails before the run, naming the type and the resolver. The shipped resolvers are the environment's `data` schema by rule, a Delta table or view for each type, a volume folder of `<Type>.ndjson` files or FHIR Bundles, and a DataFrame for each type, which runs on Spark only and is not reusable. A workspace folder is never a data resolver (`CLIENT-DATA-RESOLVER`).
- **Terminology:** `TerminologyResolver` has `identity()`, either `rule()` (the relations that every value set is read from) or `expansions(site)` (the relations for one value-set reference), and `find_code(code, system)`, which returns the value sets that contain a code (`AGENT-VALUE-SET-LOOKUP`). Its relations hold `(valueset_id, version, system, code)` rows, and `version` is the ValueSet's own (`LANG-VALUESET-VERSION`). The shipped resolvers are the environment's `knowledge.valueset` by rule, FHIR `ValueSet` JSON in a volume (on both compute types) or a workspace folder (on Spark only), and a DataFrame of such rows for development. A value set that has only `compose` and no expansion fails, naming it (`CLIENT-TERMINOLOGY-RESOLVER`).
- **Knowledge:** `KnowledgeResolver` has `identity()`, `library(name, version, site)`, which returns the CQL and ELM of a library or none, given the include site that asks, `measure(url, version)`, which returns a Measure resource or none, and `libraries()`, which lists every library it holds. The shipped resolvers are the session's `%%cql` cells, a folder, and the environment's `library` and `measure` tables. The include closure is resolved in one place in the client core, so a resolver only answers lookups (`CLIENT-KNOWLEDGE-RESOLVER`, `KNOWLEDGE-RESOLVE-API`).
- **Result:** `ResultResolver` has `find(keys, computed_since)`, which returns the completed result of each `(library, define, fingerprint)` key that it may reuse, and leaves out a key with none. A result computed before `computed_since` is passed over in every layer. A resolver owns its whole lookup, so a run never composes result layers itself (`RUN-CLIENT-RESULT-OWNERSHIP`). `columns(tables)` gives each table its columns and their types. A `ResultStore` adds `admit(calculation)`, which refuses a calculation before anything computes, and `writes(keys)`. `writes` names each table in its destination, gives the statement that writes it, marks a table pending before it is replaced, and marks each result complete after its statement succeeds. The run decides when each statement runs. Its `search()` lists the completed results. The shipped stores are Delta, one schema each, and the session store described under [Reusing Results](#reusing-results). A result is never written to a folder. A table that the caller's name finds, and that another identity owns, fails, and so does a table that holds another fingerprint under a key's name (`CLIENT-RESULT-RESOLVER`).

## Reusing Results

`Overlay(dev, base)` composes two resolvers of one role. For each FHIR type, value set, library, or result key, the first layer that has it serves it, and `base` is asked only for the keys that `dev` did not find. When `dev` is a store, the overlay is a store that admits and writes as `dev` does, and `base` is only read. The overlay's `reusable` is false when any layer's is false, and its identity is its layers' identities in order (`CLIENT-RESOLVER-OVERLAY`). So `Overlay(SessionResultStore(run), official)` reuses the official results and keeps the rest for the session.

A kept result's fingerprint covers the identities of the data and terminology resolvers that its compile binds, by rule or per site. It also covers the shape of each type that the compile retrieves, and the codes of every value set that the compile or any define it reads uses (`CLIENT-RESOLVER-IDENTITY`). An identity depends on what a resolver reads, never on who reads it. An environment's rule has its schema, such as `<catalog>.data`, as its identity. Data enters only by identity, so data that changes in place is served as of now, and a result is as fresh as when it was computed (`DEC-RESULT-IDENTITY`). A run with any resolver whose `reusable` is false is never reused and never kept.

`SessionResultStore(run)` keeps results for the SQL session that `run` holds, whether a warehouse session or a Spark session. Each result is a temporary table, read as `system.session.<name>`. A temporary table has no tags and is not in `information_schema`, so the session keeps a record table named `__cqldatabricks_results`. The record holds each completed result's name, its fingerprint, the time its computation started as ISO text with its offset, and its columns. `find` and `columns` read the record. Every statement runs on the session that the store was given, never on a side connection, because no other session sees a temporary table. The record is made once per session (`CLIENT-SESSION-RESULTS`).

`cql(...).exec()` on Spark reads kept results in place of computing them when four things hold. The client has a result resolver, the CQL declares a library, the data resolver is reusable, and the query is not a recompute. Then `exec` compiles the durable plan and finds the kept result of each define that its targets need, in one lookup. It creates a temporary view for each define not found, which reads the found tables and its earlier views. Each `exec` has a view prefix of its own, so a frame from an earlier `exec` keeps reading what it read. Nothing is written, and each target that is read from a kept result is logged. `boundaries` is refused, since it chooses barriers in the compiled script, which this path does not run. Otherwise `exec` compiles through `/compile-sql`, as it would with no result resolver. That covers CQL with no library header, which includes the session library, a development resolver, and `recompute=True` (`CLIENT-QUERY-REUSE`).

## Inline Runs on a SQL Warehouse

`run_inline()` runs a CQL library on a SQL warehouse session and keeps nothing (`CLIENT-INLINE-WAREHOUSE`). It uses temporary views only, and they are dropped when the run closes.

```python
from cql_databricks.result import run_inline

with run_inline(content=content, run=session, compiler=compiler, resolvers=resolvers,
                cql=library_text, period=("2026-01-01", "2026-12-31")) as run:
    run.counts()               # distinct subjects per define, as written
    run.score("proportion")    # the measure's score
    run.reused                 # the defines read from kept results, and their tables
```

- **Reuse:** With a result resolver, a define already computed (yours, then the official one) is read from its table in place of computing it, and only the rest become views. Without one, nothing is reused.
- **Barriers:** `compiler` must store barriers as temporary tables (`materialize.as = temp_table`, the default). A barrier stored as a table is refused.
- **Views:** Each run has its own view prefix, so two runs on one session never replace each other's views.
- **Includes:** Includes resolve from `content`. A view reads the data as it is now, and nothing is written or tagged.

## Scoring a Measure

The score functions are in `cql_databricks.result.insights` (`RUN-CLIENT-MEASURE-SCORE`). `measure_score()` scores from each declared population's met-subject SQL. `InlineRun.score()` scores an inline run, and `selection_score()` scores saved results. Populations are counted as written. Only the score applies the HL7 CQF Measures cascade. A proportion's rate is the Numerator within the Denominator less its Exclusions, over the Denominator less its Exclusions and the Exceptions outside the Numerator (the HL7 CQF Measures specification, scoring section).

- **Scoring Type:** The scoring type is declared, never inferred. `parse_scoring(measure_resource)` reads `Measure.scoring`.
- **Continuous Variable:** `parse_observation(measure_resource)` reads the observation function and its `cqfm-aggregateMethod`. Run the function as a target (`exec("<function>")`, `BUILD-CLIENT-OBSERVATION`), then pass the observation to `InlineRun.score()`.
- **Ratio:** A ratio measure's observations observe its Denominator and Numerator. Pass `with_observations(observed_populations(measure_resource))` before `exec`, so each observation observes the population its `cqfm-criteriaReference` names.
- **Observations:** `exec("<function>")` runs an observation function as a define that the compiler builds, under the function's name. The define observes the population less its exclusions. A stated population and its exclusions come from `with_observations`, or from `observed_populations(measure)`, which reads the population named by a `cqfm-criteriaReference` and the group's matching exclusion population. Without a stated population, the observation covers the Measure Population less the Measure Population Exclusions. For an episode-based measure, the function takes one argument of the observed population's element type, and the define applies it to each member. The result is a list per patient with one value per member, duplicates kept. For a patient-based measure, the function takes no argument, and its define is the value for each patient. Any other function as a target is refused, and so is a stated population that the library does not declare (`BUILD-CLIENT-OBSERVATION`).
- **Cohort:** The score is the Initial Population.
- **Continuous Variable:** The score is the observation's values for the members of the Measure Population, less the Measure Population Exclusions, combined by the declared aggregate method: count, sum, average, median, minimum, or maximum. A null value is left out. The aggregate method is declared by the `cqfm-aggregateMethod` extension or by the caller (`RUN-CLIENT-MEASURE-SCORE`).
- **Unsupported:** Without an observation, the score is reported unsupported. `selection_score()` reports it unsupported too, because a saved selection holds no observation define.
- **Own Base:** The score has its own counted numerator and base, which need not match the population counts. A declared population or observation that has no result raises, rather than scoring as zero.

## Cleanup

Results stay until removed. `RUN-CLIENT-MAINTENANCE` describes the maintenance Job that expires `draft_results`.
