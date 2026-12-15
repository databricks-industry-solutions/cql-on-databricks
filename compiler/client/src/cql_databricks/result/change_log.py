"""DATA-CHANGE-LOG-PERIODS, APP-CHANGE-LOG-CUTOFF — when the data of one evaluation period last changed, by the
environment's change log.

The change log is ``change_log(parameters MAP<STRING, STRING>, changed_at TIMESTAMP)``. A row with an empty map
says every evaluation period changed. A row names one period only when its map holds both ``periodStart`` and
``periodEnd``. Any other row names every period, so a map this reader does not understand recomputes more, never less.
"""
from __future__ import annotations

from datetime import datetime, timezone

from cql_databricks.data_bindings.runner import SqlRunner

from ._durable_delta import table_sql

#: The parameter names a change-log row narrows to one period with: the period the run's overrides name.
PERIOD_START, PERIOD_END = "periodStart", "periodEnd"


def latest_change(run: SqlRunner, change_log: tuple[str, str, str], period: tuple[str | None, str | None], *,
                  now: datetime | None = None) -> datetime | None:
    """The latest change that names ``period`` (ISO start and end dates), in one statement, or None when the log
    names it nowhere. A period with no start or end is named by every row. A change later than ``now`` counts as
    ``now``: the data has changed by then, and a cutoff never lies in the future."""
    start, end = period
    sql = f"SELECT CAST(unix_micros(max(changed_at)) AS BIGINT) AS changed FROM {table_sql(tuple(change_log))}"
    params = None
    if start and end:
        sql += (f" WHERE NOT (map_contains_key(parameters, '{PERIOD_START}') "
                f"AND map_contains_key(parameters, '{PERIOD_END}') "
                f"AND (parameters['{PERIOD_START}'] <> :start OR parameters['{PERIOD_END}'] <> :end))")
        params = {"start": start, "end": end}
    rows = run(sql, params) if params else run(sql)
    micros = rows[0]["changed"] if rows else None
    if micros is None:
        return None
    changed = datetime.fromtimestamp(int(micros) / 1_000_000, tz=timezone.utc)
    return min(changed, now or datetime.now(timezone.utc))
