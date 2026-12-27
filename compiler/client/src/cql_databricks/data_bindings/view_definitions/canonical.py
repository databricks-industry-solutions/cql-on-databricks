"""DATA-CANONICAL-MODEL, DATA-CANONICAL-PROMOTE, DATA-CANONICAL-PROJECTION: a canonical model built from FHIR by
SQL on FHIR ViewDefinitions, one way.

A model is a folder holding ``model.json`` and the ViewDefinitions it names. ``model.json`` lists the tables:

- A resource table names a FHIR ``resource`` type and one ViewDefinition over it. It holds one row per resource,
  keyed by ``id``, and keeps the resource itself as ``resource``, so no column is the only copy of a fact
  (`DATA-CANONICAL-MODEL`). Its ViewDefinition has no ``where`` and no ``forEach``: the store drops no row and splits
  none.
- A child table names one or more ViewDefinitions with the same columns. Their rows are unioned: a list, one row per
  element (`DATA-CANONICAL-PROMOTE`).

A column's name is its ``canonical/column`` tag, else its own name. Several columns of one ViewDefinition may share a
name: the table holds the first non-empty of them, in the order they stand. That is how the forms of a choice become
one column. A column's ``ansi/type`` tag, the type tag the specification names, casts it to its analytic type.

Every table is replaced on each build, and every projection is a view (`DATA-CANONICAL-PROJECTION`): the FHIR view,
``patient_id`` and ``resource``, is the data contract (`BIND-CONTRACT`) as it is.
"""
from __future__ import annotations

import json
import logging
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path as FilePath

from cql_databricks.compiler.reshape import PATIENT_ID, RESOURCE, _ident, _literal, quote_name, table_name

from . import fhirpath as fp
from .forward import forward_sql
from .reader import Select, ViewDefinition, read_view_definition

log = logging.getLogger(__name__)

MODEL_FILE = "model.json"
#: DATA-CANONICAL-PROMOTE: the tag naming the table column a ViewDefinition column feeds.
CANONICAL_COLUMN = "canonical/column"
#: DATA-CANONICAL-PROMOTE: the SQL on FHIR tag for a column's type in an ANSI SQL database.
ANSI_TYPE = "ansi/type"
ANSI_TYPES = frozenset({"STRING", "BOOLEAN", "INT", "BIGINT", "DOUBLE", "DATE", "TIMESTAMP"})
DATA_SOURCE = "data_source"
#: Columns the builder writes itself.
RESERVED = frozenset({RESOURCE, DATA_SOURCE})


class CanonicalModelError(ValueError):
    """DATA-CANONICAL-MODEL: a model the builder refuses, naming the table or ViewDefinition and the problem."""


@dataclass(frozen=True)
class CanonicalColumn:
    """One table column: the ViewDefinition columns that feed it, first non-empty first, and its ``ansi/type``."""
    name: str
    sources: tuple[str, ...]
    type: str | None


@dataclass(frozen=True)
class CanonicalTable:
    """One table of the model. ``resource`` is the FHIR type of a resource table, None for a child table."""
    name: str
    resource: str | None
    views: tuple[ViewDefinition, ...]
    columns: tuple[CanonicalColumn, ...]

    @property
    def keeps_resource(self) -> bool:
        return self.resource is not None


@dataclass(frozen=True)
class CanonicalModel:
    """A canonical model: its tables, resource tables first, in ``model.json``'s order."""
    name: str
    tables: tuple[CanonicalTable, ...]

    def resource_tables(self) -> list[CanonicalTable]:
        return [t for t in self.tables if t.keeps_resource]

    def table(self, name: str) -> CanonicalTable:
        for t in self.tables:
            if t.name == name:
                return t
        raise KeyError(name)


def canonical_columns(view: ViewDefinition) -> tuple[CanonicalColumn, ...]:
    """DATA-CANONICAL-PROMOTE: the table columns ``view`` feeds, in the order each first stands."""
    by_name: dict[str, list] = {}
    for c in view.columns():
        by_name.setdefault(c.tag(CANONICAL_COLUMN) or c.name, []).append(c)
    out = []
    for name, cols in by_name.items():
        if name in RESERVED:
            raise CanonicalModelError(f"ViewDefinition {view.name!r}: the column {name!r} is the builder's own")
        types = {c.tag(ANSI_TYPE) for c in cols}
        if len(types) > 1:
            raise CanonicalModelError(f"ViewDefinition {view.name!r}: the columns that feed {name!r} have the types "
                                      f"{', '.join(sorted(str(t) for t in types))}; give them one {ANSI_TYPE}")
        typ = types.pop()
        if typ is not None and typ.upper() not in ANSI_TYPES:
            raise CanonicalModelError(f"ViewDefinition {view.name!r}: column {name!r} has {ANSI_TYPE} {typ!r}, not "
                                      f"one of {', '.join(sorted(ANSI_TYPES))}")
        out.append(CanonicalColumn(name, tuple(c.name for c in cols), typ.upper() if typ else None))
    return tuple(out)


