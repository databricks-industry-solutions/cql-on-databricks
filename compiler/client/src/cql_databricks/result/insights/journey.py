"""APP-PATIENT-TIMELINE, APP-PATIENT-STANDING — one patient's records on a time line, and where their values sit
among the Initial Population's.

**THE TIMELINE IS THE DATA, MARKED BY THE MEASURE.** It lists the patient's records of each type the measure
retrieves, each with its date by the measure's own date reads (`shapes.date_sql`). Three marks come from the
measure, never from a rule of ours: the value sets whose codes a record carries, read from the expansions a run
reads (`LANG-VALUESET-VERSION`); and the defines whose result holds the record, by the record's id. So a record the
retrieve read and no define kept is visible as read and unused. A record's date and code are the data's.

**STANDING IS A RANK.** For a define whose CQL result is a number, a Quantity or a list, the patient's value is
ranked among every Initial Population patient with a value: how many are below it and how many equal it. Every
patient has a list's length, 0 when the list is empty. A
Quantity is ranked by its value, so a define whose patients carry different units is ranked as the data holds it.

Both read as the signed-in user (`SEC-OBO`). The patient id travels in the request body.
"""
from __future__ import annotations

import json
from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import Any

from ..relation import ORDINAL, SUBJECT_ID, literal, quote, value_column
from ..results import Execute, relation_columns, result_relation
from .analytics import DefineRef, ValueSetRead, _expansions, _located
from .evaluation import ClosureSource, locate
from .shapes import PATH, DateRead, date_sql, has_patient_id, resource_fields, struct_fields
from .score import INITIAL, subjects_sql

#: APP-PATIENT-TIMELINE — the most records of one type one patient's timeline returns.
MAX_RECORDS = 500

#: APP-PATIENT-STANDING — the bins of a standing's histogram.
BINS = 20

#: APP-PATIENT-STANDING — how a define's value is ranked: as a number, a Quantity's value, or a list's length.
KINDS = ("number", "quantity", "count")


@dataclass(frozen=True)
class RecordRead:
    """APP-PATIENT-TIMELINE — one type the measure retrieves: its date reads, its coded element, its value sets."""

    type: str
    dates: tuple[DateRead, ...]
    code_path: str | None
    value_sets: tuple[ValueSetRead, ...] = ()


@dataclass
class TimelineRecord:
    type: str
    id: str | None
    date: str | None
    end: str | None
    codes: list[dict[str, str]]
    value_sets: list[str] = field(default_factory=list)
    defines: list[DefineRef] = field(default_factory=list)
    #: APP-PATIENT-CARE-PLAN — the requests this record says it fulfils, as ``Type/id`` references.
    based_on: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"type": self.type, "codes": self.codes, "valueSets": self.value_sets,
                               "defines": [{"library": lib, "name": name} for lib, name in self.defines]}
        if self.based_on:
            out["basedOn"] = self.based_on
        for key, value in (("id", self.id), ("date", self.date), ("end", self.end)):
            if value is not None:
                out[key] = value
        return out


@dataclass
class TypeRecords:
    type: str
    records: list[TimelineRecord] = field(default_factory=list)
    total: int = 0
    dated: bool = True
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"type": self.type, "records": [r.to_dict() for r in self.records],
                               "total": self.total, "dated": self.dated}
        if self.error is not None:
            out["error"] = self.error
        return out


def member_timeline(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                    results_catalog: str, execute: Execute, subject: str, reads: list[RecordRead],
                    defines: list[DefineRef], data: Mapping[str, str], valueset_table: str,
                    **_: Any) -> list[TypeRecords]:
    """APP-PATIENT-TIMELINE — the patient's records of each type, dated, coded and marked by the measure.

    ``defines`` are those whose result is a resource or a list of them, as the ELM types them; a define this
    selection holds no result for is left out. A type with no data table says so and the others stand. Each type
    returns at most :data:`MAX_RECORDS` records, latest first, with its full count."""
    if not subject:
        raise ValueError("a patient's timeline needs the patient's id")
    kept = _kept_ids(library, data_source_id, eval_id, draft, closure, results_catalog, execute, subject, defines)
    expansions = _expansions([v for r in reads for v in r.value_sets], valueset_table, execute)
    out = []
    for read in reads:
        table = data.get(read.type.lower())
        if table is None:
            out.append(TypeRecords(type=read.type, error=f"the environment has no {read.type} data table"))
            continue
        fields = resource_fields(table, execute)
        when = date_sql(read.dates, fields) if fields else None
        end = _end_sql(read.dates, fields)
        codings = _codings_sql(read.code_path, fields)
        based_on = _based_on_sql(fields)
        key = "patient_id" if has_patient_id(table, execute) else None
        if key is None:
            out.append(TypeRecords(type=read.type, error=f"the {read.type} data table returns no patient_id, so its "
                                                        f"records are not keyed to a patient here"))
            continue
        where = f"WHERE CAST({key} AS STRING) = {literal(subject)}"
        total = int(((execute(f"SELECT COUNT(*) FROM {table} {where}") or [[0]])[0][0]) or 0)
        rows = execute(
            f"SELECT resource.`id`, {when or 'CAST(NULL AS STRING)'}, {end or 'CAST(NULL AS STRING)'}, "
            f"{codings or 'CAST(NULL AS STRING)'}, {based_on or 'CAST(NULL AS STRING)'} FROM {table} {where} "
            f"ORDER BY 2 DESC LIMIT {MAX_RECORDS}") or []
        records = []
        for r in rows:
            codes = [{k: v for k, v in c.items() if v is not None and k in ("system", "code", "display")}
                     for c in (json.loads(r[3]) if r[3] else []) or []]
            pairs = {(c.get("system"), c.get("code")) for c in codes}
            sets = [v.name for v in read.value_sets if pairs & expansions.get((v.id, v.version), set())]
            rid = str(r[0]) if r[0] is not None else None
            records.append(TimelineRecord(type=read.type, id=rid, date=r[1], end=r[2], codes=codes,
                                          value_sets=sorted(set(sets)),
                                          defines=[d for d, ids in kept.items() if rid in ids.get(read.type, ())],
                                          based_on=[str(x) for x in (json.loads(r[4]) if r[4] else []) or [] if x]))
        out.append(TypeRecords(type=read.type, records=records, total=total, dated=when is not None))
    return out


