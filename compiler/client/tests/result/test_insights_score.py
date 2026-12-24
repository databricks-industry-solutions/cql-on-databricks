"""RUN-CLIENT-MEASURE-SCORE, SPEC-POPULATION-CASCADE — the score is the one figure that is cascaded.

The cascade SQL runs on sqlite, as `test_insights_metrics.py` runs it. Synthetic diabetes measure:
p1-p5 have diabetes (Initial Population, Denominator), p5 is in hospice (Denominator Exclusions), and the
Numerator define, "HbA1c > 9% or missing", is true for p1, p2, p5 and the non-diabetic p6-p9.
"""
from __future__ import annotations

import sqlite3

import pytest

from cql_databricks.compiler.providers import ObservedPopulation
from cql_databricks.result.insights.evaluation import MetricsUnavailable
from cql_databricks.result.insights.score import (
    MeasureObservation,
    ObservationValues,
    measure_score,
    observation_values,
    observed_populations,
    parse_observation,
    parse_scoring,
    subjects_sql,
)

DIABETES = {
    "Initial Population": ["p1", "p2", "p3", "p4", "p5"],
    "Denominator": ["p1", "p2", "p3", "p4", "p5"],
    "Denominator Exclusions": ["p5", "p9"],
    "Numerator": ["p1", "p2", "p5", "p6", "p7", "p8", "p9"],
}


def _sqlite(tables: dict[str, list[str]]):
    db = sqlite3.connect(":memory:")
    names = {}
    for i, (population, subjects) in enumerate(tables.items()):
        names[population] = f"t{i}"
        db.execute(f"CREATE TABLE t{i} (__subject_id TEXT)")
        db.executemany(f"INSERT INTO t{i} VALUES (?)", [(s,) for s in subjects])
    subjects = {p: f"SELECT DISTINCT __subject_id FROM {t} WHERE __subject_id IS NOT NULL" for p, t in names.items()}
    return subjects, lambda sql: db.execute(sql).fetchall()


def test_a_proportion_counts_the_numerator_inside_the_denominator_less_exclusions():
    """The raw Numerator (7) outnumbers the Denominator (5); the score counts p1 and p2 of p1-p4."""
    subjects, execute = _sqlite(DIABETES)
    score = measure_score(scoring="proportion", declared=DIABETES, subjects=subjects, execute=execute)
    assert (score.kind, score.numerator, score.base, score.value) == ("rate", 2, 4, 0.5)


def test_removing_an_exclusion_changes_the_score_though_the_numerator_define_is_unchanged():
    """The experiment case: drop the exclusion criterion. The Numerator define's own result is the same;
    the score now counts p5 in both the numerator and the base."""
    tables = {**DIABETES, "Denominator Exclusions": []}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="proportion", declared=tables, subjects=subjects, execute=execute)
    assert (score.numerator, score.base) == (3, 5)


def test_an_exception_is_removed_only_outside_the_numerator():
    tables = {**DIABETES, "Denominator Exceptions": ["p1", "p3"]}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="proportion", declared=tables, subjects=subjects, execute=execute)
    # p3 is an exception and leaves the base; p1 met the Numerator, so its exception does not remove it.
    assert (score.numerator, score.base) == (2, 3)


def test_a_proportion_with_no_denominator_takes_the_initial_population():
    tables = {"Initial Population": ["p1", "p2"], "Numerator": ["p1", "p9"]}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="proportion", declared=tables, subjects=subjects, execute=execute)
    assert (score.numerator, score.base) == (1, 2)


def test_an_empty_base_states_no_rate():
    tables = {"Initial Population": [], "Numerator": ["p1"]}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="proportion", declared=tables, subjects=subjects, execute=execute)
    assert (score.base, score.value) == (0, None)


def test_a_ratio_removes_each_side_s_exclusions():
    tables = {"Initial Population": ["p1", "p2", "p3", "p4"], "Denominator": ["p1", "p2", "p3"],
              "Denominator Exclusions": ["p3"], "Numerator": ["p1", "p4", "p9"], "Numerator Exclusions": ["p4"]}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="ratio", declared=tables, subjects=subjects, execute=execute)
    assert (score.kind, score.numerator, score.base) == ("ratio", 1, 2)


def test_a_cohort_reports_its_initial_population():
    tables = {"Initial Population": ["p1", "p1", "p2"]}
    subjects, execute = _sqlite(tables)
    score = measure_score(scoring="cohort", declared=tables, subjects=subjects, execute=execute)
    assert (score.kind, score.numerator) == ("count", 2)


def test_continuous_variable_with_no_declared_observation_is_stated_unsupported_not_approximated():
    score = measure_score(scoring="continuous-variable", declared=["Initial Population"], subjects={},
                          execute=lambda sql: pytest.fail("nothing to count"))
    assert score.kind == "unsupported" and score.value is None


