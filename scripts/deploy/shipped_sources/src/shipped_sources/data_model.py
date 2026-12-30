"""DEPLOY-DATA-MODEL — the default environment's data model: its FHIR data stored as normalized tables in the data
model schema, and given back to the engine as one materialized view per FHIR type in the data schema, which rebuilds
the data contract (`BIND-CONTRACT`). So one copy serves both: analytics reads the plain tables, and the engine reads
stored structs.

The model is generated from the ``resource`` struct of each bound type (``resource-schemas.json``,
``population.RESOURCE_TYPES``) by six rules:

- **TABLE:** one table per resource type, one row per resource.
- **COLUMN:** an element that is not a list is a column of the row it is in, named by its path in snake case.
- **LIST:** each entry of a list is a row of a child table, keyed by the resource, its element key (its path with
  every list position, ``component[2].code.coding[0]``), its parent's element key and its position.
- **SHARED:** a list of a datatype or a primitive goes to that datatype's one table, or the one ``primitive`` table,
  which adds the resource type and the path. Any other list gets a table of its own, ``<type>_<path>``.
- **PRESENT:** a complex element that is not a list has a boolean ``<path>_present`` column, because the engine
  counts an element holding only a field the struct leaves out (an extension, say) as present.
- **VALUE:** a value is stored as the struct holds it.

So every element of the struct has exactly one place in the model, and the views give back every row exactly, which
:func:`load` checks against the pre-shredded FHIR it stored. The tables are in a schema of their own, ``data_model``,
which carries no environment tag, so no environment reads a table as data: every relation in a data schema is read as
the FHIR type it is named for (`DATA-ENVIRONMENT-LAYOUT`), and the tables keep the model's own names (``patient``,
``coding``). The generated files are in ``data_model/`` beside this module, and are not edited by hand:

- ``model.json``: each table, its kind (``resource``, ``child`` or ``shared``), its key columns, the struct paths
  whose entries are its rows, and each column's type and the struct paths it stores;
- ``build.json``: for each table, the queries that fill it from the pre-shredded FHIR, one relation per type, written
  ``${data}.`<type>```;
- ``views/<Type>.sql``: the query that rebuilds a type's ``(patient_id, resource)`` rows from the tables, their schema
  written ``${tables}``.

The pre-shredded FHIR lives only in the deploy's session, as one temporary view per type over a local checkpoint of
its frame, so nothing stores the data twice.
"""
from __future__ import annotations

import json
import logging
from collections.abc import Callable, Iterable
from concurrent.futures import ThreadPoolExecutor
from functools import cache
from pathlib import Path

from .environment import DATA, change_log_all_statement, change_log_statement, data_table, quote, schema_name

log = logging.getLogger("shipped_sources.data_model")

#: The types of the key columns of a child or shared table.
KEY_TYPES = {"resource_type": "STRING", "resource_id": "STRING", "path": "STRING", "element_key": "STRING",
             "parent_key": "STRING", "position": "INT"}

#: DEPLOY-DATA-MODEL — the schema of the normalized tables, after the deploy's prefix.
MODEL_SCHEMA = "data_model"

#: How many statements :func:`load` runs at once. Each costs seconds of fixed overhead, whatever the data's size, so
#: they run side by side.
PARALLEL = 16

_DIR = Path(__file__).parent / "data_model"
_DATA, _TABLES = "${data}.`", "${tables}"


class RoundTripError(RuntimeError):
    """A rebuilt view differs from the pre-shredded FHIR it came from, so the model lost or changed something."""


@cache
def model() -> dict[str, dict]:
    """``model.json``: table name -> ``kind``, ``keys``, ``paths`` and ``columns`` (name -> ``type``, ``from``)."""
    return json.loads((_DIR / "model.json").read_text())


@cache
def build_queries() -> dict[str, list[str]]:
    """``build.json``: table name -> the queries that fill it, each type's pre-shredded relation written
    ``${data}.`<type>```."""
    return json.loads((_DIR / "build.json").read_text())


