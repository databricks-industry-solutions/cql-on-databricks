"""APP-DATA-FITNESS, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING — what a data table holds, the measure's date reads,
the data's fitness, one patient's records and where one patient's values sit.

The data tables hold FHIR structs, which SQLite has no type for, so fitness and the timeline run against a warehouse
stand-in that answers each statement by its shape and records it. Standing reads result tables only, so it runs on
SQLite. All data is synthetic.
"""
from __future__ import annotations

import json
import re
import sqlite3

import pytest

from cql_databricks.result.insights.analytics import ValueSetRead
from cql_databricks.result.insights.fitness import TypeRead, data_fitness, month_span
from cql_databricks.result.insights.journey import (RecordRead, StandingRequest, member_standing,
                                                    member_timeline)
from cql_databricks.result.insights.shapes import DateRead, date_sql, struct_fields
from closure_fixture import CATALOG, DATA_SOURCE, SELECTION_ID, FixedClosure, library, pinned

OBSERVATION = ("struct<resourceType:string,id:string,status:string,"
               "code:struct<coding:array<struct<system:string,code:string,display:string>>,text:string>,"
               "effectiveDateTime:string,effectivePeriod:struct<start:string,end:string>,"
               "valueQuantity:struct<value:double,unit:string>,component:array<struct<code:string>>,"
               "basedOn:array<struct<reference:string,display:string>>>")
EFFECTIVE = DateRead(path="effective", types=("dateTime", "Period", "Timing", "instant"))


def test_a_struct_type_names_its_own_fields_with_their_types():
    got = struct_fields(OBSERVATION)
    assert list(got)[:3] == ["resourceType", "id", "status"]
    assert got["effectivePeriod"] == "struct<start:string,end:string>"
    assert struct_fields("array<int>") == {}


def test_a_date_read_names_each_choice_column_the_cql_reads_it_as_and_a_period_by_its_start():
    sql = date_sql([EFFECTIVE], struct_fields(OBSERVATION))
    assert sql == ("coalesce(substr(resource.`effectiveDateTime`, 1, 10), "
                   "substr(resource.`effectivePeriod`.`start`, 1, 10))")
    assert date_sql([DateRead(path="issued", types=("instant",))], struct_fields(OBSERVATION)) is None
    assert date_sql([DateRead(path="effective; DROP", types=("dateTime",))], struct_fields(OBSERVATION)) is None


def test_the_month_grid_ends_with_the_periods_last_month():
    assert month_span("2026-12-31", 3) == ["2026-10", "2026-11", "2026-12"]
    with pytest.raises(ValueError, match="1 to 60"):
        month_span("2026-12-31", 0)


class Warehouse:
    """Answers each statement by its shape, and keeps every statement it was sent."""

    def __init__(self, answers):
        self.answers, self.sent = answers, []

    def __call__(self, sql):
        self.sent.append(sql)
        for pattern, rows in self.answers:
            if re.search(pattern, sql, re.S):
                return rows
        raise AssertionError(f"unexpected statement: {sql}")


DATA = {"observation": "env.data.observation"}
DESCRIBED = [("patient_id", "string", None), ("resource", OBSERVATION, None)]


def test_fitness_counts_records_by_month_the_fill_of_each_read_element_and_the_history_the_logic_needs():
    wh = Warehouse([
        (r"typeof\(resource\)", [(OBSERVATION,)]),
        (r"^DESCRIBE", DESCRIBED),
        (r"substr\(.*, 1, 7\) AS m", [("2026-11", 40), ("2026-12", 12)]),
        (r"MIN\(first\)|first <=", [(30, 18)]),
        (r"^SELECT COUNT\(\*\), SUM", [(100, 90, 0, 100, "2019-03-01", "2026-12-20", 0)]),
    ])
    types, history = data_fitness(
        reads=[TypeRead(type="Observation", elements=("code", "value", "status", "bodySite"), dates=(EFFECTIVE,))],
        data=DATA, period_end="2026-12-31", months=3, reaches="2017-01-01", execute=wh)
    obs = types[0]
    assert (obs.records, obs.earliest, obs.latest, obs.dated_by) == (100, "2019-03-01", "2026-12-20", ["effective"])
    assert obs.months == [("2026-10", 0), ("2026-11", 40), ("2026-12", 12)]
    assert [(e.path, e.filled, e.absent) for e in obs.elements] == [
        ("code", 90, False), ("value", 0, False), ("status", 100, False), ("bodySite", 0, True)]
    assert (history.reaches, history.patients, history.covered) == ("2017-01-01", 30, 18)
    # A choice element is full when any of its columns is: value reads valueQuantity.
    counted = next(sql for sql in wh.sent if sql.startswith("SELECT COUNT(*), SUM"))
    assert "resource.`valueQuantity` IS NOT NULL" in counted
    # The history check keys by patient_id and compares as ISO text.
    assert "patient_id AS p" in wh.sent[-1] and "first <= '2017-01-01'" in wh.sent[-1]


def test_a_type_with_no_table_is_named_and_the_others_stand():
    types, history = data_fitness(reads=[TypeRead(type="Encounter", elements=("period",), dates=())],
                                  data=DATA, period_end="2026-12-31", months=2, reaches=None,
                                  execute=Warehouse([]))
    assert types[0].error == "the environment has no Encounter data table" and history is None


def test_fitness_refuses_an_element_path_that_is_not_a_path():
    with pytest.raises(ValueError, match="not a FHIR element path"):
        data_fitness(reads=[TypeRead(type="Observation", elements=("code) OR (1=1",), dates=())], data=DATA,
                     period_end="2026-12-31", months=2, reaches=None, execute=Warehouse([]))


