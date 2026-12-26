"""BIND-VIEWDEF-DECLARE: the declarations a user writes beside the ViewDefinitions to unblock a refused path.

``declarations.json`` holds one declaration per path, each naming the measures (library names) it covers. There is no
global switch: a declaration covers only its path and its measures.

| Kind | Says | Checked |
|---|---|---|
| ``fact`` | The loss changes nothing on this data | Against FHIR for the same tables, when the run is given it |
| ``approximation`` | The loss is accepted | Never. The check report lists it as approximate |
| ``assertion`` | An opaque column equals a FHIR path | Against FHIR for the same tables, when the run is given it |

A fact names what it rules out: ``single-element`` (a list holds at most one element, for ``first-only`` and
``merged``), ``all-match`` (every resource or element passes the ViewDefinition's filter, for ``subset``),
``only-form`` (a choice holds only the form the ViewDefinition keeps, for the slots it leaves out), ``same-answer``
(the named measures give the same answer over the tables as over their FHIR, for the period its ``value`` names as
``<start>/<end>``: it covers every loss on every type for them, and names no path) and ``precision``
with a ``value`` (every value is at least that precise, offset aside, for ``truncated``: it covers a read at that
precision or coarser, and never one finer than the SQL type keeps). An approximation names the loss it ``accepts``, as
a label (``truncated``, ``first-only``). An approximation that accepts ``absent`` makes the rebuild hold the path as
null, so a measure that reads it compiles. An assertion names the ``view``, its ``column`` and the FHIR
path it ``equals``.

Paths are written with the type: ``Condition.code.coding``. The resource itself is the type alone.
"""
from __future__ import annotations

import hashlib
import json
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path as FilePath
from typing import Any

from . import labels as lb

FACT, APPROXIMATION, ASSERTION = "fact", "approximation", "assertion"

SINGLE_ELEMENT, ALL_MATCH, ONLY_FORM, PRECISION = "single-element", "all-match", "only-form", "precision"
SAME_ANSWER = "same-answer"

#: BIND-VIEWDEF-DECLARE: the losses each fact rules out.
FACT_COVERS = {
    SINGLE_ELEMENT: {lb.FIRST_ONLY, lb.MERGED},
    ALL_MATCH: {lb.SUBSET},
    ONLY_FORM: {lb.ABSENT},
    PRECISION: {lb.TRUNCATED},
    SAME_ANSWER: set(lb.MEANING),
}

#: HL7 CQL 1.5.3 Reference, Date and Time Operators: the precisions, coarsest first, and how long an ISO value at
#: each one is.
PRECISIONS = ("Year", "Month", "Day", "Hour", "Minute", "Second", "Millisecond")
ISO_LENGTH = {"Year": 4, "Month": 7, "Day": 10, "Hour": 13, "Minute": 16, "Second": 19, "Millisecond": 23}


class DeclarationError(ValueError):
    """BIND-VIEWDEF-DECLARE: a declarations file that is not well formed, or a declaration its check found false."""


@dataclass(frozen=True, kw_only=True)
class Declaration:
    """One declaration. ``path`` is type-qualified, ``Condition.code.coding``."""
    kind: str
    path: str
    measures: tuple[str, ...]
    fact: str | None = None
    value: str | None = None
    accepts: str | None = None
    view: str | None = None
    column: str | None = None
    equals: str | None = None
    why: str = ""

    @property
    def fhir_type(self) -> str:
        return self.path.split(".", 1)[0]

    @property
    def period(self) -> tuple[str, str] | None:
        """A same-answer fact's measurement period, ``(start, end)``, or None."""
        if self.fact != SAME_ANSWER or not self.value:
            return None
        start, _, end = self.value.partition("/")
        return start, end

    @property
    def relative_path(self) -> str:
        return self.path.split(".", 1)[1] if "." in self.path else ""

    def covers(self, measure: str | None, loss: lb.Loss, fhir_type: str) -> bool:
        """Whether this declaration covers ``loss`` on ``fhir_type`` for ``measure``."""
        if self.kind == FACT and self.fact == SAME_ANSWER:
            # BIND-VIEWDEF-DECLARE: checked by running the measure both ways, so it covers every loss it reads.
            return measure in self.measures
        if measure not in self.measures or fhir_type != self.fhir_type:
            return False
        if self.kind == APPROXIMATION:
            return loss.path == self.relative_path and self.accepts in (loss.kind, str(loss))
        if self.kind == FACT:
            if loss.kind not in FACT_COVERS.get(self.fact, set()):
                return False
            if self.fact == ONLY_FORM:
                # The slots of a choice left out: `value` covers `valueString` when the choice keeps one form.
                base = self.relative_path
                return loss.path.startswith(base) and loss.path != base
            return loss.path == self.relative_path
        return False

    def describe(self) -> str:
        """The declaration in plain words, as a result lists it."""
        if self.kind == FACT and self.fact == SAME_ANSWER:
            return (f"Declared fact: {', '.join(self.measures)} gives the same answer over these tables as over their "
                    f"FHIR for {self.value.replace('/', ' to ')}.")
        if self.kind == FACT:
            what = {SINGLE_ELEMENT: "holds at most one element", ALL_MATCH: "always passes the ViewDefinition's filter",
                    ONLY_FORM: "is only ever in the form the ViewDefinition keeps",
                    PRECISION: f"is always at least {self.value} precise"}[self.fact]
            return f"Declared fact: {self.path} {what}."
        if self.kind == APPROXIMATION and self.accepts == lb.ABSENT:
            return f"Approximation: {self.path} is not kept, and is held as null, so results may differ." + \
                (f" ({self.why})" if self.why else "")
        if self.kind == APPROXIMATION:
            return f"Approximation: the loss {self.accepts} on {self.path} is accepted, so results may differ." + \
                (f" ({self.why})" if self.why else "")
        return f"Assertion: column {self.column!r} of {self.view} equals {self.path}."

    def to_dict(self) -> dict[str, Any]:
        out = {"kind": self.kind, "path": self.path, "measures": list(self.measures)}
        for key in ("fact", "value", "accepts", "view", "column", "equals", "why"):
            v = getattr(self, key)
            if v:
                out[key] = v
        return out


