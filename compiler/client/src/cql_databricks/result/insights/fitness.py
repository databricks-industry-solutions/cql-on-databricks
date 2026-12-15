"""APP-DATA-FITNESS — can this environment's data carry this measure: per type it reads, records by month, how full
each element it reads is, and whether the data's history reaches back as far as the logic looks.

**EVERY QUESTION IS THE MEASURE'S.** The types, the elements and the dates come from the page's reading of the ELM
(`analyticsReads.ts`): the types the measure retrieves, the elements its data requirements say it reads
(`SPEC-DATA-REQUIREMENTS`), the elements it reads as dates, and the earliest date its logic reaches. Nothing here
holds a list of FHIR elements.

Counts are records of the environment, read as the signed-in user, never patient rows. The history check counts
patients but returns counts only.
"""
from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field
from datetime import date
from typing import Any

from ..relation import quote
from ..results import Execute
from .shapes import PATH, DateRead, date_sql, has_patient_id, resource_fields, struct_fields

#: APP-DATA-FITNESS — the most months the records-by-month grid covers.
MAX_MONTHS = 60


@dataclass(frozen=True)
class TypeRead:
    """APP-DATA-FITNESS — one type the measure reads: the elements it reads, and those it reads as dates."""

    type: str
    elements: tuple[str, ...]
    dates: tuple[DateRead, ...]


@dataclass(frozen=True)
class ElementFill:
    """APP-DATA-FITNESS — one element the measure reads, and how many of the type's records hold a value there."""

    path: str
    filled: int
    #: The element is not a column of this table, so no record can hold it.
    absent: bool = False

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"path": self.path, "filled": self.filled}
        if self.absent:
            out["absent"] = True
        return out


@dataclass
class TypeFitness:
    """APP-DATA-FITNESS — one type's records: their total, by month, the fill of each element, and their dates' span."""

    type: str
    records: int = 0
    #: The elements the month and span read, as the measure names them; empty when it reads no date on this type.
    dated_by: list[str] = field(default_factory=list)
    months: list[tuple[str, int]] = field(default_factory=list)
    undated: int = 0
    earliest: str | None = None
    latest: str | None = None
    elements: list[ElementFill] = field(default_factory=list)
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"type": self.type, "records": self.records, "datedBy": self.dated_by,
                               "months": [{"month": m, "records": n} for m, n in self.months],
                               "undated": self.undated, "elements": [e.to_dict() for e in self.elements]}
        for key, value in (("earliest", self.earliest), ("latest", self.latest), ("error", self.error)):
            if value is not None:
                out[key] = value
        return out


@dataclass(frozen=True)
class HistoryCheck:
    """APP-DATA-FITNESS — of the patients with a dated record, how many have one on or before the earliest date the
    logic reaches. A patient whose history starts later cannot meet a criterion that looks back that far."""

    reaches: str
    patients: int
    covered: int

    def to_dict(self) -> dict[str, Any]:
        return {"reaches": self.reaches, "patients": self.patients, "covered": self.covered}


def month_span(period_end: str, months: int) -> list[str]:
    """The ``months`` months ending with the period's last, as ``YYYY-MM``, oldest first."""
    if not 1 <= months <= MAX_MONTHS:
        raise ValueError(f"the grid covers 1 to {MAX_MONTHS} months, not {months}")
    end = date.fromisoformat(period_end[:10])
    n = end.year * 12 + end.month - 1
    return [f"{(k // 12):04d}-{(k % 12) + 1:02d}" for k in range(n - months + 1, n + 1)]