def test_a_declared_population_with_no_result_raises():
    subjects, execute = _sqlite(DIABETES)
    del subjects["Denominator Exclusions"]
    with pytest.raises(MetricsUnavailable, match="Denominator Exclusions"):
        measure_score(scoring="proportion", declared=DIABETES, subjects=subjects, execute=execute)


def test_an_undeclared_scoring_is_refused():
    with pytest.raises(ValueError, match="declared scoring"):
        measure_score(scoring=None, declared=DIABETES, subjects={}, execute=lambda sql: [])


def test_scoring_is_read_from_the_measure_resource():
    coded = {"scoring": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/measure-scoring",
                                     "code": "proportion"}]}}
    assert parse_scoring(coded) == "proportion"
    assert parse_scoring({"scoring": {"text": "Proportion measure"}}) is None
    assert parse_scoring(None) is None


def test_the_met_predicate_follows_the_value_type():
    assert "CASE WHEN `__val` THEN" in subjects_sql("t", {"__subject_id": "string", "__val": "boolean"})
    assert "size(`__val`) > 0" in subjects_sql("t", {"__subject_id": "string", "__val": "array<string>"})


# RUN-CLIENT-MEASURE-SCORE, BUILD-CLIENT-OBSERVATION — continuous-variable. Patient-based: p1-p4 are in the Initial
# Population and the Measure Population, p4 is in the Measure Population Exclusions, p5 is only in the Initial
# Population. Each patient's observation is one value; p3's is null.
CV_PATIENTS = {
    "Initial Population": ["p1", "p2", "p3", "p4", "p5"],
    "Measure Population": ["p1", "p2", "p3", "p4"],
    "Measure Population Exclusions": ["p4"],
}
CV_VALUES = [("p1", 10), ("p2", 30), ("p3", None), ("p4", 500), ("p5", 700), ("p9", 900)]


class _Median:
    """sqlite has no ``percentile``: the median the warehouse's ``percentile(v, 0.5)`` computes."""

    def __init__(self):
        self.values = []

    def step(self, value, _fraction):
        if value is not None:
            self.values.append(value)

    def finalize(self):
        v = sorted(self.values)
        if not v:
            return None
        mid = len(v) // 2
        return v[mid] if len(v) % 2 else (v[mid - 1] + v[mid]) / 2


def _cv_sqlite(tables, values):
    db = sqlite3.connect(":memory:")
    db.create_aggregate("percentile", 2, _Median)
    names = {}
    for i, (population, subjects) in enumerate(tables.items()):
        names[population] = f"t{i}"
        db.execute(f"CREATE TABLE t{i} (__subject_id TEXT)")
        db.executemany(f"INSERT INTO t{i} VALUES (?)", [(x,) for x in subjects])
    db.execute("CREATE TABLE obs (__subject_id TEXT, __value REAL)")
    db.executemany("INSERT INTO obs VALUES (?, ?)", values)
    subjects = {p: f"SELECT DISTINCT __subject_id FROM {t} WHERE __subject_id IS NOT NULL" for p, t in names.items()}
    return subjects, lambda sql: db.execute(sql).fetchall()


@pytest.mark.parametrize("method, expected", [
    ("count", 2), ("sum", 40), ("average", 20), ("median", 20), ("minimum", 10), ("maximum", 30)])
def test_a_patient_based_observation_is_combined_over_the_cascaded_members_by_each_method(method, expected):
    """p1 and p2 count: p3's value is null, p4 is excluded, p5 is outside the Measure Population, p9 is in none."""
    subjects, execute = _cv_sqlite(CV_PATIENTS, CV_VALUES)
    score = measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                          observation=MeasureObservation("Obs", method),
                          values=ObservationValues(sql="SELECT __subject_id, __value FROM obs", episode=False))
    assert (score.kind, score.aggregate, score.base, score.value) == ("observation", method, 2, expected)
    assert score.to_dict()["aggregate"] == method


def test_an_episode_based_observation_keeps_a_patient_with_an_excluded_member():
    """The built define already left out the excluded visits, so p4's remaining visit counts, and p1's two equal
    values both count. The median of {10, 10, 30, 500} is 20."""
    subjects, execute = _cv_sqlite(CV_PATIENTS, [("p1", 10), ("p1", 10), ("p2", 30), ("p4", 500), ("p5", 700)])
    score = measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                          observation=MeasureObservation("Obs", "median"),
                          values=ObservationValues(sql="SELECT __subject_id, __value FROM obs", episode=True))
    assert (score.base, score.value) == (4, 20)


