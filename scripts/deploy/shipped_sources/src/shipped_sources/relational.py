"""DEPLOY-RELATIONAL-ENVIRONMENT — the relational environment: the default environment's FHIR data stored as a fully
modeled relational model, and given back to the engine as views that rebuild the data contract (`BIND-CONTRACT`).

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
the deploy checks. The generated files are in ``relational/`` beside this module, and are not edited by hand:

- ``model.json``: each table, its kind (``resource``, ``child`` or ``shared``), its key columns, the struct paths
  whose entries are its rows, and each column's type and the struct paths it stores;
- ``build.json``: for each table, the queries that fill it from the data tables, the data schema written ``${data}``;
- ``views/<Type>.sql``: the query that rebuilds a type's ``(patient_id, resource)`` rows, the tables schema written
  ``${tables}``.

The environment's schemas are those of ``environment.SCHEMAS`` after :data:`RELATIONAL_PREFIX`, and one more, the
tables schema, which no environment tag names: the engine reads only the views.
"""
from __future__ import annotations

import json
import logging
from collections.abc import Callable
from functools import cache
from pathlib import Path

from .environment import DATA, change_log_all_statement, change_log_statement, data_table, quote, schema_name

log = logging.getLogger("shipped_sources.relational")

#: DEPLOY-RELATIONAL-ENVIRONMENT — what the relational environment's schemas start with, after the deploy's prefix.
RELATIONAL_PREFIX = "relational_"

#: The schema of the model's tables, before the prefix.
TABLES = "tables"

#: The types of the key columns of a child or shared table.
KEY_TYPES = {"resource_type": "STRING", "resource_id": "STRING", "path": "STRING", "element_key": "STRING",
             "parent_key": "STRING", "position": "INT"}

_DIR = Path(__file__).parent / "relational"
_DATA, _TABLES = "${data}", "${tables}"


class RoundTripError(RuntimeError):
    """A rebuilt view differs from the data table it came from, so the model lost or changed something."""


@cache
def model() -> dict[str, dict]:
    """``model.json``: table name -> ``kind``, ``keys``, ``paths`` and ``columns`` (name -> ``type``, ``from``)."""
    return json.loads((_DIR / "model.json").read_text())


@cache
def build_queries() -> dict[str, list[str]]:
    """``build.json``: table name -> the queries that fill it, the data schema written ``${data}``."""
    return json.loads((_DIR / "build.json").read_text())


def view_types() -> list[str]:
    """The FHIR types the environment has a view of: one ``views/<Type>.sql`` each."""
    return sorted(p.stem for p in (_DIR / "views").glob("*.sql"))


@cache
def view_query(fhir_type: str) -> str:
    """The query that rebuilds ``fhir_type``'s rows from the tables, the tables schema written ``${tables}``."""
    return (_DIR / "views" / f"{fhir_type}.sql").read_text().strip()


def relational_prefix(prefix: str = "") -> str:
    """DEPLOY-SANDBOX — the relational environment's schema prefix, after the deploy's own ``prefix``."""
    return prefix + RELATIONAL_PREFIX


def tables_schema(catalog: str, prefix: str = "") -> str:
    """The quoted schema of the model's tables, in the relational environment named after ``prefix``."""
    return quote(catalog, relational_prefix(prefix) + TABLES)


def _columns(table: str) -> list[tuple[str, str]]:
    spec = model()[table]
    return [(k, KEY_TYPES[k]) for k in spec["keys"]] + [(c, v["type"]) for c, v in spec["columns"].items()]


def table_statements(catalog: str, prefix: str = "") -> list[str]:
    """The statements that build every table of the model from the default environment's data tables (named after
    ``prefix``): each table replaced with its declared columns, then filled by one insert. Running them again
    gives the same tables."""
    data = quote(catalog, schema_name(DATA, prefix))
    tables = tables_schema(catalog, prefix)
    statements = []
    for table, queries in sorted(build_queries().items()):
        columns = _columns(table)
        name = f"{tables}.{quote(table)}"
        statements.append(f"CREATE OR REPLACE TABLE {name} ({', '.join(f'{quote(c)} {t}' for c, t in columns)})")
        union = " UNION ALL ".join(q.replace(_DATA, data) for q in queries)
        statements.append(f"INSERT INTO {name} ({', '.join(quote(c) for c, _ in columns)}) {union}")
    return statements