MEASURE = "ExampleMeasure"
SCHEMA = "examplemeasure_1_0_0"


def _closure(relations):
    return FixedClosure({MEASURE: library(MEASURE, "1.0.0", relations)})


def test_the_timeline_dates_codes_and_marks_each_record_by_value_set_and_by_the_defines_that_kept_it():
    readings = pinned(SCHEMA, "readings", {"__subject_id": "STRING",
                                           "Readings": "array<struct<resourceType:string,id:string>>"})
    wh = Warehouse([
        (r"explode\(`Readings`\)", [(0, "Observation", "o1")]),
        (r"FROM env\.vs", [("http://example.org/vs/bp", None, "http://loinc.org", "8480-6")]),
        (r"typeof\(resource\)", [(OBSERVATION,)]),
        (r"^DESCRIBE", DESCRIBED),
        (r"^SELECT COUNT\(\*\) FROM env\.data\.observation", [(2,)]),
        (r"^SELECT resource\.`id`", [
            ("o1", "2026-11-02", "2026-11-02", json.dumps([{"system": "http://loinc.org", "code": "8480-6"}]),
             json.dumps(["ServiceRequest/sr1"])),
            ("o2", "2026-03-09", None, json.dumps([{"system": "http://loinc.org", "code": "1-1"}]), None)]),
    ])
    got = member_timeline(
        library=MEASURE, data_source_id=DATA_SOURCE, eval_id=SELECTION_ID, draft="",
        closure=_closure({"Readings": readings}), results_catalog=CATALOG, execute=wh, subject="pt-1",
        reads=[RecordRead(type="Observation", dates=(EFFECTIVE,), code_path="code", value_sets=(
            ValueSetRead(type="Observation", path="code", name="Systolic", id="http://example.org/vs/bp"),))],
        defines=[(MEASURE, "Readings"), (MEASURE, "Never Computed")], data=DATA, valueset_table="env.vs")
    obs = got[0]
    assert obs.total == 2 and obs.dated
    kept, other = obs.records
    assert (kept.id, kept.date, kept.value_sets, kept.defines) == ("o1", "2026-11-02", ["Systolic"],
                                                                   [(MEASURE, "Readings")])
    assert (other.id, other.value_sets, other.defines) == ("o2", [], [])
    # APP-PATIENT-CARE-PLAN — a record names the requests it is based on, by the data's own references.
    assert (kept.based_on, other.based_on) == (["ServiceRequest/sr1"], [])
    assert "transform(resource.`basedOn`, r -> r.reference)" in wh.sent[-1]
    # The patient id is a literal in the body of the statement, never part of a name.
    assert "CAST(patient_id AS STRING) = 'pt-1'" in wh.sent[-1]


def _standing_db():
    db = sqlite3.connect(":memory:")
    db.execute("CREATE TABLE initial_population (__subject_id TEXT, v BOOLEAN)")
    db.executemany("INSERT INTO initial_population VALUES (?, 1)", [(f"p{i}",) for i in range(1, 6)])
    db.execute("CREATE TABLE systolic (__subject_id TEXT, Systolic REAL)")
    db.executemany("INSERT INTO systolic VALUES (?, ?)",
                   [("p1", 120), ("p2", 130), ("p3", 130), ("p4", 150), ("p9", 200)])
    db.execute("CREATE TABLE readings (__subject_id TEXT, __ordinal INTEGER, Readings TEXT)")
    db.executemany("INSERT INTO readings VALUES (?, ?, 'x')", [("p1", 1), ("p1", 2), ("p2", 1)])
    prefix = re.compile(rf"`{CATALOG}`\.`{SCHEMA}`\.")
    return lambda sql: db.execute(prefix.sub("", sql)).fetchall()


def test_standing_ranks_the_patient_among_initial_population_patients_with_a_value():
    closure = _closure({
        "Initial Population": pinned(SCHEMA, "initial_population", {"__subject_id": "STRING", "v": "BOOLEAN"}),
        "Systolic": pinned(SCHEMA, "systolic", {"__subject_id": "STRING", "Systolic": "DOUBLE"}),
        "Readings": pinned(SCHEMA, "readings", {"__subject_id": "STRING", "__ordinal": "INT", "Readings": "STRING"}),
    })
    got = {s.define: s for s in member_standing(
        library=MEASURE, data_source_id=DATA_SOURCE, eval_id=SELECTION_ID, draft="", closure=closure,
        results_catalog=CATALOG, execute=_standing_db(), subject="p2",
        defines=[StandingRequest(MEASURE, "Systolic", "number"), StandingRequest(MEASURE, "Readings", "count"),
                 StandingRequest(MEASURE, "Not Computed", "number")])}
    systolic = got["Systolic"]
    # p9 is outside the Initial Population, so 4 patients: 120, 130, 130, 150. p2 has 130.
    assert (systolic.value, systolic.patients, systolic.below, systolic.equal) == (130.0, 4, 1, 2)
    assert (systolic.low, systolic.high, sum(systolic.bins)) == (120.0, 150.0, 4)
    # Every Initial Population patient has a length: p3, p4 and p5 have no readings, so 0.
    assert (got["Readings"].value, got["Readings"].patients, got["Readings"].below) == (1.0, 5, 3)
    assert "Not Computed" not in got


def test_standing_refuses_a_kind_it_cannot_rank():
    with pytest.raises(ValueError, match="number"):
        member_standing(library=MEASURE, data_source_id=DATA_SOURCE, eval_id=SELECTION_ID, draft="",
                        closure=_closure({}), results_catalog=CATALOG, execute=lambda _: [], subject="p1",
                        defines=[StandingRequest(MEASURE, "X", "text")])
