"""APP-ANALYTICS — the Analytics view's derivations, run on SQLite where the SQL allows it.

Synthetic proportion measure (ExampleMeasure): p1-p6 are in the Initial Population and the Denominator, p6 is
excluded, and the Numerator is true for p1, p2 and p6. Criterion A is true for p1, p2, p3 and p6, Criterion B for
p1, p2, p4 and p6. So among p3, p4, p5 (the open gaps), p3 fails B only, p4 fails A only and p5 fails both.
APP-RATE-BY-STRATUM, APP-COMPARE-DEFINES, APP-FAILURE-COMBINATIONS, APP-MEMBER-LIST, APP-MEMBER-DETAIL,
APP-VALUESET-HITS.
"""
from __future__ import annotations

import json
import re
import sqlite3

import pytest

from cql_databricks.result.insights.analytics import (
    ValueSetRead,
    compare_defines,
    landing_sql,
    member_detail,
    member_list,
    rate_at_risk,
    value_set_hits,
)
from cql_databricks.result.insights.evaluation import MetricsUnavailable
from cql_databricks.result.insights.flow import GateRequest, cohort_flow, combinations_by_stratum
from cql_databricks.result.insights.score import stratified_scores
from closure_fixture import CATALOG, DATA_SOURCE, SELECTION_ID, FixedClosure, library, pinned

MEASURE = "ExampleMeasure"
SCHEMA = "examplemeasure_1_0_0"
MEMBERS = {
    "Initial Population": ["p1", "p2", "p3", "p4", "p5", "p6"],
    "Denominator": ["p1", "p2", "p3", "p4", "p5", "p6"],
    "Denominator Exclusions": ["p6"],
    "Numerator": ["p1", "p2", "p6"],
    "Example Criterion A": ["p1", "p2", "p3", "p6"],
    "Example Criterion B": ["p1", "p2", "p4", "p6"],
}
DECLARED = ["Initial Population", "Denominator", "Denominator Exclusions", "Numerator"]
CRITERIA = [(MEASURE, "Example Criterion A"), (MEASURE, "Example Criterion B")]


def _table(name: str) -> str:
    return name.lower().replace(" ", "_")


CLOSURE = FixedClosure({MEASURE: library(MEASURE, "1.0.0", {
    name: pinned(SCHEMA, _table(name), {"__subject_id": "STRING", name.replace(" ", "_"): "BOOLEAN"})
    for name in MEMBERS})})


def _sqlite():
    """One SQLite table per define, each row a subject the define is true of, read through its catalog name."""
    db = sqlite3.connect(":memory:")
    for name, subjects in MEMBERS.items():
        column = name.replace(" ", "_")
        db.execute(f"CREATE TABLE {_table(name)} (__subject_id TEXT, {column} BOOLEAN)")
        db.executemany(f"INSERT INTO {_table(name)} VALUES (?, 1)", [(s,) for s in subjects])
    prefix = re.compile(rf"`{CATALOG}`\.`{SCHEMA}`\.")
    return lambda sql: db.execute(prefix.sub("", sql)).fetchall()


def _scope(execute=None):
    return dict(library=MEASURE, data_source_id=DATA_SOURCE, eval_id=SELECTION_ID, draft="", closure=CLOSURE,
                results_catalog=CATALOG, execute=execute or _sqlite())


# ── APP-RATE-BY-STRATUM ───────────────────────────────────────────────────────────────────────────────────────

def test_each_stratum_is_scored_by_the_same_cascade_as_the_whole_measure():
    """p1-p3 are in bin X and p4-p6 in Y. X: 2 of 3 met. Y: p6 is excluded, so 0 of p4, p5."""
    db = sqlite3.connect(":memory:")
    for name, subjects in MEMBERS.items():
        db.execute(f"CREATE TABLE {_table(name)} (__subject_id TEXT)")
        db.executemany(f"INSERT INTO {_table(name)} VALUES (?)", [(s,) for s in subjects])
    db.execute("CREATE TABLE bins (__subject_id TEXT, bin TEXT)")
    db.executemany("INSERT INTO bins VALUES (?, ?)", [(f"p{i}", "X" if i <= 3 else "Y") for i in range(1, 7)])
    subjects = {n: f"SELECT DISTINCT __subject_id FROM {_table(n)}" for n in DECLARED}
    got = {s.bin: s.score for s in stratified_scores(
        scoring="proportion", declared=DECLARED, subjects=subjects,
        bins_sql="SELECT __subject_id, bin FROM bins", execute=lambda sql: db.execute(sql).fetchall())}
    assert (got["X"].numerator, got["X"].base) == (2, 3)
    assert (got["Y"].numerator, got["Y"].base, got["Y"].value) == (0, 2, 0.0)