def view_types() -> list[str]:
    """The FHIR types the environment has a view of: one ``views/<Type>.sql`` each."""
    return sorted(p.stem for p in (_DIR / "views").glob("*.sql"))


@cache
def view_query(fhir_type: str) -> str:
    """The query that rebuilds ``fhir_type``'s rows from the tables, their schema written ``${tables}``."""
    return (_DIR / "views" / f"{fhir_type}.sql").read_text().strip()


def model_schema(catalog: str, prefix: str = "") -> str:
    """DEPLOY-DATA-MODEL — the normalized tables' schema, after the deploy's ``prefix`` (`DEPLOY-SANDBOX`)."""
    return quote(catalog, prefix + MODEL_SCHEMA)


def source_view(fhir_type: str) -> str:
    """The session's temporary view of ``fhir_type``'s pre-shredded FHIR, ``(patient_id, resource)``."""
    return quote(f"source_{fhir_type.lower()}")


def _columns(table: str) -> list[tuple[str, str]]:
    spec = model()[table]
    return [(k, KEY_TYPES[k]) for k in spec["keys"]] + [(c, v["type"]) for c, v in spec["columns"].items()]


def table_statements(catalog: str, prefix: str = "") -> list[str]:
    """The statements that build every table in the model schema, named after the deploy's ``prefix``
    (`DEPLOY-SANDBOX`), from the session's pre-shredded views: each table replaced whole by one ``CREATE TABLE AS``,
    each column cast to its declared type, since a replace by query takes no column list. Row tracking is on, so a
    materialized view over the tables can refresh incrementally. Running them again gives the same tables."""
    tables = model_schema(catalog, prefix)
    statements = []
    for table, queries in sorted(build_queries().items()):
        columns = ", ".join(f"CAST({quote(c)} AS {t}) AS {quote(c)}" for c, t in _columns(table))
        union = " UNION ALL ".join(q.replace(_DATA, "`source_") for q in queries)
        statements.append(f"CREATE OR REPLACE TABLE {tables}.{quote(table)} "
                          f"TBLPROPERTIES ('delta.enableRowTracking' = 'true') AS SELECT {columns} FROM ({union})")
    return statements


def view_statement(catalog: str, fhir_type: str, properties: dict[str, str], prefix: str = "") -> str:
    """BIND-PUBLISHED-VIEW, BIND-CONTRACT — ``fhir_type``'s materialized view in the data schema, named for the type
    in lower case, which rebuilds its ``(patient_id, resource)`` rows from the model schema's tables, with the data
    contract's ``properties`` (`DATA-CONTRACT`)."""
    kv = ", ".join(f"'{k}' = '{v}'" for k, v in properties.items())
    body = view_query(fhir_type).replace(_TABLES, model_schema(catalog, prefix))
    return f"CREATE OR REPLACE MATERIALIZED VIEW {data_table(catalog, fhir_type, prefix)} TBLPROPERTIES ({kv}) AS {body}"


def replaced_relations(spark, catalog: str, prefix: str = "") -> list[str]:
    """The statements that drop each relation in the data schema that a view takes the name of and that is not
    already a materialized view: the table an earlier release landed there, or a plain view. ``CREATE OR REPLACE
    MATERIALIZED VIEW`` replaces only a materialized view."""
    names = {t.lower() for t in view_types()}
    rows = spark.sql(f"SELECT table_name, table_type FROM {quote(catalog)}.information_schema.tables "
                     f"WHERE table_schema = '{schema_name(DATA, prefix)}'").collect()
    return [f"DROP {'VIEW' if r['table_type'] == 'VIEW' else 'TABLE'} {data_table(catalog, r['table_name'], prefix)}"
            for r in rows if r["table_name"] in names and r["table_type"] != "MATERIALIZED_VIEW"]


