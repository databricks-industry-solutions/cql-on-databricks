"""APP-VALUESET-HITS, APP-DATA-FITNESS, APP-PATIENT-TIMELINE — what an environment's data table holds, read from
its type, and the one rule that turns a date the measure reads into SQL.

**THE DATE COMES FROM THE CQL, NOT FROM A LIST OF FHIR DATES.** The page reads, from the ELM, each property the
logic reads on a resource whose FHIR type is a date, a dateTime, an instant or a Period, with that type
(`analyticsReads.ts`). A choice element (`effective`) arrives with the types the CQL reads it as, and FHIR names
each choice column by its type (`effectiveDateTime`, `effectivePeriod`). A Period reads as its start. The data stores
dates as text, so only the first ten characters are read, and ISO order is date order.
"""
from __future__ import annotations

import re
from collections.abc import Iterable, Mapping
from dataclasses import dataclass

from ..relation import quote
from ..results import Execute

#: A FHIR element path as the page names it: dotted names, nothing else reaches SQL.
PATH = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)*$")

#: The FHIR types a date read may be, as the ELM names them (`FHIR.dateTime`, without the model).
DATE_TYPES = ("date", "dateTime", "instant", "Period")


def struct_fields(type_string: str) -> dict[str, str]:
    """The fields of a struct type string's own level and each one's type, in order. ``struct<a:int,b:struct<c:int>>``
    gives ``{"a": "int", "b": "struct<c:int>"}``. A string that is not a struct gives nothing."""
    text = type_string.strip()
    if not text.lower().startswith("struct<"):
        return {}
    inner = text[len("struct<"):]
    out: dict[str, str] = {}
    depth, start, name = 0, 0, None
    for i, ch in enumerate(inner):
        if depth == 0 and ch == ":" and name is None:
            name, start = inner[start:i].strip().strip("`"), i + 1
        elif ch == "<":
            depth += 1
        elif ch == ">":
            if depth == 0:
                if name is not None:
                    out[name] = inner[start:i]
                break
            depth -= 1
        elif ch == "," and depth == 0:
            if name is not None:
                out[name] = inner[start:i]
            name, start = None, i + 1
    return out


def resource_fields(table: str, execute: Execute) -> dict[str, str]:
    """The top-level fields of a data table's ``resource`` struct, read from one row's type. A table with no row
    has nothing to read, so it gives nothing."""
    rows = execute(f"SELECT typeof(resource) FROM {table} LIMIT 1") or []
    return struct_fields(str(rows[0][0])) if rows and rows[0][0] else {}


@dataclass(frozen=True)
class DateRead:
    """APP-DATA-FITNESS — one element the measure reads on a type, and the FHIR types it reads it as."""

    path: str
    types: tuple[str, ...]


def date_columns(read: DateRead, fields: Mapping[str, str]) -> list[str]:
    """The SQL for each column of ``resource`` the read names, as text of the form ``YYYY-MM-DD...``.

    The element itself when the table holds it, else each choice column its types name. A Period reads as its
    start. A path that is not a plain name, or names no column of this table, gives nothing."""
    if not PATH.match(read.path) or "." in read.path:
        return []
    out = []
    names = [read.path] if read.path in fields else [
        read.path + t[0].upper() + t[1:] for t in read.types if t in DATE_TYPES]
    for name in names:
        kind = fields.get(name)
        if kind is None:
            continue
        sub = struct_fields(kind)
        if sub:
            if "start" in sub:
                out.append(f"resource.{quote(name)}.`start`")
            continue
        out.append(f"resource.{quote(name)}")
    return out


def date_sql(reads: Iterable[DateRead], fields: Mapping[str, str]) -> str | None:
    """APP-DATA-FITNESS, APP-PATIENT-TIMELINE — a record's date: the first of the reads' columns that holds one, as
    ``YYYY-MM-DD`` text. ``None`` when the measure reads no date on this type."""
    columns = [c for r in reads for c in date_columns(r, fields)]
    if not columns:
        return None
    parts = [f"substr({c}, 1, 10)" for c in dict.fromkeys(columns)]
    return parts[0] if len(parts) == 1 else f"coalesce({', '.join(parts)})"


def has_patient_id(table: str, execute: Execute) -> bool:
    """Whether a data table returns ``patient_id`` beside ``resource``, the key it states its patient by
    (`DATA-SUBJECT-KEY`)."""
    rows = execute(f"DESCRIBE {table}") or []
    return any(r and str(r[0]) == "patient_id" for r in rows)
