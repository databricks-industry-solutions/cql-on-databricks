# Compiler service

The compiler runs as an HTTP service, separate from any UI. It is stateless, holds no data, and compiles
but never runs SQL.

## Hosts

| Host | Code | Use |
|---|---|---|
| The Compiler Service App | `compiler/server` (`CompilerServiceApp`) | The deployed service on Databricks, with bearer-token auth (`SVC-DEPLOY-BUNDLE`, `SVC-API-HOST`) |
| The local compile host | `compiler/service` (`OssCompileHostMain`) | Local development and tests only. JDK `HttpServer`, no auth, binds to `127.0.0.1`. Has no terminology, so it rejects value-set membership |

Run the local host with `./gradlew :compiler:service:runCompileHost -Dcqldatabricks.hostPort=<port>`.

The App starts from `compiler/server/deploy/bootstrap.py`, which fetches the JRE and the public jars it
needs and starts the JVM. All three hosts call the same `CompileService`.

## Endpoints

Paths are lowercase kebab-case (`BUILD-URL-KEBAB`).

| Endpoint | Request | Response | Hosts |
|---|---|---|---|
| `POST /compile-sql` | `{elm or cql, deps?, target? or targets?, boundaries?, context?, overrides?, parameters?, data?, terminology?, …}` | `{statements: [{name, kind, sql}], target, defines}` (`EMIT-SQL-EXECUTE`) | all |
| `POST /compile-pipeline` | the same, plus `durable?` | `{compilerVersion, datasets: [...]}` ([pipeline-runtime.md](pipeline-runtime.md)) | all |
| `POST /describe` | `{elm or cql, deps?, context?, …}` | the `LibraryGraph`: defines, dependencies, boundaries, versions, every retrieved resource type (`EMIT-DESCRIBE-RETRIEVE-TYPES`), and the data the library reads (`EMIT-DESCRIBE-DATA-REQUIREMENTS`, below) | all |
| `GET /capabilities` | | the compiler version and protocol | all |
| `GET /health` | | `{status: "ok"}` | App and local |
| `POST /translate` | `{cql, includes?}` | `{elm, diagnostics, ok}` | App and local |
| `POST /resource-schema` | `{types: [...]}` or `{}` | per-type mount DDL and the same struct as Spark's JSON schema (`CLIENT-RESOURCE-SCHEMA`), or the list of modeled resource types (`SVC-RESOURCE-SCHEMA`) | App and UC |
| `POST /merge-cql` | `{fragments: [cql, ...]}`, header-less, in order | `{cql, defines}`: one library, the latest declaration of each name winning, and the defines of the last fragment (`SVC-NOTEBOOK-SESSION-SCOPE`) | all |

The caller resolves the CQL include closure and sends it in `deps` (`BUILD-COMPILE-LINK`). The service
links what it's given and does no library lookup. A missing dependency fails the compile.

A request key that is retired is refused with a 400 naming it: `sources`, `dataSource` and `libraries`
(`BIND-CALL-SITE`), and the override keys `lower.project_fuse` and `lower.retrieve_views`. An unknown
override key is ignored. A known override whose value does not parse is refused with a 400 naming the key
and the value (`SVC-PROTOCOL`, `CORE-NO-SILENT-MISLOWER`). The host's own settings fail the same way: a
`PORT` or `CQL_COMPILER_THREADS` that is not an integer stops the host at start.

`data` and `terminology` bind each retrieve and value-set call site ([data-binding.md](data-binding.md)). The
Python client builds the request in `CompileRequest.to_json` (`compiler/client/src/cql_databricks/compiler/providers.py`).

## Properties

- Stateless: no session, no workspace, no catalog query and no SQL execution. Schema comes from the static
  FHIR model (`SVC-STATELESS`).
- Deterministic: the same request gives the same output (`CORE-DETERMINISM`).
- Cached (`SVC-COMPILE-CACHE`): the App keeps an in-process LRU of successful compile responses, at most
  128 entries and 64 MiB. The key is the compiler version, the operation and the whole request body.
- Credentials: a Job calls the App with its own identity, through the token exchange, which retries
  `invalid_grant` (`SVC-EXCHANGE-RETRY`).

## Retrieves

Each retrieve reads `(__subject_id, __resource)` from the relation the request binds to its call site. The
request carries the call's `value_set`, `codes`, `date_property`, `date_low`, `date_high` and `parameters`
so a binding can narrow what it returns; the plan re-applies every filter. The compiler doesn't know where
data lives. The same compiled plan runs against the conformance corpus or
your own tables. See [data-binding.md](data-binding.md).

## Data requirements

`describe` returns `dataRequirements`, the data a library reads, per FHIR type (`EMIT-DESCRIBE-DATA-REQUIREMENTS`). A
caller can check that a source holds it before a run, as a ViewDefinition binding does (`BIND-VIEWDEF-CHECK`):

```json
"dataRequirements": {
  "Condition": {
    "whole": false,
    "paths": [
      {"path": "code.coding.system", "defines": ["Diabetes"], "positional": false, "precision": null,
       "whole": false, "tests": [{"valueSet": "http://example.org/fhir/ValueSet/diabetes"}], "other": false},
      {"path": "onsetDateTime", "defines": ["Diabetes"], "positional": false, "precision": "full", "whole": false,
       "tests": [], "other": true}
    ],
    "retrieves": [
      {"define": "Diabetes", "codePath": "code",
       "codeFilter": {"valueSet": "http://example.org/fhir/ValueSet/diabetes"}, "dateProperty": null}
    ]
  }
}
```

- `paths` lists every path read, at full depth, in FHIR's names. A path reads its parents, so a parent is listed
  only when it is read whole, and then `whole` is true.
- A terminology test (`in` a value set, `~` a code) of a CodeableConcept or a Coding reads its codings' `system` and
  `code`, and `tests` lists what it compares them with. `other` is true when the path is also read some other way.
  A cast of a choice reads the slots of its type. A choice read with no cast lists every slot.
  A FHIRHelpers conversion to a System quantity, ratio or interval reads its argument whole. FHIRHelpers
  `ToQuantity` reads the comparator, system and code too.
- A query over a list of elements reads the list, unless it only tests that some element exists. So does `First`,
  `Last` or an indexer.
- `positional` is true when a define reads the list on the path by position: an indexer, `First`, `Last`, `Take`,
  `Skip` or `Tail` on a list not sorted first.
- `precision` is set on a date or time path. It is `full` unless every comparison on the path names a precision,
  and then it is the finest one named.
- The type's `whole` is true when a whole resource reaches a function the analysis doesn't trace into, so every
  path is needed. A whole resource that flows anywhere else (a query's result, a define's value, `exists`, a
  union, an equality) needs only its `id`: resources compare by id, and every later read of it is a navigation
  the analysis follows.

Where the analysis can't tell, it reports the strictest need. A field the projection demands (`retrieveDemand`) that
no traced read covers is listed read whole, with no define.

## Clients

The Python client reaches the service through a `CompileProvider`. `RemoteProvider` is HTTP. The client
picks the endpoint from explicit arguments, Spark conf or environment, or discovers the App in a
notebook. See the [client README](../client/README.md).

A compile response doesn't depend on data, so the client can reuse it across runs.