def test_an_observation_over_no_member_has_no_value_and_counts_zero():
    subjects, execute = _cv_sqlite(CV_PATIENTS, [])
    values = ObservationValues(sql="SELECT __subject_id, __value FROM obs", episode=False)
    average = measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                            observation=MeasureObservation("Obs", "average"), values=values)
    count = measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                          observation=MeasureObservation("Obs", "count"), values=values)
    assert (average.base, average.value, count.value) == (0, None, 0)


def test_a_declared_observation_with_no_result_raises():
    subjects, execute = _cv_sqlite(CV_PATIENTS, [])
    with pytest.raises(MetricsUnavailable, match="run it as a target"):
        measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                      observation=MeasureObservation("Obs", "sum"))
    del subjects["Measure Population"]
    with pytest.raises(MetricsUnavailable, match="Measure Population"):
        measure_score(scoring="continuous-variable", declared=CV_PATIENTS, subjects=subjects, execute=execute,
                      observation=MeasureObservation("Obs", "sum"),
                      values=ObservationValues(sql="SELECT __subject_id, __value FROM obs", episode=False))


def test_an_unknown_aggregate_method_is_refused():
    with pytest.raises(ValueError, match="aggregate method"):
        MeasureObservation("Obs", "mode")


def _measure(population_extensions):
    return {"group": [{"population": [
        {"code": {"coding": [{"code": "initial-population"}]}, "criteria": {"expression": "Initial Population"}},
        {"code": {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/measure-population",
                              "code": "measure-observation"}]},
         "criteria": {"language": "text/cql-identifier", "expression": "Minutes To First Glucose"},
         "extension": population_extensions}]}]}


def test_the_observation_and_its_aggregate_method_are_read_from_the_measure_resource():
    method = {"url": "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-aggregateMethod",
              "valueCode": "median"}
    assert parse_observation(_measure([method])) == MeasureObservation("Minutes To First Glucose", "median")
    assert parse_observation(_measure([])) is None
    assert parse_observation(_measure([{**method, "valueCode": "mode"}])) is None
    assert parse_observation({"group": [{"population": []}]}) is None
    assert parse_observation(None) is None


def _ratio_measure(denominator_ref="Denominator_1", exclusions=True):
    def population(pid, code, expression, extensions=()):
        return {"id": pid, "code": {"coding": [{"code": code}]}, "criteria": {"expression": expression},
                "extension": list(extensions)}

    def ref(target):
        return {"url": "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-criteriaReference",
                "valueString": target}

    return {"group": [{"population": [
        population("Denominator_1", "denominator", "Denominator"),
        *([population("DenominatorExclusion_1", "denominator-exclusion", "Denominator Exclusions")]
          if exclusions else []),
        population("Numerator_1", "numerator", "Numerator"),
        population("Obs_1", "measure-observation", "Denominator Observation", [ref(denominator_ref)]),
        population("Obs_2", "measure-observation", "Numerator Observation", [ref("Numerator_1")]),
        population("Obs_3", "measure-observation", "Unreferenced Observation")]}]}


def test_each_observation_observes_the_population_its_criteria_reference_names():
    """BUILD-CLIENT-OBSERVATION — a ratio measure's observations observe its Denominator and its Numerator."""
    assert observed_populations(_ratio_measure()) == {
        "Denominator Observation": ObservedPopulation("Denominator", "Denominator Exclusions"),
        "Numerator Observation": ObservedPopulation("Numerator")}
    assert observed_populations(_ratio_measure(exclusions=False))["Denominator Observation"] == \
        ObservedPopulation("Denominator")
    assert observed_populations(None) == {}
    with pytest.raises(ValueError, match="names no population"):
        observed_populations(_ratio_measure(denominator_ref="Nowhere_1"))


def test_observation_values_read_one_value_or_explode_a_list_per_patient():
    patient = observation_values("t", {"__subject_id": "string", "Obs": "int"})
    assert not patient.episode
    assert patient.sql == "SELECT DISTINCT __subject_id, `Obs` AS __value FROM t"
    episode = observation_values("t", {"__subject_id": "string", "__val": "array<decimal(28,8)>"})
    assert episode.episode
    assert episode.sql == ("SELECT __subject_id, explode(__value) AS __value FROM "
                           "(SELECT DISTINCT __subject_id, `__val` AS __value FROM t)")


def test_observation_values_that_are_not_numbers_or_have_no_member_key_are_refused():
    with pytest.raises(MetricsUnavailable, match="numeric"):
        observation_values("t", {"__subject_id": "string", "Obs": "struct<value:decimal(28,8),unit:string>"})
    with pytest.raises(MetricsUnavailable, match="cannot be told apart"):
        observation_values("t", {"__subject_id": "string", "__ordinal": "int", "__val": "int"})