def view_name(catalog: str, fhir_type: str, prefix: str = "") -> str:
    """BIND-PUBLISHED-VIEW — ``fhir_type``'s view in the relational environment's data schema, named as the default
    environment names its table."""
    return data_table(catalog, fhir_type, relational_prefix(prefix))


def view_statements(catalog: str, prefix: str = "") -> list[str]:
    """BIND-CONTRACT — one view per type, rebuilding its ``(patient_id, resource)`` rows from the tables."""
    tables = tables_schema(catalog, prefix)
    return [f"CREATE OR REPLACE VIEW {view_name(catalog, t, prefix)} AS {view_query(t).replace(_TABLES, tables)}"
            for t in view_types()]


def round_trip_query(catalog: str, fhir_type: str, prefix: str = "") -> str:
    """The query that counts the rows only the view holds, the rows only the data table holds, and the data table's
    rows. ``EXCEPT ALL`` keeps duplicates, so a row the view repeats or drops is counted too."""
    view, table = view_name(catalog, fhir_type, prefix), data_table(catalog, fhir_type, prefix)
    cols = "`patient_id`, `resource`"
    return (f"SELECT (SELECT count(*) FROM (SELECT {cols} FROM {view} EXCEPT ALL SELECT {cols} FROM {table})) "
            f"AS only_view, (SELECT count(*) FROM (SELECT {cols} FROM {table} EXCEPT ALL SELECT {cols} FROM {view})) "
            f"AS only_table, (SELECT count(*) FROM {table}) AS table_rows")


def check_round_trip(spark, catalog: str, prefix: str = "") -> dict[str, int]:
    """DEPLOY-RELATIONAL-ENVIRONMENT — fail unless every view has exactly the columns, types and rows of its data
    table. Returns each type's row count."""
    counts, problems = {}, []
    for fhir_type in view_types():
        view, table = view_name(catalog, fhir_type, prefix), data_table(catalog, fhir_type, prefix)
        shapes = [{f.name: f.dataType.simpleString() for f in spark.table(n).schema.fields} for n in (view, table)]
        if shapes[0] != shapes[1]:
            problems.append(f"{fhir_type}: the view's columns or types differ from {table}'s")
            continue
        row = spark.sql(round_trip_query(catalog, fhir_type, prefix)).collect()[0]
        if row["only_view"] or row["only_table"]:
            problems.append(f"{fhir_type}: {row['only_view']} rows only in the view, {row['only_table']} only in "
                            f"{table}")
        counts[fhir_type] = int(row["table_rows"])
    if problems:
        raise RoundTripError("the relational model does not give back the data it was built from: "
                             + "; ".join(problems))
    return counts


def load(spark, *, catalog: str, prefix: str, knowledge: Callable[[str], dict[str, int]]) -> dict[str, int]:
    """DEPLOY-RELATIONAL-ENVIRONMENT — write the relational environment from the default environment named after
    ``prefix``: the tables, the views, the round-trip check, the change log, then ``knowledge`` (the example measures'
    import, given the environment's prefix). Returns the counts: each type's rows and each knowledge table's."""
    for statement in table_statements(catalog, prefix) + view_statements(catalog, prefix):
        spark.sql(statement)
    counts = check_round_trip(spark, catalog, prefix)
    log.info("rebuilt %d types from %d tables, every row the same", len(counts), len(build_queries()))
    rel = relational_prefix(prefix)
    spark.sql(change_log_statement(catalog, rel))
    spark.sql(change_log_all_statement(catalog, rel))
    counts.update(knowledge(rel))
    return counts
