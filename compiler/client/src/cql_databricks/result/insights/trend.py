"""APP-ROLLING-WINDOWS, APP-RATE-MOVEMENT — the measure over several measurement periods, and who moved between two.

**EACH WINDOW IS A RUN.** The compiler writes the measurement period into the SQL as literals, so a window is one
more run of the same library over a different period, through the run path every other run takes. Each window's
results are kept like any run's, in the user's draft schema, under their own fingerprints (`RUN-CLIENT-DRAFT-RESULTS`).
A define whose closure never reads the period has one fingerprint for every window, so it is computed once and
reused by the rest. Nothing here keeps a score history: a window's score is read from its results.

**WHO MOVED IS AN EXACT JOIN.** A patient keeps one id across windows, so two windows' landings join on it. The
result is counts only: patient ids stay in the warehouse.
"""
from __future__ import annotations

import calendar
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date
from typing import Any

from ..relation import SUBJECT_ID, literal
from ..results import Execute
from .analytics import LANDINGS, landing_ctes

#: APP-ROLLING-WINDOWS — the most windows one sweep computes.
MAX_WINDOWS = 24

#: APP-RATE-MOVEMENT — the landing of a patient a window's Initial Population does not hold.
ABSENT = "absent"

#: APP-ROLLING-WINDOWS — how far apart the windows end, in months: a month (rolling), or a year (the same season
#: each year).
STEPS = {"month": 1, "year": 12}


def rolling_windows(period_start: str, period_end: str, count: int, step: str = "month") -> list[tuple[str, str]]:
    """APP-ROLLING-WINDOWS — ``count`` windows as long as the period, stepped back a month or a year at a time,
    oldest first.

    The last window is the period itself. Each window starts on the first of a month and ends on the last day of a
    month. A period that is not whole months has no month step, so it raises."""
    if not 1 <= count <= MAX_WINDOWS:
        raise ValueError(f"a sweep computes 1 to {MAX_WINDOWS} windows, not {count}")
    if step not in STEPS:
        raise ValueError(f"windows step by one of {list(STEPS)}, not {step!r}")
    start, end = date.fromisoformat(period_start[:10]), date.fromisoformat(period_end[:10])
    if start.day != 1 or end.day != calendar.monthrange(end.year, end.month)[1] or end < start:
        raise ValueError(f"rolling windows step by whole months, and the period {period_start} to {period_end} "
                         f"does not start on the first of a month and end on the last day of one")
    months = (end.year - start.year) * 12 + end.month - start.month + 1
    out = []
    for back in range(count - 1, -1, -1):
        last = _month(end.year, end.month, -back * STEPS[step])
        first = _month(last[0], last[1], -(months - 1))
        out.append((date(first[0], first[1], 1).isoformat(),
                    date(last[0], last[1], calendar.monthrange(*last)[1]).isoformat()))
    return out


def _month(year: int, month: int, offset: int) -> tuple[int, int]:
    n = year * 12 + (month - 1) + offset
    return n // 12, n % 12 + 1


@dataclass(frozen=True)
class Transition:
    """APP-RATE-MOVEMENT — how many patients were at one landing in the earlier window and another in the later."""

    before: str
    after: str
    subjects: int

    def to_dict(self) -> dict[str, Any]:
        return {"from": self.before, "to": self.after, "subjects": self.subjects}


def movement(*, earlier: dict[str, Any], later: dict[str, Any], scoring: str | None, library: str,
             declared: Iterable[str], execute: Execute) -> list[Transition]:
    """APP-RATE-MOVEMENT — each pair of landings across two windows, and how many patients made that move.

    ``earlier`` and ``later`` are two selections' read options, as the other derivations take them. A patient in
    one window's Initial Population and not the other's is :data:`ABSENT` from that one. One statement. A proportion
    measure only, since only its cascade puts each patient at one landing."""
    if scoring != "proportion":
        raise ValueError(f"who moved needs a proportion measure, whose cascade lands each patient; got {scoring!r}")
    declared = list(declared)
    ctes: list[str] = []
    for prefix, opts in (("a_", earlier), ("b_", later)):
        libraries = opts["closure"].closure(opts["data_source_id"], opts["eval_id"], root=library, draft=opts["draft"])
        made, _ = landing_ctes(libraries, library=library, eval_id=opts["eval_id"],
                               results_catalog=opts["results_catalog"], scoring=scoring, declared=declared,
                               criteria=[], prefix=prefix)
        ctes.extend(made)
    sql = ("WITH " + ",\n".join(ctes) + "\n"
           f"SELECT coalesce(a.landing, '{ABSENT}') AS f, coalesce(b.landing, '{ABSENT}') AS t, "
           f"COUNT(DISTINCT coalesce(a.{SUBJECT_ID}, b.{SUBJECT_ID})) AS n "
           f"FROM a_l a FULL OUTER JOIN b_l b ON a.{SUBJECT_ID} = b.{SUBJECT_ID} "
           f"GROUP BY coalesce(a.landing, '{ABSENT}'), coalesce(b.landing, '{ABSENT}')")
    order = {name: i for i, name in enumerate((*LANDINGS, ABSENT))}
    rows = execute(sql) or []
    out = [Transition(before=str(r[0]), after=str(r[1]), subjects=int(r[2] or 0)) for r in rows]
    return sorted(out, key=lambda t: (order.get(t.before, 99), order.get(t.after, 99)))


def window_landings(*, windows: list[dict[str, Any]], subject: str, scoring: str | None, library: str,
                    declared: Iterable[str], execute: Execute) -> list[str]:
    """APP-PATIENT-WINDOWS — one patient's landing in each window, in the order given, :data:`ABSENT` where a window's
    Initial Population does not hold them.

    ``windows`` are the selections' read options, as :func:`movement` takes them. One statement. The patient id
    travels in the request body, and only the landings come back (`SEC-OBO`)."""
    if scoring != "proportion":
        raise ValueError(f"a patient's landings need a proportion measure; got {scoring!r}")
    if not subject:
        raise ValueError("a patient's landings need the patient's id")
    if not 1 <= len(windows) <= MAX_WINDOWS:
        raise ValueError(f"a patient's landings read 1 to {MAX_WINDOWS} windows, not {len(windows)}")
    declared = list(declared)
    ctes: list[str] = []
    branches: list[str] = []
    for i, opts in enumerate(windows):
        libraries = opts["closure"].closure(opts["data_source_id"], opts["eval_id"], root=library, draft=opts["draft"])
        made, _ = landing_ctes(libraries, library=library, eval_id=opts["eval_id"],
                               results_catalog=opts["results_catalog"], scoring=scoring, declared=declared,
                               criteria=[], prefix=f"w{i}_")
        ctes.extend(made)
        branches.append(f"SELECT {i} AS i, landing FROM w{i}_l WHERE {SUBJECT_ID} = {literal(subject)}")
    rows = execute("WITH " + ",\n".join(ctes) + "\n" + "\nUNION ALL\n".join(branches)) or []
    got = {int(r[0]): str(r[1]) for r in rows if r[1] is not None}
    return [got.get(i, ABSENT) for i in range(len(windows))]
