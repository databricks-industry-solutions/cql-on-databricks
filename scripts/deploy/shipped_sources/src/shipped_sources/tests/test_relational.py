"""DEPLOY-RELATIONAL-ENVIRONMENT — the relational model's generated files and the statements that build it. No Spark."""
from __future__ import annotations

import re
from collections import Counter

import pytest

from shipped_sources import relational
from shipped_sources.population import RESOURCE_TYPES, load_resource_schemas
from shipped_sources.sources import small_relational_environment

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
    for spec in relational.model().values():
        if spec["kind"] != "resource":
            homes.update((p, "list") for p in spec["paths"])
        for column, c in spec["columns"].items():
            if column == "patient_id":
                continue
            homes.update((p, "present" if column.endswith("_present") else "value") for p in c["from"])
    return homes


def test_every_element_of_every_bound_type_has_exactly_one_home():
    """DEPLOY-RELATIONAL-ENVIRONMENT — the model is generated from resource-schemas.json, so a struct that gains or
    loses an element fails here until the generated files are regenerated from it."""
    elements = set().union(*(_elements(t) for t in RESOURCE_TYPES))
    homes = _homes()
    assert set(homes) == elements, (f"regenerate shipped_sources/relational from resource-schemas.json: "
                                    f"{len(elements - set(homes))} elements have no home, "
                                    f"{len(set(homes) - elements)} homes no element")
    assert [h for h, n in homes.items() if n > 1] == []


def test_there_is_one_view_per_bound_type_and_one_build_per_table():
    assert relational.view_types() == sorted(RESOURCE_TYPES)
    assert set(relational.build_queries()) == set(relational.model())
    assert all(queries for queries in relational.build_queries().values())


def test_a_patient_context_type_keeps_its_patient_id_and_another_has_none():
    """BIND-CONTRACT — patient_id is stored where the data holds one, and a view of a type with no patient context
    gives a null one."""
    model = relational.model()
    assert "patient_id" in model["observation"]["columns"]
    assert "patient_id" not in model["medication"]["columns"]
    assert relational.view_query("Medication").startswith("SELECT CAST(NULL AS STRING) AS patient_id, resource FROM (")


def test_the_tables_are_replaced_with_their_columns_then_filled_from_the_data_tables():
    statements = relational.table_statements("c", "pat_")
    assert len(statements) == 2 * len(relational.model())
    create, insert = [s for s in statements if "`c`.`pat_relational_tables`.`coding`" in s.split(" (")[0]]
    assert create.startswith("CREATE OR REPLACE TABLE `c`.`pat_relational_tables`.`coding` (`resource_type` STRING, "
                             "`resource_id` STRING, `path` STRING, `element_key` STRING, `parent_key` STRING, "
                             "`position` INT, ")
    assert insert.startswith("INSERT INTO `c`.`pat_relational_tables`.`coding` (`resource_type`, `resource_id`, ")
    assert "FROM `c`.`pat_data`.`observation` s" in insert and "${" not in insert


def test_each_view_is_named_as_the_default_environment_names_its_table():
    """BIND-PUBLISHED-VIEW — the engine finds a type by name in the data schema."""
    views = relational.view_statements("c", "pat_")
    assert len(views) == len(RESOURCE_TYPES)
    observation, = [v for v in views if v.startswith("CREATE OR REPLACE VIEW `c`.`pat_relational_data`.`observation` AS ")]
    assert "FROM `c`.`pat_relational_tables`.observation r" in observation and "${" not in observation


def test_the_round_trip_compares_both_ways_and_keeps_duplicates():
    query = relational.round_trip_query("c", "Observation")
    assert ("SELECT `patient_id`, `resource` FROM `c`.`relational_data`.`observation` EXCEPT ALL "
            "SELECT `patient_id`, `resource` FROM `c`.`data`.`observation`") in query
    assert ("SELECT `patient_id`, `resource` FROM `c`.`data`.`observation` EXCEPT ALL "
            "SELECT `patient_id`, `resource` FROM `c`.`relational_data`.`observation`") in query


class _Field:
    def __init__(self, name, ddl):
        self.name, self.dataType = name, type("T", (), {"simpleString": lambda _self: ddl})()


class _Spark:
    """Records each statement; every table has the same shape unless ``shape`` says otherwise, and every round trip
    returns ``row``."""

    def __init__(self, row, shape=None):
        self.statements, self.row, self.shape = [], row, shape or {}

    def sql(self, statement):
        self.statements.append(statement)
        return type("F", (), {"collect": lambda _self: [self.row]})()

    def table(self, name):
        fields = [_Field("patient_id", "string"), _Field("resource", self.shape.get(name, "struct<id:string>"))]
        return type("D", (), {"schema": type("S", (), {"fields": fields})()})()


def test_a_view_that_matches_its_table_passes_and_counts_its_rows():
    counts = relational.check_round_trip(_Spark({"only_view": 0, "only_table": 0, "table_rows": 7}), "c")
    assert counts == {t: 7 for t in RESOURCE_TYPES}


def test_a_view_with_a_row_its_table_lacks_fails_the_deploy():
    with pytest.raises(relational.RoundTripError, match="Patient: 1 rows only in the view, 0 only in"):
        relational.check_round_trip(_Spark({"only_view": 1, "only_table": 0, "table_rows": 7}), "c")


def test_a_view_whose_struct_differs_from_its_table_fails_the_deploy():
    spark = _Spark({"only_view": 0, "only_table": 0, "table_rows": 7},
                   shape={"`c`.`relational_data`.`task`": "struct<id:bigint>"})
    with pytest.raises(relational.RoundTripError, match="Task: the view's columns or types differ"):
        relational.check_round_trip(spark, "c")


def test_the_load_builds_then_checks_then_logs_the_change_then_imports_the_measures():
    spark = _Spark({"only_view": 0, "only_table": 0, "table_rows": 3})
    imported = []
    counts = relational.load(spark, catalog="c", prefix="", knowledge=lambda p: imported.append(p) or {"library": 2})
    tables, views = len(relational.model()) * 2, len(RESOURCE_TYPES)
    assert all(s.startswith(("CREATE OR REPLACE TABLE", "INSERT INTO")) for s in spark.statements[:tables])
    assert all(s.startswith("CREATE OR REPLACE VIEW") for s in spark.statements[tables:tables + views])
    assert spark.statements[-2].startswith("CREATE TABLE IF NOT EXISTS `c`.`relational_data`.`change_log`")
    assert spark.statements[-1].startswith("INSERT INTO `c`.`relational_data`.`change_log`")
    assert imported == ["relational_"] and counts["library"] == 2 and counts["Patient"] == 3


def test_the_relational_environment_is_named_after_the_sandbox():
    assert small_relational_environment() == "synthetic-population-small-relational"
    assert small_relational_environment("pat_lee") == "pat_lee-synthetic-population-small-relational"
