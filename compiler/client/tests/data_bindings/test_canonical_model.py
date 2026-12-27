"""DATA-CANONICAL-MODEL, DATA-CANONICAL-PROMOTE, DATA-CANONICAL-PROJECTION: reading a canonical model, the SQL that
builds its tables and views, and the example model. Offline. Every ViewDefinition and model here is synthetic."""
from __future__ import annotations

import json
from pathlib import Path

import pytest
from pyspark.sql.types import ArrayType, StringType, StructField, StructType

from cql_databricks.data_bindings.view_definitions import (CanonicalModelError, ViewDefinitionUnsupported,
                                                           fhir_view_sql, forward_sql, projection_sql,
                                                           read_canonical_model, read_view_definition, table_sql)

EXAMPLE = Path(__file__).resolve().parents[4] / "examples" / "canonical"
#: The compiler's FHIR model, as the deploy ships it: every type it models.
MODELS = json.loads((Path(__file__).resolve().parents[4] / "scripts" / "deploy" / "shipped_sources" / "src" /
                     "shipped_sources" / "resource-schemas.json").read_text())


def s(**fields):
    return StructType([StructField(k, v) for k, v in fields.items()])


CODING = s(system=StringType(), code=StringType())
CONDITION = s(resourceType=StringType(), id=StringType(), subject=s(reference=StringType()),
              code=s(coding=ArrayType(CODING)), onsetDateTime=StringType(),
              onsetPeriod=s(start=StringType(), end=StringType()))
KEYS = [{"name": "id", "path": "getResourceKey()"}, {"name": "patient_id", "path": "subject.getReferenceKey(Patient)"}]
START = [{"name": "onset_datetime", "path": "onset.ofType(dateTime)",
          "tag": [{"name": "canonical/column", "value": "start"}, {"name": "ansi/type", "value": "TIMESTAMP"}]},
         {"name": "onset_period_start", "path": "onset.ofType(Period).start",
          "tag": [{"name": "canonical/column", "value": "start"}, {"name": "ansi/type", "value": "TIMESTAMP"}]}]
CODINGS = [{"column": KEYS[:1] + [{"name": "element", "path": "'code'"}]},
           {"forEach": "code.coding", "column": [{"name": "system", "path": "system"}, {"name": "code", "path": "code"}]}]


def view(name, select, **extra):
    return {"resourceType": "ViewDefinition", "name": name, "resource": "Condition", "select": select, **extra}


def model(tmp_path, tables, views):
    for name, v in views.items():
        (tmp_path / name).write_text(json.dumps(v))
    (tmp_path / "model.json").write_text(json.dumps({"name": "m", "tables": tables}))
    return tmp_path


def one_table(tmp_path, select, **extra):
    return model(tmp_path, [{"name": "condition", "resource": "Condition", "viewDefinitions": ["c.json"]}],
                 {"c.json": view("c", select, **extra)})


def test_columns_that_share_a_name_are_one_column_first_non_empty_first(tmp_path):
    m = read_canonical_model(one_table(tmp_path, [{"column": KEYS + START}]))
    t = m.table("condition")
    assert [(c.name, c.sources, c.type) for c in t.columns] == [
        ("id", ("id",), None), ("patient_id", ("patient_id",), None),
        ("start", ("onset_datetime", "onset_period_start"), "TIMESTAMP")]
    sql = table_sql(t, fhir={"Condition": "c.s.condition"}, structs={"Condition": CONDITION})
    assert "CAST(coalesce(`v`.`onset_datetime`, `v`.`onset_period_start`) AS TIMESTAMP) AS `start`" in sql
    assert "'fhir' AS `data_source`, `v`.`resource` AS `resource`" in sql
    assert "`r`.`resource` AS `resource`" in sql


def test_a_resource_table_drops_no_row(tmp_path):
    with pytest.raises(CanonicalModelError, match="drops no row"):
        read_canonical_model(one_table(tmp_path, [{"column": KEYS}], where=[{"path": "onset.exists()"}]))


def test_a_resource_table_has_one_row_per_resource(tmp_path):
    with pytest.raises(CanonicalModelError, match="one row per resource"):
        read_canonical_model(one_table(tmp_path, [{"column": KEYS}, {"forEach": "code.coding",
                                                                     "column": [{"name": "c", "path": "code"}]}]))


def test_a_resource_table_is_keyed_by_its_resource_key(tmp_path):
    with pytest.raises(CanonicalModelError, match="keyed by id"):
        read_canonical_model(one_table(tmp_path, [{"column": [{"name": "id", "path": "code.coding.first().code"}]}]))


def test_the_builders_own_columns_are_reserved(tmp_path):
    with pytest.raises(CanonicalModelError, match="the builder's own"):
        read_canonical_model(one_table(tmp_path, [{"column": KEYS + [{"name": "resource", "path": "code"}]}]))


def test_columns_that_feed_one_column_share_a_type(tmp_path):
    other = [dict(START[0]), dict(START[1], tag=[{"name": "canonical/column", "value": "start"},
                                                 {"name": "ansi/type", "value": "DATE"}])]
    with pytest.raises(CanonicalModelError, match="give them one ansi/type"):
        read_canonical_model(one_table(tmp_path, [{"column": KEYS + other}]))


