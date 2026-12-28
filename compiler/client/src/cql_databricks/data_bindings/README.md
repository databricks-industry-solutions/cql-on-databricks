# Data Bindings

Data Bindings reads an environment's knowledge (libraries and measures, with their includes) and its value sets, and imports measures into a folder of the caller's own. It is the `cql_databricks.data_bindings` package inside the `cql-databricks` client. It has no store and no App. An environment's schemas are the record.

## Modules

| Module | What it does |
|---|---|
| `tags.py` | `TaggedSchema`: one content schema's kind, environment name, catalog and schema. Nothing is found by tag |
| `layout.py` | The knowledge and terminology layouts, and the check that a schema meets one |
| `corpus.py` | Loads the libraries and measures from knowledge schemas, and resolves include closures |
| `resolver.py` | `ContentResolver`: one environment's knowledge, loaded once for a long-running caller |
| `cql.py` | Reads a library's header, includes, value sets, retrieves, model and definition count from CQL text |
| `measure_facts.py` | Reads a measure's card facts from its FHIR `Measure`: scoring, improvement, subject, population basis, strata |
| `runner.py` | The SQL runner every read goes through: `spark_runner` and `warehouse_session` |
| `measure_import/` | `import_measures`, which writes measures, libraries and value sets as files into a folder of the caller's own, and `check_import`, its check |

## Environment Layout

An environment's knowledge is its tables `library` and `measure`, each with `url`, `version` and `resource`, found by their role tag (`CLIENT-ENVIRONMENT`, `DATA-ENVIRONMENT-LAYOUT`). Its value sets are its table `valueset(valueset_id, system, code, version)`. Value sets arrive already expanded, and nothing here computes an expansion. Tables may have more columns than these.

Nothing here searches for a schema or reads a tag. `ContentResolver` takes where `EnvironmentResolver` found the `library` and `measure` tables, which may sit in different schemas, and reads them. It does not check the layout at run time. A missing view fails the read that needs it, and the warehouse's error names it (`BIND-PUBLISHED-VIEW`). `load_corpus` checks the layout when asked (`check=True`, the default).

## Reading Knowledge

`ContentResolver.corpus()` loads the environment's knowledge on first use and keeps it until `reload()`. Loading takes seconds. `Corpus.resolve_closure()` resolves a library's `include`s, by name and version, into one closure that the compiler compiles in one request.

`Corpus.discover()` lists every library in the corpus, without its CQL (`PERF-DISCOVER-LIGHTWEIGHT`). A measure's record also has `measure`: the scoring, improvement notation, subject, population basis and stratifier count its FHIR `Measure` declares, the libraries it reads, and the definitions in its own CQL (`BIND-DISCOVER-MEASURE-FACTS`). A fact the `Measure` does not declare is null. The load reads each `Measure` as JSON with its library link, so the facts cost no query of their own.

Every read goes through a SQL runner, so a notebook (`spark_runner`) and a SQL warehouse (`warehouse_session`) use the same code. Every statement sent to a SQL warehouse goes through `warehouse_session` (`RUN-CLIENT-WAREHOUSE-CONNECTOR`).

## Importing Measures

`cql_databricks.data_bindings.measure_import.import_measures` (`CONTENT-IMPORT-MEASURES`) writes measures, libraries and value sets as files into a `/Volumes` or `/Workspace` folder of the caller's own, laid out as the folder resolvers read it. It never writes an environment's `knowledge` (`DEC-NO-CONTENT-PUBLISHING`). The `import-quality-measures` skill covers the import itself.

The import reads FHIR `Measure`, `Library`, and `ValueSet` resources, or Bundles of them, and writes `libraries/<Name>.cql`, `resources/library-<Name>-<version>.json`, `resources/measure-<Name>-<version>.json`, and `valuesets/<name>[-<version>].json` (one FHIR `ValueSet` per value set and version). It fetches nothing. It checks the whole import before it writes and reports every problem at once, such as a Measure naming a Library that is in neither the import nor the folder, a value set with no codes, a ValueSet that needs expanding, or a library file holding another version. A dry run checks and writes nothing. A file it writes replaces the file of the same library or value set and version, unless `replace=False` is passed, and then the import refuses every file the folder already holds. A value set the evaluation reads from elsewhere, such as the environment's terminology, needs no codes in the import.

Only the deploy writes knowledge tables (`scripts/deploy/shipped_sources/src/shipped_sources/knowledge_tables.py`). It loads `examples/` into the default environment's `knowledge` tables after the same `check_import` check, and it loads each table this way:

| Table | Load |
|---|---|
| `measure`, `library` | MERGE on `(url, version)` |
| `valueset` | Each value set's earlier codes deleted, then its new codes appended |

`measure` and `library` hold each resource as a `VARIANT` column, `resource`, beside `url` and `version`.

## Tests

```bash
.venv/bin/python -m pytest -q compiler/client/tests/data_bindings
```

`scripts/test.sh` runs them.