def _splits(sel: Select) -> bool:
    return sel.for_each is not None or any(_splits(s) for s in sel.selects)


def _is_resource_key(view: ViewDefinition, column: str) -> bool:
    c = next((c for c in view.columns() if c.name == column), None)
    return c is not None and c.expr == fp.Path((fp.Call("getResourceKey"),))


def _table(raw, views: Mapping[str, ViewDefinition], where: str) -> CanonicalTable:
    name, resource, files = raw.get("name"), raw.get("resource"), raw.get("viewDefinitions")
    if not isinstance(name, str) or not name:
        raise CanonicalModelError(f"{where}: a table has a name")
    if not isinstance(files, list) or not files or not all(isinstance(f, str) for f in files):
        raise CanonicalModelError(f"{where}: table {name!r} names its ViewDefinitions")
    for f in files:
        if f not in views:
            raise CanonicalModelError(f"{where}: table {name!r} names {f!r}, which is not in the model's folder")
    vs = tuple(views[f] for f in files)
    columns = canonical_columns(vs[0])
    if resource is not None:
        if len(vs) != 1:
            raise CanonicalModelError(f"{where}: resource table {name!r} is made by one ViewDefinition, not {len(vs)}")
        v = vs[0]
        if v.resource != resource:
            raise CanonicalModelError(f"{where}: resource table {name!r} holds {resource}, but {v.name!r} is over "
                                      f"{v.resource}")
        if v.where:
            raise CanonicalModelError(f"ViewDefinition {v.name!r}: a resource table drops no row, so its "
                                      f"ViewDefinition has no where. Filter in a projection")
        if _splits(v.select):
            raise CanonicalModelError(f"ViewDefinition {v.name!r}: a resource table has one row per resource, so its "
                                      f"ViewDefinition has no forEach. Put the list in a child table")
        if not _is_resource_key(v, "id"):
            raise CanonicalModelError(f"ViewDefinition {v.name!r}: a resource table is keyed by id, a column "
                                      f"getResourceKey()")
    else:
        for v in vs[1:]:
            other = canonical_columns(v)
            if [(c.name, c.type) for c in other] != [(c.name, c.type) for c in columns]:
                raise CanonicalModelError(f"{where}: child table {name!r} unions {vs[0].name!r} and {v.name!r}, whose "
                                          f"columns differ")
    return CanonicalTable(name, resource, vs, columns)


def read_canonical_model(folder: str | FilePath, *, modeled=None) -> CanonicalModel:
    """DATA-CANONICAL-MODEL: the model in ``folder``: its ``model.json`` and the ViewDefinitions (``*.json``) beside
    it, by file name. The first problem raises :class:`CanonicalModelError`."""
    root = FilePath(folder)
    manifest = root / MODEL_FILE
    try:
        raw = json.loads(manifest.read_text())
    except (OSError, json.JSONDecodeError) as e:
        raise CanonicalModelError(f"{manifest}: {e}") from e
    views = {}
    for f in sorted(root.glob("*.json")):
        if f.name != MODEL_FILE:
            views[f.name] = read_view_definition(json.loads(f.read_text()), source=str(f), modeled=modeled)
    tables, names, types = [], set(), set()
    for i, t in enumerate(raw.get("tables") or ()):
        table = _table(t, views, f"{manifest} table {i + 1}")
        if table.name in names:
            raise CanonicalModelError(f"{manifest}: two tables are named {table.name!r}")
        if table.resource in types:
            raise CanonicalModelError(f"{manifest}: two resource tables hold {table.resource}")
        names.add(table.name)
        if table.resource:
            types.add(table.resource)
        tables.append(table)
    if not tables:
        raise CanonicalModelError(f"{manifest}: a model has tables")
    tables.sort(key=lambda t: not t.keeps_resource)
    return CanonicalModel(str(raw.get("name") or root.name), tuple(tables))


def _select_list(columns, *, prefix: str = "`v`") -> list[str]:
    out = []
    for c in columns:
        arms = [f"{prefix}.{_ident(s)}" for s in c.sources]
        expr = arms[0] if len(arms) == 1 else f"coalesce({', '.join(arms)})"
        out.append(f"{f'CAST({expr} AS {c.type})' if c.type else expr} AS {_ident(c.name)}")
    return out