def test_an_ansi_type_the_builder_does_not_cast_to(tmp_path):
    odd = [{"name": "start", "path": "onset.ofType(dateTime)", "tag": [{"name": "ansi/type", "value": "INTERVAL"}]}]
    with pytest.raises(CanonicalModelError, match="INTERVAL"):
        read_canonical_model(one_table(tmp_path, [{"column": KEYS + odd}]))


def test_a_child_table_unions_views_with_the_same_columns(tmp_path):
    root = model(tmp_path, [{"name": "coding", "viewDefinitions": ["a.json", "b.json"]}],
                 {"a.json": view("a", CODINGS), "b.json": view("b", CODINGS)})
    t = read_canonical_model(root).table("coding")
    assert not t.keeps_resource
    sql = table_sql(t, fhir={"Condition": "c.s.condition"}, structs={"Condition": CONDITION})
    assert sql.count(" UNION ALL ") == 1 and "AS `resource`" not in sql


def test_a_child_table_refuses_views_whose_columns_differ(tmp_path):
    other = [CODINGS[0], {"forEach": "code.coding", "column": [{"name": "code", "path": "code"}]}]
    root = model(tmp_path, [{"name": "coding", "viewDefinitions": ["a.json", "b.json"]}],
                 {"a.json": view("a", CODINGS), "b.json": view("b", other)})
    with pytest.raises(CanonicalModelError, match="whose columns differ"):
        read_canonical_model(root)


def test_a_table_names_files_in_the_folder(tmp_path):
    root = model(tmp_path, [{"name": "condition", "resource": "Condition", "viewDefinitions": ["x.json"]}], {})
    with pytest.raises(CanonicalModelError, match="not in the model's folder"):
        read_canonical_model(root)


def test_one_resource_table_per_type(tmp_path):
    root = model(tmp_path, [{"name": "a", "resource": "Condition", "viewDefinitions": ["c.json"]},
                            {"name": "b", "resource": "Condition", "viewDefinitions": ["c.json"]}],
                 {"c.json": view("c", [{"column": KEYS}])})
    with pytest.raises(CanonicalModelError, match="two resource tables hold Condition"):
        read_canonical_model(root)


def test_the_fhir_view_is_the_data_contract(tmp_path):
    t = read_canonical_model(one_table(tmp_path, [{"column": KEYS}])).table("condition")
    assert fhir_view_sql(t, canonical="c.canon") == "SELECT `patient_id`, `resource` FROM `c`.`canon`.`condition`"


def test_a_projection_names_the_canonical_schema_by_its_placeholder():
    assert projection_sql("SELECT id FROM {canonical}.patient", canonical="c.canon") == \
        "SELECT id FROM `c`.`canon`.patient"
    with pytest.raises(CanonicalModelError, match="through {canonical}"):
        projection_sql("SELECT id FROM c.canon.patient", canonical="c.canon")


def test_forward_keeps_the_resource_when_asked():
    v = read_view_definition(view("c", [{"column": KEYS}]))
    assert "`r`.`resource` AS `resource`" not in forward_sql(v, relation="t", struct=CONDITION)
    assert forward_sql(v, relation="t", struct=CONDITION, keep_resource=True).startswith(
        "SELECT `r`.`resource` AS `resource`, ")


def test_the_reader_keeps_column_tags():
    v = read_view_definition(view("c", [{"column": KEYS + START}]))
    c = v.columns()[2]
    assert c.tag("canonical/column") == "start" and c.tag("ansi/type") == "TIMESTAMP" and c.tag("other") is None
    with pytest.raises(ViewDefinitionUnsupported, match="a tag without a name and a value"):
        read_view_definition(view("c", [{"column": [dict(KEYS[0], tag=[{"name": "x"}])]}]))


def test_the_example_model():
    m = read_canonical_model(EXAMPLE)
    assert [t.name for t in m.resource_tables()] == [
        "patient", "encounter", "condition", "observation", "procedure", "immunization", "medication_request",
        "medication", "service_request", "device_request", "coverage", "adverse_event", "allergy_intolerance",
        "claim", "communication", "device", "diagnostic_report", "location", "medication_administration",
        "medication_dispense", "medication_statement", "organization", "practitioner", "specimen", "task"]
    assert [t.name for t in m.tables if not t.keeps_resource] == ["coding", "observation_component"]
    # Every concrete type the compiler models has a table.
    assert {v.resource for t in m.resource_tables() for v in t.views} == {
        t for t, s in MODELS.items() if s.get("modeled") and t not in ("Resource", "DomainResource")}
    patientless = {"medication", "location", "organization", "practitioner"}
    for t in m.resource_tables():
        names = {c.name for c in t.columns}
        # These four belong to no patient; every other table is a patient's record.
        assert {"id", "profile"} | ({"patient_id"} if t.name not in patientless else set()) <= names, t.name
        assert t.name not in patientless or "patient_id" not in names
        assert all(c.type == "TIMESTAMP" for c in t.columns if c.name in ("start", "end", "recorded")), t.name
    projections = sorted((EXAMPLE / "projections").rglob("*.sql"))
    assert len(projections) == 15
    assert all("{canonical}" in p.read_text() for p in projections)
