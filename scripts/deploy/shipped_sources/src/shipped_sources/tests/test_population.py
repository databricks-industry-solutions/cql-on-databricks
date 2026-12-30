"""DATA-ENVIRONMENT-LAYOUT, DATA-CONTRACT — a population reshaped to the data contract's frames. No Spark."""
from __future__ import annotations

import pytest

from shipped_sources.environment import data_table
from shipped_sources.population import RESOURCE_TYPES, contract_frames, resource_ddl


def test_every_bound_type_has_a_struct_in_the_model():
    for fhir_type in RESOURCE_TYPES:
        assert resource_ddl(fhir_type).upper().startswith("STRUCT<")


def test_an_unmodeled_type_fails():
    with pytest.raises(ValueError, match="not a modeled FHIR type"):
        resource_ddl("NotAType")


def test_each_type_is_a_relation_in_data_named_for_the_type():
    """DATA-ENVIRONMENT-LAYOUT, BIND-PUBLISHED-VIEW: the relation a run binds by name."""
    assert data_table("c", "MedicationRequest") == "`c`.`data`.`medicationrequest`"


def test_a_population_with_an_unbound_type_fails():
    with pytest.raises(ValueError, match="no table for FHIR types"):
        contract_frames(object(), {"Patient": None, "Spaceship": None})


def test_a_population_without_patients_fails():
    with pytest.raises(ValueError, match="needs Patient rows"):
        contract_frames(object(), {"Condition": None})


def test_every_bound_type_gets_a_frame_and_an_absent_one_is_empty(monkeypatch):
    """DATA-ENVIRONMENT-LAYOUT — a retrieve of any bound type reads a relation that exists, with no rows when the
    population has none of that type."""
    from cql_databricks.compiler import reshape

    empty = []
    spark = type("S", (), {"createDataFrame": lambda _self, rows, schema: empty.append(schema) or ("empty", schema)})()
    monkeypatch.setattr(reshape, "schema_from_ddl", lambda fhir_type, ddl, patient_context: (fhir_type, patient_context))
    monkeypatch.setattr(reshape, "json_frame", lambda spark_, raw, schema, column: (raw, schema, column))
    frames = contract_frames(spark, {"Patient": "patients"})
    assert list(frames) == RESOURCE_TYPES
    assert frames["Patient"] == ("patients", ("Patient", False), "value")
    assert frames["Observation"] == (("empty", "value STRING"), ("Observation", True), "value")
    assert len(empty) == len(RESOURCE_TYPES) - 1