def test_a_continuous_variable_measure_is_not_stratified():
    with pytest.raises(ValueError, match="not stratified"):
        stratified_scores(scoring="continuous-variable", declared=[], subjects={}, bins_sql="", execute=lambda _: [])


# ── APP-COMPARE-DEFINES ───────────────────────────────────────────────────────────────────────────────────────

def test_two_defines_split_into_a_only_both_and_b_only():
    got = compare_defines(**_scope(), a=CRITERIA[0], b=CRITERIA[1])
    assert (got.a_only, got.both, got.b_only, got.within) == (1, 3, 1, None)


def test_a_comparison_within_a_population_counts_inside_it_and_states_its_size():
    got = compare_defines(**_scope(), a=CRITERIA[0], b=(MEASURE, "Numerator"),
                          within=(MEASURE, "Denominator Exclusions"))
    assert (got.a_only, got.both, got.b_only, got.within) == (0, 1, 0, 1)


def test_a_define_the_selection_never_computed_is_named():
    with pytest.raises(MetricsUnavailable, match="Missing Define"):
        compare_defines(**_scope(), a=CRITERIA[0], b=(MEASURE, "Missing Define"))


# ── APP-MEMBER-LIST ───────────────────────────────────────────────────────────────────────────────────────────

def _members(**kw):
    return member_list(**_scope(), scoring="proportion", declared=DECLARED, criteria=CRITERIA, **kw)


def test_the_list_puts_each_patient_where_the_scores_cascade_does_and_open_gaps_first():
    page = _members()
    assert page.total == 6
    assert [(m.id, m.landing) for m in page.members] == [
        ("p3", "not-met"), ("p4", "not-met"), ("p5", "not-met"),
        ("p1", "numerator"), ("p2", "numerator"), ("p6", "excluded")]


def test_each_patient_carries_their_populations_and_the_criteria_they_meet():
    by_id = {m.id: m for m in _members().members}
    assert by_id["p6"].populations == DECLARED
    assert by_id["p5"].populations == ["Initial Population", "Denominator"]
    assert by_id["p3"].criteria == [True, False]
    assert by_id["p5"].criteria == [False, False]


def test_a_landing_filter_and_a_search_narrow_the_page_and_its_total():
    page = _members(landing="not-met", search="4")
    assert (page.total, [m.id for m in page.members]) == (1, ["p4"])


def test_a_page_is_bounded():
    with pytest.raises(ValueError, match="1 to 200"):
        _members(limit=500)
    page = _members(limit=2, offset=2)
    assert (page.total, [m.id for m in page.members]) == (6, ["p5", "p1"])


def test_an_unknown_landing_is_refused():
    with pytest.raises(ValueError, match="landing filter"):
        _members(landing="somewhere")


def test_a_measure_with_no_denominator_lands_on_the_initial_population():
    assert "f_0 = 1" in landing_sql({"Initial Population": "f_0", "Numerator": "f_1"})


# ── APP-MEMBER-DETAIL ─────────────────────────────────────────────────────────────────────────────────────────

LIST_CLOSURE = FixedClosure({MEASURE: library(MEASURE, "1.0.0", {
    "Numerator": pinned(SCHEMA, "numerator", {"__subject_id": "STRING", "Numerator": "BOOLEAN"}),
    "Readings": pinned(SCHEMA, "readings", {"__subject_id": "STRING", "__ordinal": "STRING", "__val": "STRUCT"}),
})})


