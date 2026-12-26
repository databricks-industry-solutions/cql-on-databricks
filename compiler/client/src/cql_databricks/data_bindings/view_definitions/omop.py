"""BIND-VIEWDEF-OMOP: load OMOP CDM tables from the tables ViewDefinitions make, and read them back, through one
declared mapping.

A ViewDefinition can't look up a concept or number a key, so the step from its table to an OMOP table is declared
here, as data, never as free SQL: each OMOP column comes from the ViewDefinition's table in one of these forms.

| Form | Forward | Back |
|---|---|---|
| ``{"key": c}`` | an integer key from column ``c`` | ``c``, the key as a string: a surrogate, so the ``id`` or ``reference`` it fills is ``opaque`` |
| ``{"person": c}`` | the integer key of the patient ``c`` names, as ``person`` numbers it | ``c``, the person's ``person_source_value`` |
| ``{"copy": c, "as": t, "back": b}`` | ``c``, cast to the SQL type ``t`` when given | ``c``, at the OMOP column's type, or cast to ``b`` |
| ``{"concept": c, "system_column": s}`` or ``{"concept": c, "system": uri}`` | the ``concept_id`` of code ``c`` in the code system ``s`` holds, or ``uri`` | ``c`` and ``s``, from ``concept`` and ``vocabulary`` |
| ``{"constant": v}`` | ``v`` | the filter that splits a table among the ViewDefinitions that feed it |
| ``{"year": c}``, ``{"month": c}``, ``{"day": c}``, ``{"date": c}`` | derived from the date or time ``c`` | nothing |

Every column of a ViewDefinition that feeds a table must come back, so the read back gives the ViewDefinition's table
again, at OMOP's types, and the rebuild runs over it unchanged (`BIND-VIEWDEF-REBUILD`). Where the read back is not
the forward's input, the rebuild's labels say so: a date held as ``TIMESTAMP`` is ``truncated``.

The vocabulary is OMOP's ``vocabulary`` and ``concept`` tables. ``vocabulary_reference`` holds the FHIR code system
URI. The load builds ``concept`` from the codes the tables hold and the mapping's own ``concepts``, with ids from
2,000,100,000 up, the range OMOP leaves for local concepts. A code system the mapping doesn't list fails the load,
naming it. Standard and source concepts are the same concept.
"""
from __future__ import annotations

import json
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path as FilePath
from typing import Any

from cql_databricks.compiler.reshape import _ident, _literal, quote_name

from .reader import ViewDefinition

FORMS = ("key", "person", "copy", "concept", "constant", "year", "month", "day", "date")
#: OMOP CDM 5.4: concept ids at or above 2,000,000,000 are local.
LOCAL_CONCEPTS = 2_000_100_000
#: The person table's key and source columns, which every ``person`` form joins on.
PERSON, PERSON_ID, PERSON_SOURCE = "person", "person_id", "person_source_value"


class OmopMappingError(ValueError):
    """BIND-VIEWDEF-OMOP: a mapping that is not well formed, or a load it can't make, naming the table and column."""


@dataclass(frozen=True)
class Source:
    """One ViewDefinition feeding one OMOP table: each OMOP column and the form it comes in."""
    table: str
    view: str
    columns: Mapping[str, Mapping[str, Any]]

    def constants(self) -> dict[str, Any]:
        return {c: f["constant"] for c, f in self.columns.items() if "constant" in f}


@dataclass(frozen=True)
class OmopMapping:
    """BIND-VIEWDEF-OMOP: the mapping, read from ``omop-mapping.json``."""
    vocabularies: Mapping[str, str]
    concepts: tuple[Mapping[str, Any], ...]
    sources: tuple[Source, ...]

    def tables(self) -> list[str]:
        return list(dict.fromkeys(s.table for s in self.sources))

    def feeding(self, table: str) -> list[Source]:
        return [s for s in self.sources if s.table == table]

    def surrogate_keys(self) -> dict[str, set[str]]:
        """BIND-VIEWDEF-OMOP: by ViewDefinition, the columns that come back as OMOP's integer key, not as a copy, for
        :func:`~.resolver.bind_view_definitions`."""
        out: dict[str, set[str]] = {}
        for s in self.sources:
            copied = {f["copy"] for f in s.columns.values() if "copy" in f}
            keys = {f["key"] for f in s.columns.values() if "key" in f} - copied
            if keys:
                out.setdefault(s.view, set()).update(keys)
        return out