def data_fitness(*, reads: list[TypeRead], data: Mapping[str, str], period_end: str, months: int,
                 reaches: str | None, execute: Execute) -> tuple[list[TypeFitness], HistoryCheck | None]:
    """APP-DATA-FITNESS — each type's fitness, one statement per type, and the history check over every dated type.

    ``reaches`` is the earliest date the logic reads, as the page derived it from the ELM, or ``None`` when no
    criterion looks back past the period. A type with no data table, or with no row, says so and the others
    stand. The history check keys records by the table's ``patient_id``, which a data table returns beside
    ``resource`` (`DATA-SUBJECT-KEY`). A type whose table has none is left out of it."""
    span = month_span(period_end, months)
    out: list[TypeFitness] = []
    history: list[str] = []
    for read in reads:
        for path in read.elements:
            if not PATH.match(path):
                raise ValueError(f"not a FHIR element path: {path!r}")
        table = data.get(read.type.lower())
        if table is None:
            out.append(TypeFitness(type=read.type, error=f"the environment has no {read.type} data table"))
            continue
        fields = resource_fields(table, execute)
        if not fields:
            out.append(TypeFitness(type=read.type, error=f"the {read.type} data table holds no record"))
            continue
        when = date_sql(read.dates, fields)
        fill = {path: _filled_sql(path, fields) for path in dict.fromkeys(read.elements)}
        parts = ["COUNT(*)"] + [sql for sql in fill.values() if sql is not None]
        if when:
            parts += [f"MIN({when})", f"MAX({when})", f"SUM(CASE WHEN {when} IS NULL THEN 1 ELSE 0 END)"]
        row = (execute(f"SELECT {', '.join(parts)} FROM {table}") or [[0]])[0]
        fitness = TypeFitness(type=read.type, records=int(row[0] or 0))
        k = 1
        for path, sql in fill.items():
            if sql is None:
                fitness.elements.append(ElementFill(path=path, filled=0, absent=True))
            else:
                fitness.elements.append(ElementFill(path=path, filled=int(row[k] or 0)))
                k += 1
        if when:
            fitness.dated_by = [r.path for r in read.dates]
            fitness.earliest, fitness.latest, fitness.undated = row[k], row[k + 1], int(row[k + 2] or 0)
            by_month = {str(r[0]): int(r[1] or 0) for r in execute(
                f"SELECT substr({when}, 1, 7) AS m, COUNT(*) FROM {table} "
                f"WHERE substr({when}, 1, 7) BETWEEN '{span[0]}' AND '{span[-1]}' GROUP BY substr({when}, 1, 7)") or []}
            fitness.months = [(m, by_month.get(m, 0)) for m in span]
            if has_patient_id(table, execute):
                history.append(f"SELECT patient_id AS p, {when} AS d FROM {table} WHERE {when} IS NOT NULL")
        out.append(fitness)
    check = None
    if reaches and history:
        row = (execute(f"SELECT COUNT(*), SUM(CASE WHEN first <= '{reaches[:10]}' THEN 1 ELSE 0 END) FROM "
                       f"(SELECT p, MIN(d) AS first FROM ({' UNION ALL '.join(history)}) GROUP BY p)") or [[0, 0]])[0]
        check = HistoryCheck(reaches=reaches[:10], patients=int(row[0] or 0), covered=int(row[1] or 0))
    return out, check


def _filled_sql(path: str, fields: Mapping[str, str]) -> str | None:
    """The count of records holding a value at ``path``: the element, or any of its choice columns (FHIR names
    them ``path`` and a type, such as ``valueQuantity``). A list counts when it holds an element. ``None`` when the
    table has no such column."""
    head, _, rest = path.partition(".")
    names = [head] if head in fields else [n for n in fields if n.startswith(head) and n[len(head):][:1].isupper()]
    if not names:
        return None
    tests = []
    for name in names:
        column = f"resource.{quote(name)}"
        kind = fields[name].lower()
        if rest:
            sub = struct_fields(kind)
            if rest.split(".")[0] not in sub:
                continue
            column += "".join(f".{quote(p)}" for p in rest.split("."))
            tests.append(f"{column} IS NOT NULL")
        elif kind.startswith("array<"):
            tests.append(f"size({column}) > 0")
        else:
            tests.append(f"{column} IS NOT NULL")
    if not tests:
        return None
    return f"SUM(CASE WHEN {' OR '.join(tests)} THEN 1 ELSE 0 END)"