def _kept_ids(library, data_source_id, eval_id, draft, closure, results_catalog, execute, subject,
              defines: list[DefineRef]) -> dict[DefineRef, dict[str, set[str]]]:
    """Each define's resources for the patient, by type and id. A resource's type is its ``resourceType``."""
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    # A define this selection holds no result for is left out, never shown as empty.
    found = {ref: pinned for ref in defines if (pinned := locate(libraries, *ref)) is not None}
    if not found:
        return {}
    columns = relation_columns(results_catalog, set(found.values()))
    branches = []
    for i, (ref, pinned) in enumerate(found.items()):
        cols = columns[pinned]
        col = value_column(cols)
        kind = (cols.get(col) or "") if col else ""
        listed = kind.lower().startswith("array<")
        if not col or not {"id", "resourceType"} <= set(struct_fields(kind[len("array<"):] if listed else kind)):
            continue
        source = f"explode({quote(col)})" if listed else quote(col)
        branches.append(f"SELECT {i} AS i, e.`resourceType` AS t, e.`id` AS id FROM (SELECT {source} AS e FROM "
                        f"{result_relation(pinned, eval_id)} WHERE {SUBJECT_ID} = {literal(subject)}) x")
    if not branches:
        return {}
    refs = list(found)
    out: dict[DefineRef, dict[str, set[str]]] = {}
    for i, t, rid in execute("\nUNION ALL\n".join(branches)) or []:
        out.setdefault(refs[int(i)], {}).setdefault(str(t), set()).add(str(rid))
    return out


def _end_sql(dates: tuple[DateRead, ...], fields: Mapping[str, str]) -> str | None:
    """A Period read's end, so a stay shows its length."""
    for read in dates:
        name = read.path if read.path in fields else read.path + "Period"
        if "Period" in read.types or read.path in fields:
            sub = struct_fields(fields.get(name, ""))
            if "end" in sub:
                return f"substr(resource.{quote(name)}.`end`, 1, 10)"
    return None


def _based_on_sql(fields: Mapping[str, str]) -> str | None:
    """APP-PATIENT-CARE-PLAN — the record's ``basedOn`` references as JSON, when its type has that element."""
    kind = (fields.get("basedOn") or "").lower()
    if kind.startswith("array<struct<") and "reference" in struct_fields(fields["basedOn"][len("array<"):]):
        return "to_json(transform(resource.`basedOn`, r -> r.reference))"
    return None


def _codings_sql(path: str | None, fields: Mapping[str, str]) -> str | None:
    """The record's codings at the read's coded element, as JSON: a CodeableConcept's, or a list of them."""
    if not path or not PATH.match(path) or "." in path or path not in fields:
        return None
    kind = fields[path].lower()
    if kind.startswith("struct<") and "coding" in struct_fields(kind):
        return f"to_json(resource.{quote(path)}.`coding`)"
    if kind.startswith("array<struct<") and "coding" in struct_fields(kind[len("array<"):]):
        return f"to_json(flatten(transform(resource.{quote(path)}, c -> c.coding)))"
    return None


# ── APP-PATIENT-STANDING ──────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class StandingRequest:
    library: str
    name: str
    kind: str


@dataclass
class Standing:
    """APP-PATIENT-STANDING — one define: the patient's value, its rank among the patients with one, and their
    histogram."""

    library: str
    define: str
    kind: str
    value: float | None
    unit: str | None
    patients: int
    below: int
    equal: int
    low: float | None
    high: float | None
    bins: list[int] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"library": self.library, "define": self.define, "kind": self.kind,
                               "patients": self.patients, "below": self.below, "equal": self.equal,
                               "bins": self.bins}
        for key, v in (("value", self.value), ("unit", self.unit), ("low", self.low), ("high", self.high)):
            if v is not None:
                out[key] = v
        return out