def read_omop_mapping(source: str | FilePath | Mapping[str, Any]) -> OmopMapping:
    """BIND-VIEWDEF-OMOP: the mapping in an ``omop-mapping.json`` file, or in its parsed content."""
    raw = source if isinstance(source, Mapping) else json.loads(FilePath(source).read_text(encoding="utf-8"))
    vocabularies = {v["system"]: v["vocabulary_id"] for v in raw.get("vocabularies", [])}
    if len(set(vocabularies.values())) != len(vocabularies):
        raise OmopMappingError("each vocabulary_id names one code system")
    sources = []
    for t in raw.get("tables", []):
        for s in t.get("sources", []):
            cols = s.get("columns", {})
            for name, form in cols.items():
                kinds = [k for k in form if k in FORMS]
                if len(kinds) != 1:
                    raise OmopMappingError(f"{t['table']}.{name}: one of {', '.join(FORMS)}, not {sorted(form)}")
                if "system" in form and form["system"] not in vocabularies:
                    raise OmopMappingError(f"{t['table']}.{name}: the code system {form['system']} has no vocabulary")
            sources.append(Source(t["table"], s["view"], cols))
    for table in dict.fromkeys(s.table for s in sources):
        feeding = [s for s in sources if s.table == table]
        if len(feeding) > 1 and len({json.dumps(s.constants(), sort_keys=True) for s in feeding}) < len(feeding):
            raise OmopMappingError(f"{table}: the ViewDefinitions that feed it each need a constant the others lack, "
                                   f"so the read back can split it")
    return OmopMapping(vocabularies, tuple(raw.get("concepts", [])), tuple(sources))


def _key(expr: str) -> str:
    """An integer key from a string key, the same wherever the key appears. No key is no key: ``xxhash64`` of null
    is its seed, so null is kept apart."""
    return f"CASE WHEN {expr} IS NULL THEN NULL ELSE pmod(xxhash64(CAST({expr} AS STRING)), 1000000000000000000) END"


def _check_columns(source: Source, view: ViewDefinition) -> None:
    """Every column of ``view`` comes back from ``source``."""
    back = set()
    for form in source.columns.values():
        for k in ("key", "person", "copy", "concept", "system_column"):
            if k in form:
                back.add(form[k])
    missing = [c.name for c in view.columns() if c.name not in back]
    if missing:
        raise OmopMappingError(f"{source.table}: no OMOP column brings back {', '.join(missing)} of {view.name}, so "
                               f"the read back can't give its table again")


def forward_sql(source: Source, *, relation: str, schema: str, columns: Sequence[str] | None = None) -> str:
    """BIND-VIEWDEF-OMOP: the rows ``source`` puts in its OMOP table, from ``relation``, the ViewDefinition's table
    (quoted SQL). ``schema`` holds ``concept`` and ``vocabulary``. ``columns`` orders the table's columns, the same for
    every ViewDefinition that feeds it, and a column this one doesn't map is null."""
    joins, cols = [], []
    for i, (name, form) in enumerate(source.columns.items()):
        out = _ident(name)
        if "key" in form or "person" in form:
            cols.append(f"{_key('`v`.' + _ident(form.get('key') or form['person']))} AS {out}")
        elif "copy" in form:
            expr = f"`v`.{_ident(form['copy'])}"
            if form.get("back") and not form.get("as"):
                raise OmopMappingError(f"{source.table}.{name}: 'back' casts a column the load cast with 'as'")
            cols.append(f"CAST({expr} AS {form['as'].upper()}) AS {out}" if form.get("as") else f"{expr} AS {out}")
        elif "constant" in form:
            cols.append(f"{_literal(form['constant']) if isinstance(form['constant'], str) else form['constant']} "
                        f"AS {out}")
        elif any(k in form for k in ("year", "month", "day", "date")):
            k = next(k for k in ("year", "month", "day", "date") if k in form)
            day = f"CAST(`v`.{_ident(form[k])} AS DATE)"
            cols.append(f"{day if k == 'date' else f'{k}({day})'} AS {out}")
        else:
            code = f"`v`.{_ident(form['concept'])}"
            c, vo = f"`c{i}`", f"`vo{i}`"
            if "system_column" in form:
                joins.append(f"LEFT JOIN {quote_name(schema + '.vocabulary')} AS {vo} "
                             f"ON {vo}.`vocabulary_reference` = `v`.{_ident(form['system_column'])}")
                vocab = f"{vo}.`vocabulary_id`"
            else:
                vocab = _literal(form["vocab_id"])
            joins.append(f"LEFT JOIN {quote_name(schema + '.concept')} AS {c} ON {c}.`vocabulary_id` = {vocab} "
                         f"AND {c}.`concept_code` = {code}")
            cols.append(f"CAST(CASE WHEN {code} IS NULL THEN NULL ELSE coalesce({c}.`concept_id`, 0) END AS INT) "
                        f"AS {out}")
    if columns is not None:
        named = {name: c for name, c in zip(source.columns, cols)}
        cols = [named.get(c, f"NULL AS {_ident(c)}") for c in columns]
    return f"SELECT {', '.join(cols)} FROM {relation} AS `v` {' '.join(joins)}".rstrip()