def test_one_patients_detail_reads_every_located_define_in_one_statement_for_that_patient_only():
    statements = []

    def execute(sql):
        statements.append(sql)
        return [(0, 1, None, json.dumps({"v": True})),
                (1, 1, 3, json.dumps({"v": [{"value": 138}, {"value": 146}]}))]

    got = member_detail(**{**_scope(execute), "closure": LIST_CLOSURE}, subject="p'1",
                        defines=[(MEASURE, "Numerator"), (MEASURE, "Readings"), (MEASURE, "Not Computed")])
    assert len(statements) == 1
    assert statements[0].count("WHERE __subject_id = 'p\\'1'") == 2
    # The list branch reads its inner query's own names: the ordinal is `o` there, never `__ordinal`.
    outer = statements[0].split("UNION ALL")[1].split(" FROM (SELECT ")[0]
    assert "COUNT(DISTINCT o)" in outer and "__ordinal" not in outer
    assert [(v.define, v.met, v.value, v.elements) for v in got] == [
        ("Numerator", True, True, None), ("Readings", True, [{"value": 138}, {"value": 146}], 3)]


# ── APP-FAILURE-COMBINATIONS ──────────────────────────────────────────────────────────────────────────────────

def test_failure_combinations_partition_the_departures_exactly():
    gate = GateRequest(stage="Numerator", stage_library=MEASURE, base="Denominator", base_library=MEASURE,
                       polarity="all-of", criteria=CRITERIA)
    flow = cohort_flow(**_scope(), version="1.0.0", period_start=None, period_end=None, gates=[gate],
                       patient_relation=None)
    g = flow.gates[0]
    assert [(c.failed, c.subjects) for c in g.combinations] == [([0], 1), ([0, 1], 1), ([1], 1)]
    assert sum(c.subjects for c in g.combinations) == g.entered - g.passed


def test_failure_combinations_by_stratum_partition_each_bins_entered_one_statement_per_cut():
    """APP-FAILURE-COMBINATIONS-BY-STRATUM — the gate's own CTEs, cut by the profile's bins; each bin's sets and its
    passed sum to its entered."""
    statements = []

    def execute(sql):
        if sql.startswith("DESCRIBE "):
            return [("resource", "struct<id:string,gender:string,birthDate:string>", None)]
        statements.append(sql)
        # (bin, mask, n): mask 0 passed, 1 failed A only, 3 both.
        return [("female", 0, 2), ("female", 1, 1), ("male", 3, 1), ("male", 0, 1), (None, 2, 1)]

    gate = GateRequest(stage="Numerator", stage_library=MEASURE, base="Denominator", base_library=MEASURE,
                       polarity="all-of", criteria=CRITERIA)
    cuts = combinations_by_stratum(**_scope(execute), gate=gate, patient_relation="`d`.`patient`",
                                   period_start="2026-01-01")
    assert len(statements) == len(cuts) and all("FROM k_0 k LEFT JOIN bins" in s for s in statements)
    female, male, unknown = cuts[0].bins
    assert (female.bin, female.entered, [(c.failed, c.subjects) for c in female.combinations]) == (
        "female", 3, [([0], 1)])
    assert (male.entered, [c.failed for c in male.combinations]) == (2, [[0, 1]])
    assert (unknown.bin, unknown.entered) == ("Unknown", 1)
    with pytest.raises(MetricsUnavailable, match="Patient view"):
        combinations_by_stratum(**_scope(execute), gate=gate, patient_relation=None, period_start=None)


def test_failure_combinations_by_stratum_run_the_gate_on_real_rows():
    """APP-FAILURE-COMBINATIONS-BY-STRATUM — on SQLite, with one bin for everyone: the bin holds the gate's sets."""
    base = _sqlite()

    def execute(sql):
        if sql.startswith("DESCRIBE "):
            return [("patient_id", "string", None), ("resource", "struct<id:string>", None)]
        # SQLite gives STRING numeric affinity, so the key's cast is read as TEXT.
        return base(sql.replace("AS STRING)", "AS TEXT)"))
    db_patients = "(SELECT 'p1' AS patient_id, 'x' AS resource UNION ALL SELECT 'p5', 'x')"
    gate = GateRequest(stage="Numerator", stage_library=MEASURE, base="Denominator", base_library=MEASURE,
                       polarity="all-of", criteria=CRITERIA)
    import cql_databricks.result.insights.flow as flow
    original = flow.subject_cuts
    flow.subject_cuts = lambda _: [("all", "All", "all", "'everyone'", None)]
    try:
        (cut,) = combinations_by_stratum(**_scope(execute), gate=gate, patient_relation=db_patients,
                                         period_start=None)
    finally:
        flow.subject_cuts = original
    # The Denominator is p1-p6; p1, p2, p6 pass. Only p1 and p5 are in the Patient view, so the rest are Unknown.
    by_bin = {b.bin: b for b in cut.bins}
    assert (by_bin["everyone"].entered, [(c.failed, c.subjects) for c in by_bin["everyone"].combinations]) == (
        2, [([0, 1], 1)])
    assert by_bin["Unknown"].entered == 4
    assert sum(b.entered for b in cut.bins) == 6