def member_standing(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                    results_catalog: str, execute: Execute, subject: str, defines: list[StandingRequest],
                    **_: Any) -> list[Standing]:
    """APP-PATIENT-STANDING — for each define, the patient's value ranked among the Initial Population's values.

    Two statements per define: the rank and range, then the histogram over that range. A define this selection
    holds no result for, or whose stored value is not the kind the ELM says, is left out."""
    if not subject:
        raise ValueError("a patient's standing needs the patient's id")
    for d in defines:
        if d.kind not in KINDS:
            raise ValueError(f"a standing ranks one of {list(KINDS)}, not {d.kind!r}")
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    initial = _located(libraries, [(library, INITIAL)])[(library, INITIAL)]
    # A define this selection holds no result for is left out, never shown as zero.
    wanted = {d: pinned for d in defines if (pinned := locate(libraries, d.library, d.name)) is not None}
    columns = relation_columns(results_catalog, {initial, *wanted.values()})
    base = subjects_sql(result_relation(initial, eval_id), columns[initial])
    out = []
    for d, pinned in wanted.items():
        values = _values_sql(d.kind, pinned, columns[pinned], eval_id)
        if values is None:
            continue
        # A list's length is defined for every patient: one with no element has none, so counts 0.
        joined = (f"SELECT ip.{SUBJECT_ID} AS s, coalesce(v.x, 0) AS x, v.u AS u FROM ip LEFT JOIN ({values}) v "
                  f"ON v.s = ip.{SUBJECT_ID}" if d.kind == "count" else
                  f"SELECT v.s, v.x, v.u FROM ({values}) v JOIN ip ON ip.{SUBJECT_ID} = v.s")
        cte = f"WITH ip AS ({base}), v AS ({joined})"
        row = (execute(
            f"{cte}, me AS (SELECT MAX(x) AS x, MAX(u) AS u FROM v WHERE s = {literal(subject)}) "
            f"SELECT COUNT(DISTINCT v.s), "
            f"COUNT(DISTINCT CASE WHEN v.x < me.x THEN v.s END), COUNT(DISTINCT CASE WHEN v.x = me.x THEN v.s END), "
            f"MIN(v.x), MAX(v.x), MAX(me.x), MAX(me.u) FROM v CROSS JOIN me") or [[0, 0, 0, None, None, None, None]])[0]
        patients, low, high = int(row[0] or 0), row[3], row[4]
        bins = [0] * BINS
        if patients and low is not None and high is not None:
            width = (float(high) - float(low)) or 1.0
            for b, n in execute(
                    f"{cte} SELECT CASE WHEN x >= {float(high)} THEN {BINS - 1} "
                    f"ELSE CAST(FLOOR((x - {float(low)}) / {width} * {BINS}) AS INT) END AS b, COUNT(DISTINCT s) "
                    f"FROM v GROUP BY 1") or []:
                if b is not None and 0 <= int(b) < BINS:
                    bins[int(b)] = int(n or 0)
        out.append(Standing(library=d.library, define=d.name, kind=d.kind,
                            value=float(row[5]) if row[5] is not None else None, unit=row[6], patients=patients,
                            below=int(row[1] or 0), equal=int(row[2] or 0),
                            low=float(low) if low is not None else None,
                            high=float(high) if high is not None else None, bins=bins))
    return out


def _values_sql(kind: str, pinned, cols: Mapping[str, str], eval_id: str) -> str | None:
    """``(s, x, u)``: each patient's value as a number and its unit, by the kind the ELM gives the define."""
    col = value_column(cols)
    relation = result_relation(pinned, eval_id)
    if kind == "count":
        if ORDINAL in cols:
            return (f"SELECT {SUBJECT_ID} AS s, CAST(COUNT(DISTINCT {ORDINAL}) AS DOUBLE) AS x, "
                    f"CAST(NULL AS STRING) AS u FROM {relation} GROUP BY {SUBJECT_ID}")
        if col and (cols.get(col) or "").lower().startswith("array<"):
            return (f"SELECT {SUBJECT_ID} AS s, CAST(size({quote(col)}) AS DOUBLE) AS x, CAST(NULL AS STRING) AS u "
                    f"FROM {relation}")
        return None
    if col is None:
        return None
    if kind == "quantity":
        if not {"value", "unit"} <= set(struct_fields(cols.get(col) or "")):
            return None
        return (f"SELECT {SUBJECT_ID} AS s, CAST({quote(col)}.`value` AS DOUBLE) AS x, {quote(col)}.`unit` AS u "
                f"FROM {relation} WHERE {quote(col)}.`value` IS NOT NULL")
    return (f"SELECT {SUBJECT_ID} AS s, CAST({quote(col)} AS DOUBLE) AS x, CAST(NULL AS STRING) AS u "
            f"FROM {relation} WHERE {quote(col)} IS NOT NULL")