def _declaration(raw: Mapping[str, Any], where: str) -> Declaration:
    kind = raw.get("kind")
    path = raw.get("path") or raw.get("equals")
    measures = raw.get("measures")
    if kind not in (FACT, APPROXIMATION, ASSERTION):
        raise DeclarationError(f"{where}: kind must be fact, approximation or assertion, not {kind!r}")
    same_answer = kind == FACT and raw.get("fact") == SAME_ANSWER
    if same_answer:
        path = path or ""
    elif not isinstance(path, str) or not path:
        raise DeclarationError(f"{where}: a declaration names its path")
    if not isinstance(measures, list) or not measures or not all(isinstance(m, str) for m in measures):
        raise DeclarationError(f"{where}: a declaration names the measures it covers; there is no global declaration")
    d = Declaration(kind=kind, path=path, measures=tuple(measures), fact=raw.get("fact"), value=raw.get("value"),
                    accepts=raw.get("accepts"), view=raw.get("view"), column=raw.get("column"),
                    equals=raw.get("equals"), why=raw.get("why", ""))
    if kind == FACT and d.fact not in FACT_COVERS:
        raise DeclarationError(f"{where}: a fact is one of {', '.join(sorted(FACT_COVERS))}, not {d.fact!r}")
    if same_answer and d.path:
        raise DeclarationError(f"{where}: a same-answer fact names its measures, not a path")
    if same_answer and (not d.value or d.value.count("/") != 1):
        raise DeclarationError(f"{where}: a same-answer fact names its period as <start>/<end>")
    if kind == FACT and d.fact == PRECISION and d.value not in PRECISIONS:
        raise DeclarationError(f"{where}: a precision fact names one of {', '.join(PRECISIONS)}")
    if kind == APPROXIMATION and not d.accepts:
        raise DeclarationError(f"{where}: an approximation names the loss it accepts")
    if kind == ASSERTION and not (d.view and d.column and d.equals):
        raise DeclarationError(f"{where}: an assertion names its view, its column and the FHIR path it equals")
    return d


def read_declarations(source: str | FilePath | Mapping[str, Any]) -> tuple[Declaration, ...]:
    """BIND-VIEWDEF-DECLARE: the declarations in a ``declarations.json`` file, or in its parsed content."""
    if isinstance(source, Mapping):
        raw, where = source, "declarations"
    else:
        with open(source, encoding="utf-8") as fh:
            raw, where = json.load(fh), str(source)
    items = raw.get("declarations")
    if not isinstance(items, list):
        raise DeclarationError(f"{where}: the file holds a list under 'declarations'")
    return tuple(_declaration(d, f"{where}, declaration {i + 1}") for i, d in enumerate(items))


def digest(declarations: Iterable[Declaration]) -> str:
    """A digest of ``declarations``, part of a resolver's identity, so a kept result is tied to them."""
    text = json.dumps(sorted((d.to_dict() for d in declarations), key=json.dumps), sort_keys=True)
    return hashlib.sha256(text.encode()).hexdigest()[:16]