def back_sql(source: Source, view: ViewDefinition, *, schema: str) -> str:
    """BIND-VIEWDEF-OMOP: ``view``'s table read back from ``source``'s OMOP table in ``schema``."""
    _check_columns(source, view)
    joins, picks = [], {}
    table = quote_name(f"{schema}.{source.table}")
    for i, (name, form) in enumerate(source.columns.items()):
        col = f"`o`.{_ident(name)}"
        if "copy" in form:
            picks[form["copy"]] = f"CAST({col} AS {form['back'].upper()})" if form.get("back") else col
        elif "key" in form:
            picks.setdefault(form["key"], f"CAST({col} AS STRING)")
        elif "person" in form:
            if source.table == PERSON:
                picks.setdefault(form["person"], f"CAST({col} AS STRING)")
                continue
            joins.append(f"LEFT JOIN {quote_name(schema + '.' + PERSON)} AS `p{i}` "
                         f"ON `p{i}`.{_ident(PERSON_ID)} = {col}")
            picks.setdefault(form["person"], f"`p{i}`.{_ident(PERSON_SOURCE)}")
        elif "concept" in form:
            system = form.get("system_column")
            if form["concept"] in picks and (system is None or system in picks):
                continue
            c, vo = f"`c{i}`", f"`vo{i}`"
            joins.append(f"LEFT JOIN {quote_name(schema + '.concept')} AS {c} ON {c}.`concept_id` = {col}")
            picks.setdefault(form["concept"], f"{c}.`concept_code`")
            if system is not None:
                joins.append(f"LEFT JOIN {quote_name(schema + '.vocabulary')} AS {vo} "
                             f"ON {vo}.`vocabulary_id` = {c}.`vocabulary_id`")
                picks.setdefault(system, f"{vo}.`vocabulary_reference`")
    where = " AND ".join(f"`o`.{_ident(c)} = {_literal(v) if isinstance(v, str) else v}"
                         for c, v in source.constants().items())
    cols = ", ".join(f"{picks[c.name]} AS {_ident(c.name)}" for c in view.columns())
    return f"SELECT {cols} FROM {table} AS `o` {' '.join(joins)}".rstrip() + (f" WHERE {where}" if where else "")


def _with_vocab_ids(mapping: OmopMapping) -> OmopMapping:
    """The mapping with each literal ``system`` resolved to its ``vocabulary_id``."""
    sources = []
    for s in mapping.sources:
        cols = {}
        for name, form in s.columns.items():
            if "system" in form:
                form = {**form, "vocab_id": mapping.vocabularies[form["system"]]}
            cols[name] = form
        sources.append(Source(s.table, s.view, cols))
    return OmopMapping(mapping.vocabularies, mapping.concepts, tuple(sources))


