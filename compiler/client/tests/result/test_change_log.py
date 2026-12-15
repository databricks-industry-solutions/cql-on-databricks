"""DATA-CHANGE-LOG-PERIODS, APP-CHANGE-LOG-CUTOFF: the latest change that names an evaluation period."""
from __future__ import annotations

from datetime import datetime, timedelta, timezone

from cql_databricks.result.change_log import latest_change

LOG = ("env", "data", "change_log")
WHEN = datetime(2026, 12, 15, 12, tzinfo=timezone.utc)


def answering(micros):
    statements = []

    def run(sql, params=None):
        statements.append((sql, params))
        return [{"changed": micros}]
    return run, statements


def test_a_period_is_named_by_every_row_but_one_naming_another_period():
    """A row narrows to one period only with both periodStart and periodEnd; any other row names every period."""
    run, statements = answering(int(WHEN.timestamp() * 1_000_000))
    assert latest_change(run, LOG, ("2026-01-01", "2026-12-31"), now=WHEN + timedelta(days=1)) == WHEN
    [(sql, params)] = statements
    assert sql.startswith("SELECT CAST(unix_micros(max(changed_at)) AS BIGINT) AS changed FROM `env`.`data`.`change_log`")
    assert "map_contains_key(parameters, 'periodStart')" in sql and "map_contains_key(parameters, 'periodEnd')" in sql
    assert params == {"start": "2026-01-01", "end": "2026-12-31"}


def test_no_change_is_none_and_a_period_without_dates_reads_every_row():
    run, statements = answering(None)
    assert latest_change(run, LOG, (None, None)) is None
    assert "WHERE" not in statements[0][0] and statements[0][1] is None


def test_a_change_after_now_counts_as_now():
    """A cutoff never lies in the future: data that changed later than the App's clock has changed by now."""
    run, _ = answering(int((WHEN + timedelta(seconds=5)).timestamp() * 1_000_000))
    assert latest_change(run, LOG, ("2026-01-01", "2026-12-31"), now=WHEN) == WHEN