def table_sql(table: CanonicalTable, *, fhir: Mapping[str, str], structs: Mapping[str, object],
              data_source: str = "fhir") -> str:
    """DATA-CANONICAL-MODEL, DATA-CANONICAL-PROMOTE: the query that makes ``table`` from ``fhir``, FHIR type to a
    relation on the data contract (``catalog.schema.table``), whose ``resource`` structs are ``structs``. A resource
    table adds ``data_source``, the feed its rows came from, and ``resource``."""
    parts = []
    for v in table.views:
        if v.resource not in fhir:
            raise CanonicalModelError(f"table {table.name!r}: no FHIR relation is given for {v.resource}")
        inner = forward_sql(v, relation=quote_name(table_name(fhir[v.resource])), struct=structs[v.resource],
                            keep_resource=table.keeps_resource)
        cols = _select_list(table.columns)
        if table.keeps_resource:
            cols += [f"{_literal(data_source)} AS {_ident(DATA_SOURCE)}", f"`v`.{_ident(RESOURCE)} AS {_ident(RESOURCE)}"]
        parts.append(f"SELECT {', '.join(cols)} FROM ({inner}) AS `v`")
    return " UNION ALL ".join(parts)


def build_canonical(spark, model: CanonicalModel, *, fhir: Mapping[str, str], schema: str,
                    data_source: str = "fhir") -> dict[str, int]:
    """DATA-CANONICAL-MODEL: write every table of ``model`` in ``schema`` (``catalog.schema``) from ``fhir``, FHIR type
    to a table on the data contract, replacing what was there. Returns each table's row count. Runs as the caller, who
    needs ``CREATE TABLE`` on ``schema`` and ``SELECT`` on the FHIR."""
    structs = {t: spark.table(table_name(n)).schema[RESOURCE].dataType for t, n in fhir.items()
               if any(v.resource == t for tb in model.tables for v in tb.views)}
    counts = {}
    for table in model.tables:
        name = f"{schema}.{table.name}"
        frame = spark.sql(table_sql(table, fhir=fhir, structs=structs, data_source=data_source))
        frame.write.mode("overwrite").option("overwriteSchema", "true").saveAsTable(table_name(name))
        counts[table.name] = spark.table(table_name(name)).count()
        log.info("canonical table %s: %d rows", name, counts[table.name])
    return counts


def fhir_view_sql(table: CanonicalTable, *, canonical: str) -> str:
    """DATA-CANONICAL-PROJECTION: the FHIR view of a resource table in ``canonical`` (``catalog.schema``): the data
    contract (`BIND-CONTRACT`), ``patient_id`` when the table has it, and ``resource``."""
    if not table.keeps_resource:
        raise CanonicalModelError(f"table {table.name!r} keeps no resource, so it has no FHIR view")
    cols = ([_ident(PATIENT_ID)] if any(c.name == PATIENT_ID for c in table.columns) else []) + [_ident(RESOURCE)]
    return f"SELECT {', '.join(cols)} FROM {quote_name(table_name(f'{canonical}.{table.name}'))}"


def publish_fhir_views(spark, model: CanonicalModel, *, canonical: str, schema: str) -> dict[str, str]:
    """DATA-CANONICAL-PROJECTION: write the FHIR view of each resource table in ``schema`` (``catalog.schema``), named
    for its type in lower case (`DATA-ENVIRONMENT-LAYOUT`), and return FHIR type to view. A data resolver binds them as
    it binds any FHIR tables."""
    from cql_databricks.data_bindings.runner import spark_runner

    run = spark_runner(spark)
    views = {}
    for table in model.resource_tables():
        name = f"{schema}.{table.resource.lower()}"
        run(f"CREATE OR REPLACE VIEW {quote_name(table_name(name))} AS {fhir_view_sql(table, canonical=canonical)}")
        views[table.resource] = name
    return views


#: DATA-CANONICAL-PROJECTION: the placeholder a projection's SQL names the canonical schema by.
CANONICAL_PLACEHOLDER = "{canonical}"


def projection_sql(text: str, *, canonical: str) -> str:
    """DATA-CANONICAL-PROJECTION: a projection's SQL, a query over the model's tables that names their schema
    ``{canonical}``, with ``canonical`` (``catalog.schema``) in its place, quoted."""
    if CANONICAL_PLACEHOLDER not in text:
        raise CanonicalModelError(f"a projection reads the model's tables through {CANONICAL_PLACEHOLDER}")
    return text.replace(CANONICAL_PLACEHOLDER, quote_name(canonical))


def publish_views(spark, folder: str | FilePath, *, schema: str, canonical: str) -> list[str]:
    """DATA-CANONICAL-PROJECTION: write each ``<name>.sql`` in ``folder`` as the view ``<name>`` in ``schema``
    (``catalog.schema``), reading the model's tables in ``canonical``, and return the views, in file order."""
    from cql_databricks.data_bindings.runner import spark_runner

    files = sorted(FilePath(folder).glob("*.sql"))
    if not files:
        raise CanonicalModelError(f"{folder}: no projection (*.sql) to publish")
    run = spark_runner(spark)
    out = []
    for f in files:
        name = table_name(f"{schema}.{f.stem}")
        run(f"CREATE OR REPLACE VIEW {quote_name(name)} AS\n{projection_sql(f.read_text(), canonical=canonical)}")
        out.append(name)
    return out