def round_trip_query(catalog: str, fhir_type: str, prefix: str = "") -> str:
    """The query that counts the rows only the view holds, the rows only the pre-shredded FHIR holds, and the
    pre-shredded rows. ``EXCEPT ALL`` keeps duplicates, so a row the view repeats or drops is counted too."""
    view, source = data_table(catalog, fhir_type, prefix), source_view(fhir_type)
    cols = "`patient_id`, `resource`"
    return (f"SELECT (SELECT count(*) FROM (SELECT {cols} FROM {view} EXCEPT ALL SELECT {cols} FROM {source})) "
            f"AS only_view, (SELECT count(*) FROM (SELECT {cols} FROM {source} EXCEPT ALL SELECT {cols} FROM {view})) "
            f"AS only_source, (SELECT count(*) FROM {source}) AS source_rows")


def round_trip_problem(spark, catalog: str, fhir_type: str, prefix: str = "") -> tuple[int, str | None]:
    """DEPLOY-DATA-MODEL — ``fhir_type``'s pre-shredded row count, and what is wrong with its view: ``None`` when the
    view has exactly the columns, types and rows of the pre-shredded FHIR."""
    view, source = data_table(catalog, fhir_type, prefix), source_view(fhir_type)
    shapes = [{f.name: f.dataType.simpleString() for f in spark.table(n).schema.fields} for n in (view, source)]
    row = spark.sql(round_trip_query(catalog, fhir_type, prefix)).collect()[0]
    if shapes[0] != shapes[1]:
        return int(row["source_rows"]), f"{fhir_type}: the view's columns or types differ from the pre-shredded FHIR's"
    if row["only_view"] or row["only_source"]:
        return int(row["source_rows"]), (f"{fhir_type}: {row['only_view']} rows only in the view, "
                                         f"{row['only_source']} only in the pre-shredded FHIR")
    return int(row["source_rows"]), None


def _each(run: Callable, items: Iterable) -> list:
    """``run`` on every item, :data:`PARALLEL` at a time; the first failure raises once every call has ended."""
    with ThreadPoolExecutor(PARALLEL) as pool:
        return list(pool.map(run, items))


def load(spark, *, catalog: str, frames: dict, properties: Callable[[str], dict[str, str]],
         prefix: str = "") -> dict[str, int]:
    """DEPLOY-DATA-MODEL — store ``frames`` (FHIR type -> its pre-shredded ``(patient_id, resource)`` frame, every
    bound type) as the environment named after the deploy's ``prefix``: the session's temporary views of the frames,
    the model schema's tables built from them, the data schema's materialized views over the tables, each with the
    data contract's ``properties(fhir_type)``, the check of every view against its frame, and the change log. Fails
    with :class:`RoundTripError` on any difference. Returns each type's rows."""
    # Each frame is parsed once and held by the session (a local checkpoint), not stored as a table: every table's
    # build reads it, and re-parsing the NDJSON for each one costs more than the build.
    for fhir_type, frame in frames.items():
        frame.localCheckpoint().createOrReplaceTempView(source_view(fhir_type).strip("`"))
    _each(spark.sql, table_statements(catalog, prefix))
    log.info("built %d tables in %s", len(build_queries()), model_schema(catalog, prefix))
    for statement in replaced_relations(spark, catalog, prefix):
        spark.sql(statement)
    _each(lambda t: spark.sql(view_statement(catalog, t, properties(t), prefix)), view_types())
    checked = dict(zip(view_types(), _each(lambda t: round_trip_problem(spark, catalog, t, prefix), view_types())))
    problems = [problem for _, problem in checked.values() if problem]
    if problems:
        raise RoundTripError("the data model does not give back the FHIR it was built from: " + "; ".join(problems))
    log.info("rebuilt %d types from %d tables, every row the same as the pre-shredded FHIR", len(checked),
             len(build_queries()))
    # DATA-CHANGE-LOG-PERIODS — a load rebuilds every table, so every open evaluation set changed: one row with an
    # empty map, after the views, so a refresh that reads it sees the new data.
    spark.sql(change_log_statement(catalog, prefix))
    spark.sql(change_log_all_statement(catalog, prefix))
    return {t: rows for t, (rows, _) in checked.items()}