# ── APP-RATE-AT-RISK ──────────────────────────────────────────────────────────────────────────────────────────

def test_at_risk_counts_the_not_met_whose_every_failed_criterion_reads_a_thin_month():
    """p3 fails B only, p4 A only, p5 both. With B thin, only p3 could cross: p5 also fails A."""
    got = rate_at_risk(**_scope(), scoring="proportion", declared=DECLARED, criteria=CRITERIA, polarity="all-of",
                       risky=[1])
    assert got.to_dict() == {"numerator": 2, "notMet": 3, "atRisk": 1, "base": 5}
    assert rate_at_risk(**_scope(), scoring="proportion", declared=DECLARED, criteria=CRITERIA, polarity="all-of",
                        risky=[0, 1]).at_risk == 3
    assert rate_at_risk(**_scope(), scoring="proportion", declared=DECLARED, criteria=CRITERIA, polarity="all-of",
                        risky=[]).at_risk == 0
    with pytest.raises(ValueError, match="indexes"):
        rate_at_risk(**_scope(), scoring="proportion", declared=DECLARED, criteria=CRITERIA, polarity="all-of",
                     risky=[2])
    with pytest.raises(ValueError, match="proportion"):
        rate_at_risk(**_scope(), scoring="ratio", declared=DECLARED, criteria=CRITERIA, polarity="all-of", risky=[0])


# ── APP-VALUESET-HITS ─────────────────────────────────────────────────────────────────────────────────────────

HTN = ValueSetRead(type="Condition", path="code", name="Essential Hypertension", id="http://example.org/vs/htn")
CKD = ValueSetRead(type="Condition", path="code", name="Kidney Failure", id="http://example.org/vs/ckd")
ICD, SCT, LOCAL = "http://hl7.org/fhir/sid/icd-10-cm", "http://snomed.info/sct", "http://example.org/local"


def _terminology(expansion_rows, shape="struct<coding:array<struct<system:string,code:string>>,text:string>"):
    def execute(sql):
        if sql.startswith("SELECT valueset_id"):
            return expansion_rows
        if sql.startswith("SELECT typeof"):
            return [(shape,)]
        return [(ICD, "I10", "Essential hypertension", 40), (SCT, "59621000", "Essential hypertension", 5),
                (LOCAL, "HTN-1", "HTN, benign", 7), (ICD, "N18.6", "End stage renal disease", 2)]
    return execute


EXPANSION = [(HTN.id, None, ICD, "I10"), (HTN.id, None, SCT, "59621000"), (HTN.id, None, ICD, "I15.0"),
             (CKD.id, None, ICD, "N18.6"), (CKD.id, None, ICD, "N18.5")]


def test_value_set_hits_count_the_codes_the_data_carries_and_the_ones_it_never_does():
    (element,) = value_set_hits(reads=[HTN, CKD, HTN], data={"condition": "`d`.`condition`"},
                                valueset_table="`k`.`valueset`", execute=_terminology(EXPANSION))
    htn, ckd = element.value_sets
    assert [(h.code, h.records) for h in htn.hits] == [("I10", 40), ("59621000", 5)]
    assert (htn.expansion, htn.zero_hit) == (3, 1)
    assert (ckd.expansion, ckd.zero_hit, [h.code for h in ckd.hits]) == (2, 1, ["N18.6"])
    assert element.records == 54
    assert [(s.system, s.records, s.bound) for s in element.systems] == [
        (ICD, 42, True), (LOCAL, 7, False), (SCT, 5, True)]


