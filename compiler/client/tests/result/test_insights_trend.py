"""APP-ROLLING-WINDOWS, APP-RATE-MOVEMENT — the windows a sweep runs, and who moved between two windows, on SQLite.

Synthetic proportion measure (ExampleMeasure) in two windows. Earlier: p1-p4 in the Denominator, p1 and p2 met, p4
excluded. Later: p2-p5 in the Denominator, p2 and p3 met. So p1 left while met, p2 stayed met, p3 moved from not met
to met, p4 moved from excluded to not met, and p5 joined not met.
"""
from __future__ import annotations

import re
import sqlite3

import pytest

from cql_databricks.result.insights.trend import ABSENT, movement, rolling_windows, window_landings
from closure_fixture import CATALOG, DATA_SOURCE, SELECTION_ID, FixedClosure, library, pinned

MEASURE = "ExampleMeasure"
DECLARED = ["Initial Population", "Denominator", "Denominator Exclusions", "Numerator"]
WINDOWS = {
    "w_early": {"Initial Population": ["p1", "p2", "p3", "p4"], "Denominator": ["p1", "p2", "p3", "p4"],
                "Denominator Exclusions": ["p4"], "Numerator": ["p1", "p2"]},
    "w_late": {"Initial Population": ["p2", "p3", "p4", "p5"], "Denominator": ["p2", "p3", "p4", "p5"],
               "Denominator Exclusions": [], "Numerator": ["p2", "p3"]},
}


def _table(name: str) -> str:
    return name.lower().replace(" ", "_")


def _sqlite():
    """Each window is its own attached database, read through its catalog and schema name."""
    db = sqlite3.connect(":memory:")
    for schema, members in WINDOWS.items():
        db.execute(f"ATTACH ':memory:' AS {schema}")
        for name, subjects in members.items():
            db.execute(f"CREATE TABLE {schema}.{_table(name)} (__subject_id TEXT, v BOOLEAN)")
            db.executemany(f"INSERT INTO {schema}.{_table(name)} VALUES (?, 1)", [(s,) for s in subjects])
    prefix = re.compile(rf"`{CATALOG}`\.`(\w+)`\.")
    return lambda sql: db.execute(prefix.sub(r"\1.", sql)).fetchall()


def _opts(schema: str, execute) -> dict:
    closure = FixedClosure({MEASURE: library(MEASURE, "1.0.0", {
        name: pinned(schema, _table(name), {"__subject_id": "STRING", "v": "BOOLEAN"}) for name in WINDOWS[schema]})})
    return dict(library=MEASURE, data_source_id=DATA_SOURCE, eval_id=SELECTION_ID, draft="", closure=closure,
                results_catalog=CATALOG, execute=execute)


def test_windows_are_as_long_as_the_period_and_step_back_a_month_ending_with_the_period():
    got = rolling_windows("2026-01-01", "2026-12-31", 3)
    assert got == [("2025-11-01", "2026-10-31"), ("2025-12-01", "2026-11-30"), ("2026-01-01", "2026-12-31")]
    assert rolling_windows("2026-01-01", "2026-03-31", 2) == [("2025-12-01", "2026-02-28"), ("2026-01-01", "2026-03-31")]


def test_a_yearly_step_puts_each_window_in_the_same_season_of_an_earlier_year():
    assert rolling_windows("2026-10-01", "2027-03-31", 3, "year") == [
        ("2024-10-01", "2025-03-31"), ("2025-10-01", "2026-03-31"), ("2026-10-01", "2027-03-31")]
    with pytest.raises(ValueError, match="step by one of"):
        rolling_windows("2026-01-01", "2026-12-31", 3, "week")


def test_a_period_that_is_not_whole_months_and_a_sweep_out_of_bounds_are_refused():
    with pytest.raises(ValueError, match="whole months"):
        rolling_windows("2026-01-15", "2026-12-31", 3)
    with pytest.raises(ValueError, match="1 to 24"):
        rolling_windows("2026-01-01", "2026-12-31", 30)


def test_two_windows_join_on_the_patient_and_count_each_move():
    execute = _sqlite()
    got = {(t.before, t.after): t.subjects for t in movement(
        earlier=_opts("w_early", execute), later=_opts("w_late", execute), scoring="proportion", library=MEASURE,
        declared=DECLARED, execute=execute)}
    assert got == {("numerator", ABSENT): 1, ("numerator", "numerator"): 1, ("not-met", "numerator"): 1,
                   ("excluded", "not-met"): 1, (ABSENT, "not-met"): 1}


def test_who_moved_needs_a_proportion_measure():
    execute = _sqlite()
    with pytest.raises(ValueError, match="proportion"):
        movement(earlier=_opts("w_early", execute), later=_opts("w_late", execute), scoring="ratio",
                 library=MEASURE, declared=DECLARED, execute=execute)


def test_one_patients_landing_in_each_window_is_absent_where_the_window_does_not_hold_them():
    """APP-PATIENT-WINDOWS — p1 left while met, p5 joined not met, p3 moved from not met to met."""
    execute = _sqlite()
    windows = [_opts("w_early", execute), _opts("w_late", execute)]

    def landings(subject):
        return window_landings(windows=windows, subject=subject, scoring="proportion", library=MEASURE,
                               declared=DECLARED, execute=execute)
    assert landings("p1") == ["numerator", ABSENT]
    assert landings("p5") == [ABSENT, "not-met"]
    assert landings("p3") == ["not-met", "numerator"]
    with pytest.raises(ValueError, match="proportion"):
        window_landings(windows=windows, subject="p1", scoring="cohort", library=MEASURE, declared=DECLARED,
                        execute=execute)