def assertions_for(view: str, declarations: Sequence[Declaration]) -> dict[str, str]:
    """The FHIR path, without its type, that each asserted column of ``view`` equals."""
    out = {}
    for d in declarations:
        if d.kind == ASSERTION and d.view == view:
            out[d.column] = d.relative_path
    return out


@dataclass(frozen=True)
class FactCheck:
    """BIND-VIEWDEF-DECLARE: the result of checking one declaration against FHIR. ``violations`` counts the resources
    that break it."""
    declaration: Declaration
    violations: int
    detail: str = ""

    @property
    def holds(self) -> bool:
        return self.violations == 0


def violations_sql(d: Declaration, *, view, loss: lb.Loss | None, relation: str, struct, table: str | None = None,
                   key_column: str | None = None) -> str:
    """BIND-VIEWDEF-DECLARE: a query counting, as ``violations``, the resources in ``relation`` (FHIR on the data
    contract, with ``resource`` of type ``struct``) that break ``d``. ``view`` is the ViewDefinition the declaration is
    about and ``loss`` the loss it covers: a subset with its criterion, or, for ``only-form``, the ``arm-only`` loss
    naming the form kept. An assertion also needs the ``table`` the view made and its ``key_column``."""
    from cql_databricks.compiler.reshape import _ident  # the client's one quoting rule (EMIT-SQL-LITERAL)

    from . import fhirpath as fp
    from .forward import ForwardError, _Compiler, _Val

    c = _Compiler(view)
    root = _Val("`r`.`resource`", struct, False)
    env = {"rowIndex": "0"}

    def at(path: str) -> "_Val":
        return c.path(fp.parse(path), root, env) if path else root

    def count(condition: str) -> str:
        return f"SELECT count(*) AS violations FROM {relation} AS `r` WHERE {condition}"

    if d.kind == ASSERTION:
        if table is None or key_column is None:
            raise DeclarationError(f"{d.describe()} is checked against the table the view made")
        v = at(d.relative_path)
        value = c.one(v)
        return (f"SELECT count(*) AS violations FROM (SELECT `r`.`resource`.`id` AS k, CAST({value} AS STRING) AS v "
                f"FROM {relation} AS `r`) AS f FULL OUTER JOIN (SELECT CAST({_ident(key_column)} AS STRING) AS k, "
                f"CAST({_ident(d.column)} AS STRING) AS v FROM {table}) AS t ON f.k = t.k WHERE NOT (f.v <=> t.v)")
    if d.fact == SINGLE_ELEMENT:
        v = at(d.relative_path)
        return count(f"coalesce(size({v.sql}) > 1, false)" if v.many else "false")
    if d.fact == PRECISION:
        v = at(d.relative_path)
        n = ISO_LENGTH[d.value]
        x = c.var()

        def short(s: str) -> str:
            # FHIR R4 dateTime: an offset (`Z` or `+hh:mm`) may follow the time, and tells nothing of its precision.
            return f"length(regexp_replace({s}, '(Z|[+-][0-9][0-9]:[0-9][0-9])$', '')) < {n}"

        cond = f"exists({v.sql}, {x} -> {short(x)})" if v.many else short(v.sql)
        return count(f"coalesce({cond}, false)")
    if d.fact == ALL_MATCH:
        if loss is None or loss.criterion is None:
            raise DeclarationError(f"{d.describe()} covers a loss with no criterion to check")
        if not loss.element and not loss.path:
            return count(f"NOT coalesce({c.boolean(loss.criterion, root, env)}, false)")
        v = at(loss.path)
        x = c.var()
        cond = c.boolean(loss.criterion, _Val(x, v.dtype, False), env)
        items = v.sql if v.many else f"array({v.sql})"
        return count(f"coalesce(exists({items}, {x} -> NOT coalesce({cond}, false)), false)")
    if d.fact == ONLY_FORM:
        base = d.relative_path
        parent = base.rsplit(".", 1)[0] if "." in base else ""
        name = base.rsplit(".", 1)[-1]
        holder = at(parent)
        fields = {f.name: f.dataType for f in getattr(holder.dtype, "fields", ())}
        kept = loss.detail if loss is not None else ""
        others = [f for f in fields if f.startswith(name) and f != name + kept[:1].upper() + kept[1:]
                  and f[len(name):][:1].isupper()]
        if not others:
            return count("false")
        tests = []
        for f in others:
            try:
                tests.append(c.exists(c.member(holder, f, None)))
            except ForwardError:
                continue
        return count(" OR ".join(tests) or "false")
    raise DeclarationError(f"{d.describe()} has no check")