def test_each_value_set_states_its_code_systems_by_codes_held_and_records_hit():
    """APP-VALUESET-HITS — a value set fed by one of its systems only can mean a missing feed."""
    (element,) = value_set_hits(reads=[HTN], data={"condition": "c"}, valueset_table="v",
                                execute=_terminology(EXPANSION), top=1)
    (htn,) = element.value_sets
    assert [(s.system, s.codes, s.records) for s in htn.systems] == [(ICD, 2, 40), (SCT, 1, 5)]
    # The codes past the first one shown still add up to every hit.
    assert ([h.code for h in htn.hits], htn.other_records) == (["I10"], 5)


def test_an_unpinned_value_set_with_two_versions_fails_as_a_run_would():
    rows = [(HTN.id, "2025", ICD, "I10"), (HTN.id, "2026", ICD, "I10")]
    with pytest.raises(MetricsUnavailable, match="2 versions"):
        value_set_hits(reads=[HTN], data={"condition": "c"}, valueset_table="v", execute=_terminology(rows))


def test_an_element_that_is_not_a_codeable_concept_says_so_and_the_others_stand():
    (element,) = value_set_hits(reads=[HTN], data={"condition": "c"}, valueset_table="v",
                                execute=_terminology(EXPANSION, shape="string"))
    assert element.error == "Condition.code holds string, not a CodeableConcept"
    (missing,) = value_set_hits(reads=[HTN], data={}, valueset_table="v", execute=_terminology(EXPANSION))
    assert missing.error == "the environment has no Condition data table"


def test_a_path_that_is_not_an_element_path_never_reaches_sql():
    with pytest.raises(ValueError, match="not a FHIR element path"):
        value_set_hits(reads=[ValueSetRead(type="Condition", path="code) FROM x --", name="n", id="i")],
                       data={}, valueset_table="v", execute=lambda _: [])


def test_selection_strata_cut_by_the_profiles_cuts_one_statement_per_cut():
    """APP-RATE-BY-STRATUM — sex, age band and the other Patient cuts, over the Patient view, each scored from the cascaded counts."""
    from cql_databricks.result.insights.analytics import selection_strata
    statements = []

    def execute(sql):
        if sql.startswith("DESCRIBE "):
            return [("resource", "struct<id:string,gender:string,birthDate:string>", None)]
        statements.append(sql)
        # (cohort, bin, n): cohorts are Initial Population, Denominator, Exclusions, Numerator, in that order.
        return [(0, "female", 4), (1, "female", 4), (2, "female", 1), (3, "female", 2),
                (0, "male", 2), (1, "male", 2), (3, "male", 1), (0, None, 1), (1, None, 1)]

    cuts = selection_strata(**_scope(execute), scoring="proportion", declared=DECLARED,
                            patient_relation="`d`.`patient`", period_start="2026-01-01")
    assert [c.id for c in cuts][:2] == ["sex", "age"]
    assert len(statements) == len(cuts) and "months_between('2026-01-01'" in statements[1]
    female, male, unknown = cuts[0].bins
    assert (female.bin, female.score.numerator, female.score.base) == ("female", 2, 3)
    assert (male.score.numerator, male.score.base) == (1, 2)
    assert (unknown.bin, unknown.score.numerator, unknown.score.base) == ("Unknown", 0, 1)


def test_selection_strata_run_their_cuts_together_on_a_warehouse_session():
    """RUN-CLIENT-SESSION-REUSE — every cut reads the same relations and none needs another's answer, so on a
    warehouse session the cuts run side by side in one round, after the Patient view's columns, and score as they
    do one at a time."""
    from cql_databricks.result.insights.analytics import selection_strata
    rounds = []

    def rows(sql):
        if sql.startswith("DESCRIBE "):
            return [("resource", "struct<id:string,gender:string,birthDate:string>", None)]
        return [(0, "female", 4), (1, "female", 4), (3, "female", 2), (0, "male", 2), (1, "male", 2)]

    class Together:
        def __call__(self, sql):
            return rows(sql)

        def together(self, statements):
            rounds.append(list(statements))
            return [rows(sql) for sql in statements]

    def cut(execute):
        return selection_strata(**_scope(execute), scoring="proportion", declared=DECLARED,
                                patient_relation="`d`.`patient`", period_start="2026-01-01")

    together, alone = cut(Together()), cut(rows)
    [statements] = rounds
    assert len(statements) == len(together) and not any(sql.startswith("DESCRIBE ") for sql in statements)
    assert [c.to_dict() for c in together] == [c.to_dict() for c in alone]
