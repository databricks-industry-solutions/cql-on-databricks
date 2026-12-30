"""DEPLOY-DATA-MODEL — the data model's generated files, the statements that build it, and its round-trip check. No
Spark."""
from __future__ import annotations

import re
from collections import Counter

import pytest

from shipped_sources import data_model
from shipped_sources.population import RESOURCE_TYPES, load_resource_schemas

_TOKEN = re.compile(r"\s*(STRUCT<|ARRAY<|>|,|:|[A-Za-z_][A-Za-z0-9_]*|`[^`]+`)")


def _tokens(ddl: str) -> list[str]:
    pos, out = 0, []
    while ddl[pos:].strip():
        match = _TOKEN.match(ddl, pos)
        assert match, f"unparsed DDL at {ddl[pos:pos + 40]!r}"
        out.append(match.group(1))
        pos = match.end()
    return out


def _type(tokens: list[str], i: int):
    """The type at ``tokens[i]`` and the index after it: ``("struct", [(name, type)])``, ``("array", type)`` or a
    primitive's name."""
    if tokens[i] == "STRUCT<":
        fields, i = [], i + 1
        while tokens[i] != ">":
            name = tokens[i].strip("`")
            assert tokens[i + 1] == ":"
            field, i = _type(tokens, i + 2)
            fields.append((name, field))
            if tokens[i] == ",":
                i += 1
        return ("struct", fields), i + 1
    if tokens[i] == "ARRAY<":
        element, i = _type(tokens, i + 1)
        assert tokens[i] == ">"
        return ("array", element), i + 1
    return tokens[i], i + 1


def _struct(fhir_type: str):
    """``fhir_type``'s ``resource`` struct, from the top-level column list of its DDL."""
    tokens, i, fields = _tokens(load_resource_schemas()[fhir_type]["ddl"]), 0, []
    while i < len(tokens):
        name = tokens[i].strip("`")
        field, i = _type(tokens, i + 1)
        fields.append((name, field))
        if i < len(tokens) and tokens[i] == ",":
            i += 1
    return ("struct", fields)


def _elements(fhir_type: str) -> set[tuple[str, str]]:
    """Every element of the struct as (path, what): ``value`` for a value, ``present`` for a complex element that is
    not a list, ``list`` for a list (and ``value`` too for a list of primitives)."""
    out = set()

    def walk(t, path):
        for name, field in t[1]:
            p = f"{path}.{name}"
            if isinstance(field, str):
                out.add((p, "value"))
            elif field[0] == "struct":
                out.add((p, "present"))
                walk(field, p)
            else:
                out.add((p, "list"))
                if isinstance(field[1], str):
                    out.add((p, "value"))
                else:
                    walk(field[1], p)

    walk(_struct(fhir_type), fhir_type)
    return out


def _homes() -> Counter:
    """Every (path, what) the model stores, counted: a column's source paths, and a child or shared table's lists."""
    homes: Counter = Counter()
    for spec in data_model.model().values():
        if spec["kind"] != "resource":
            homes.update((p, "list") for p in spec["paths"])
        for column, c in spec["columns"].items():
            if column == "patient_id":
                continue
            homes.update((p, "present" if column.endswith("_present") else "value") for p in c["from"])
    return homes


def test_every_element_of_every_bound_type_has_exactly_one_home():
    """DEPLOY-DATA-MODEL — the model is generated from resource-schemas.json, so a struct that gains or
    loses an element fails here until the generated files are regenerated from it."""
    elements = set().union(*(_elements(t) for t in RESOURCE_TYPES))
    homes = _homes()
    assert set(homes) == elements, (f"regenerate shipped_sources/data_model from resource-schemas.json: "
                                    f"{len(elements - set(homes))} elements have no home, "
                                    f"{len(set(homes) - elements)} homes no element")
    assert [h for h, n in homes.items() if n > 1] == []


def test_there_is_one_view_per_bound_type_and_one_build_per_table():
    assert data_model.view_types() == sorted(RESOURCE_TYPES)
    assert set(data_model.build_queries()) == set(data_model.model())
    assert all(queries for queries in data_model.build_queries().values())