def load_omop(spark, schema: str, *, mapping: OmopMapping, view_definitions: Sequence[ViewDefinition],
              tables: Mapping[str, object]) -> dict[str, int]:
    """BIND-VIEWDEF-OMOP: write ``vocabulary``, ``concept`` and each mapped OMOP table in ``schema``
    (``catalog.schema``), from ``tables``, a DataFrame of each ViewDefinition's table by its name. Replaces each table.
    Returns each table's row count. Runs as the caller, who needs ``CREATE TABLE`` on ``schema``."""
    mapping = _with_vocab_ids(mapping)
    views = {v.name: v for v in view_definitions}
    for s in mapping.sources:
        if s.view not in views or s.view not in tables:
            raise OmopMappingError(f"{s.table}: no ViewDefinition or table named {s.view}")
        _check_columns(s, views[s.view])
    frames = {}
    for name, frame in tables.items():
        view = f"__omop_{name}"
        frame.createOrReplaceTempView(view)
        frames[name] = _ident(view)
    # The code systems the tables hold must each have a vocabulary.
    unknown = set()
    for s in mapping.sources:
        for form in s.columns.values():
            if "system_column" in form:
                rows = spark.sql(f"SELECT DISTINCT {_ident(form['system_column'])} AS s FROM {frames[s.view]} "
                                 f"WHERE {_ident(form['system_column'])} IS NOT NULL").collect()
                unknown |= {r["s"] for r in rows if r["s"] not in mapping.vocabularies}
    if unknown:
        raise OmopMappingError(f"these code systems have no vocabulary in the mapping: {', '.join(sorted(unknown))}")
    vocab_rows = [(vid, vid, uri, "synthetic", 0) for uri, vid in sorted(mapping.vocabularies.items())]
    _replace(spark.createDataFrame(vocab_rows, "vocabulary_id STRING, vocabulary_name STRING, "
                                               "vocabulary_reference STRING, vocabulary_version STRING, "
                                               "vocabulary_concept_id INT"), f"{schema}.vocabulary")
    codes = []
    for s in mapping.sources:
        for form in s.columns.values():
            if "concept" not in form:
                continue
            code = _ident(form["concept"])
            if "system_column" in form:
                codes.append(f"SELECT `vo`.`vocabulary_id` AS vocabulary_id, CAST(`v`.{code} AS STRING) AS "
                             f"concept_code, "
                             f"{_literal(s.table)} AS domain FROM {frames[s.view]} AS `v` JOIN "
                             f"{quote_name(schema + '.vocabulary')} AS `vo` ON `vo`.`vocabulary_reference` = "
                             f"`v`.{_ident(form['system_column'])} WHERE `v`.{code} IS NOT NULL")
            else:
                codes.append(f"SELECT {_literal(form['vocab_id'])} AS vocabulary_id, CAST({code} AS STRING) AS "
                             f"concept_code, {_literal(s.table)} AS domain FROM {frames[s.view]} "
                             f"WHERE {code} IS NOT NULL")
    found = (f"SELECT {LOCAL_CONCEPTS} + row_number() OVER (ORDER BY vocabulary_id, concept_code) AS concept_id, "
             f"concept_code AS concept_name, domain_id, vocabulary_id, concept_code FROM (SELECT vocabulary_id, "
             f"concept_code, min(domain) AS domain_id FROM ({' UNION ALL '.join(codes)}) GROUP BY vocabulary_id, "
             f"concept_code)")
    fixed = " UNION ALL ".join(
        f"SELECT {int(c['concept_id'])} AS concept_id, {_literal(c['concept_name'])} AS concept_name, "
        f"{_literal(c['domain_id'])} AS domain_id, {_literal(c['vocabulary_id'])} AS vocabulary_id, "
        f"{_literal(c['concept_code'])} AS concept_code" for c in mapping.concepts)
    every = f"{found} UNION ALL {fixed}" if fixed else found
    _replace(spark.sql(f"SELECT CAST(concept_id AS INT) AS concept_id, concept_name, domain_id, vocabulary_id, "
                       f"'Synthetic' AS concept_class_id, 'S' AS standard_concept, concept_code, DATE'1970-01-01' "
                       f"AS valid_start_date, DATE'2099-12-31' AS valid_end_date, CAST(NULL AS STRING) AS "
                       f"invalid_reason FROM ({every})"), f"{schema}.concept")
    counts = {}
    for table in mapping.tables():
        feeding = mapping.feeding(table)
        order = list(dict.fromkeys(c for s in feeding for c in s.columns))
        parts = [forward_sql(s, relation=frames[s.view], schema=schema, columns=order) for s in feeding]
        _replace(spark.sql(' UNION ALL '.join(parts)), f"{schema}.{table}")
        counts[table] = spark.table(f"{schema}.{table}").count()
    counts["concept"] = spark.table(f"{schema}.concept").count()
    return counts


def _replace(frame, table: str) -> None:
    """Write ``frame`` as ``table``, replacing the table and its schema."""
    frame.write.mode("overwrite").option("overwriteSchema", "true").saveAsTable(table)


def read_back(spark, schema: str, *, mapping: OmopMapping, view_definitions: Sequence[ViewDefinition]) -> dict:
    """BIND-VIEWDEF-OMOP: each ViewDefinition's table read back from the OMOP tables in ``schema``, as a DataFrame by
    its name, for :func:`~.resolver.bind_view_definitions`."""
    views = {v.name: v for v in view_definitions}
    out = {}
    for s in mapping.sources:
        if s.view not in views:
            raise OmopMappingError(f"{s.table}: no ViewDefinition named {s.view}")
        out[s.view] = spark.sql(back_sql(s, views[s.view], schema=schema))
    return out