def test_a_patient_context_type_keeps_its_patient_id_and_another_has_none():
    """BIND-CONTRACT — patient_id is stored where the data holds one, and a view of a type with no patient context
    gives a null one."""
    model = data_model.model()
    assert "patient_id" in model["observation"]["columns"]
    assert "patient_id" not in model["medication"]["columns"]
    assert data_model.view_query("Medication").startswith("SELECT CAST(NULL AS STRING) AS patient_id, resource FROM (")


def test_each_table_is_replaced_whole_in_the_model_schema_from_the_pre_shredded_views():
    """DEPLOY-DATA-MODEL — the tables are in the untagged model schema, never the data schema, whose every relation is
    read as the FHIR type it is named for. One statement each, with row tracking on, read from the session's views."""
    statements = data_model.table_statements("c", "pat_")
    assert len(statements) == len(data_model.model())
    assert not [s for s in statements if "`pat_data`" in s]
    coding, = [s for s in statements if s.startswith("CREATE OR REPLACE TABLE `c`.`pat_data_model`.`coding` ")]
    assert coding.startswith("CREATE OR REPLACE TABLE `c`.`pat_data_model`.`coding` "
                             "TBLPROPERTIES ('delta.enableRowTracking' = 'true') AS SELECT "
                             "CAST(`resource_type` AS STRING) AS `resource_type`, CAST(`resource_id` AS STRING) AS "
                             "`resource_id`, CAST(`path` AS STRING) AS `path`, CAST(`element_key` AS STRING) AS "
                             "`element_key`, CAST(`parent_key` AS STRING) AS `parent_key`, CAST(`position` AS INT) AS "
                             "`position`, ")
    assert "FROM `source_observation` s" in coding and "${" not in coding


def test_each_view_is_a_materialized_view_named_for_its_type_in_the_data_schema():
    """BIND-PUBLISHED-VIEW, DATA-CONTRACT — the engine finds a type by name in the data schema, and the view carries the
    data contract's properties."""
    statement = data_model.view_statement("c", "Observation", {"cql.fhir.type": "Observation"}, "pat_")
    assert statement.startswith("CREATE OR REPLACE MATERIALIZED VIEW `c`.`pat_data`.`observation` "
                                "TBLPROPERTIES ('cql.fhir.type' = 'Observation') AS ")
    assert "FROM `c`.`pat_data_model`.observation r" in statement and "${" not in statement


def test_the_round_trip_compares_the_view_with_the_pre_shredded_fhir_both_ways_and_keeps_duplicates():
    """DEPLOY-DATA-MODEL — both sides in the same shape: the contract's (patient_id, resource)."""
    query = data_model.round_trip_query("c", "Observation")
    assert ("SELECT `patient_id`, `resource` FROM `c`.`data`.`observation` EXCEPT ALL "
            "SELECT `patient_id`, `resource` FROM `source_observation`") in query
    assert ("SELECT `patient_id`, `resource` FROM `source_observation` EXCEPT ALL "
            "SELECT `patient_id`, `resource` FROM `c`.`data`.`observation`") in query


class _Field:
    def __init__(self, name, ddl):
        self.name, self.dataType = name, type("T", (), {"simpleString": lambda _self: ddl})()


class _Frame:
    def __init__(self, views, fhir_type):
        self.views, self.fhir_type = views, fhir_type

    def localCheckpoint(self):
        self.views.append("checkpoint")
        return self

    def createOrReplaceTempView(self, name):
        self.views.append(name)


class _Spark:
    """Records each statement; the data schema lists ``listed`` (table_name, table_type) rows, every relation has the
    same shape unless ``shape`` says otherwise, and every round trip returns ``row``."""

    def __init__(self, row, shape=None, listed=()):
        self.statements, self.row, self.shape, self.views = [], row, shape or {}, []
        self.listed = [{"table_name": n, "table_type": t} for n, t in listed]

    def sql(self, statement):
        self.statements.append(statement)
        rows = self.listed if statement.startswith("SELECT table_name, table_type") else [self.row]
        return type("F", (), {"collect": lambda _self: rows})()

    def table(self, name):
        fields = [_Field("patient_id", "string"), _Field("resource", self.shape.get(name, "struct<id:string>"))]
        return type("D", (), {"schema": type("S", (), {"fields": fields})()})()

    def frames(self):
        return {t: _Frame(self.views, t) for t in RESOURCE_TYPES}


def _load(spark):
    return data_model.load(spark, catalog="c", frames=spark.frames(), properties=lambda t: {"cql.fhir.type": t})


def test_a_view_that_matches_the_pre_shredded_fhir_passes_and_counts_its_rows():
    """DEPLOY-DATA-MODEL"""
    assert _load(_Spark({"only_view": 0, "only_source": 0, "source_rows": 7})) == {t: 7 for t in RESOURCE_TYPES}


def test_a_view_with_a_row_the_pre_shredded_fhir_lacks_fails_the_deploy():
    """DEPLOY-DATA-MODEL"""
    with pytest.raises(data_model.RoundTripError, match="Patient: 1 rows only in the view, 0 only in the pre-shredded"):
        _load(_Spark({"only_view": 1, "only_source": 0, "source_rows": 7}))


def test_a_view_whose_struct_differs_from_the_pre_shredded_fhir_fails_the_deploy():
    """DEPLOY-DATA-MODEL — the same shape, column types included."""
    spark = _Spark({"only_view": 0, "only_source": 0, "source_rows": 7},
                   shape={"`c`.`data`.`task`": "struct<id:bigint>"})
    with pytest.raises(data_model.RoundTripError, match="Task: the view's columns or types differ"):
        _load(spark)


def test_the_load_registers_the_frames_builds_the_tables_then_the_views_then_checks_then_logs_the_change():
    """DEPLOY-DATA-MODEL — the pre-shredded FHIR is only the session's views, never a stored table."""
    spark = _Spark({"only_view": 0, "only_source": 0, "source_rows": 3})
    counts = _load(spark)
    assert spark.views == [v for t in RESOURCE_TYPES for v in ("checkpoint", f"source_{t.lower()}")]
    tables, views = len(data_model.model()), len(RESOURCE_TYPES)
    assert all(s.startswith("CREATE OR REPLACE TABLE `c`.`data_model`.") for s in spark.statements[:tables])
    assert spark.statements[tables].startswith("SELECT table_name, table_type")
    built = spark.statements[tables + 1:tables + 1 + views]
    assert all(s.startswith("CREATE OR REPLACE MATERIALIZED VIEW `c`.`data`.") for s in built)
    assert not [s for s in spark.statements if "CREATE OR REPLACE TABLE `c`.`data`." in s]
    assert spark.statements[-2].startswith("CREATE TABLE IF NOT EXISTS `c`.`data`.`change_log`")
    assert spark.statements[-1].startswith("INSERT INTO `c`.`data`.`change_log`")
    assert counts["Patient"] == 3


def test_a_table_or_plain_view_an_earlier_release_left_under_a_views_name_is_dropped_first():
    """DEPLOY-DATA-MODEL, DEPLOY-DEFAULT-ENVIRONMENT — a redeploy over a release that landed tables in the data schema
    replaces them, and leaves the change log and an existing materialized view to the statements that replace them."""
    spark = _Spark({"only_view": 0, "only_source": 0, "source_rows": 3},
                   listed=[("patient", "MANAGED"), ("task", "VIEW"), ("observation", "MATERIALIZED_VIEW"),
                           ("change_log", "MANAGED")])
    _load(spark)
    drops = [s for s in spark.statements if s.startswith("DROP")]
    assert drops == ["DROP TABLE `c`.`data`.`patient`", "DROP VIEW `c`.`data`.`task`"]
    first_view = next(i for i, s in enumerate(spark.statements) if "MATERIALIZED VIEW" in s)
    assert max(spark.statements.index(d) for d in drops) < first_view
