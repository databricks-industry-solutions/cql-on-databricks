"""BIND-VIEWDEF-SUBSET: read SQL on FHIR v2 ViewDefinitions into a model, accepting only the allowlisted part.

A ViewDefinition outside the allowlist is refused with :class:`ViewDefinitionUnsupported`, naming it and the construct.
A column whose path uses a function outside the allowlist is kept as opaque: it holds data, but no FHIR path is known to
hold that data, so nothing reads it unless an assertion says which path it equals (`BIND-VIEWDEF-DECLARE`). A ``where``
or a ``forEach`` path outside the allowlist refuses the whole ViewDefinition, since the rows it keeps can't be told.

Constants are substituted as literals. ``%rowIndex`` stays a variable: it is the index of the current ``forEach``
element.
"""
from __future__ import annotations

import json
from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field
from pathlib import Path as FilePath
from typing import Any

from . import fhirpath as fp

#: BIND-VIEWDEF-SUBSET: the functions a column path may call and still be rebuilt.
COLUMN_FUNCTIONS = frozenset({"ofType", "extension", "where", "first", "getResourceKey", "getReferenceKey"})

#: BIND-VIEWDEF-SUBSET: the functions a ``where`` criterion, a ``forEach`` path or a ``.where(...)`` filter may call.
FILTER_FUNCTIONS = frozenset({"ofType", "extension", "where", "first", "exists", "empty", "not"})

#: BIND-VIEWDEF-SUBSET: functions that refuse the ViewDefinition wherever they stand.
REFUSED_FUNCTIONS = frozenset({"resolve", "repeat"})

ROW_INDEX = "rowIndex"

#: BIND-VIEWDEF-SUBSET: a column whose path is ``exists()`` alone, in a ``forEachOrNull``, is true for an element and
#: false for the row of a resource with none, so it marks each element present.
PRESENCE = fp.Path((fp.Call("exists"),))


class ViewDefinitionUnsupported(ValueError):
    """BIND-VIEWDEF-SUBSET: a ViewDefinition the reader refuses, naming it and the construct."""

    def __init__(self, view: str, construct: str, fix: str = "") -> None:
        self.view = view
        self.construct = construct
        super().__init__(f"ViewDefinition {view!r} uses {construct}, which this reader does not accept"
                         + (f". {fix}" if fix else ""))


@dataclass(frozen=True, kw_only=True)
class Column:
    """One output column. ``expr`` is None for an opaque column, whose ``opaque`` says why. ``tags`` holds the column's
    ``tag`` entries as ``(name, value)`` pairs, metadata the specification leaves to implementations."""
    name: str
    path: str
    expr: fp.Expr | None
    collection: bool = False
    type: str | None = None
    opaque: str | None = None
    tags: tuple[tuple[str, str], ...] = ()

    def tag(self, name: str) -> str | None:
        """The value of the column's tag ``name``, or None."""
        return next((v for k, v in self.tags if k == name), None)


@dataclass(frozen=True, kw_only=True)
class Select:
    """One select node. ``for_each`` is the path its rows iterate, relative to the parent's context, or None.
    ``or_null`` is true for ``forEachOrNull``. Nested selects without a ``forEach`` add columns in the same context."""
    columns: tuple[Column, ...] = ()
    selects: tuple["Select", ...] = ()
    for_each: fp.Path | None = None
    for_each_text: str | None = None
    or_null: bool = False


@dataclass(frozen=True, kw_only=True)
class ViewDefinition:
    """A ViewDefinition the reader accepted. ``source`` says where it was read from, for messages."""
    name: str
    resource: str
    select: Select
    where: tuple[fp.Expr, ...] = ()
    where_text: tuple[str, ...] = ()
    constants: Mapping[str, fp.Literal] = field(default_factory=dict)
    source: str = ""
    raw: Mapping[str, Any] = field(default_factory=dict, repr=False, compare=False)

    def columns(self) -> list[Column]:
        """Every column, in output order."""
        out: list[Column] = []

        def walk(sel: Select) -> None:
            out.extend(sel.columns)
            for child in sel.selects:
                walk(child)
        walk(self.select)
        return out


def _constant(view: str, raw: Mapping[str, Any]) -> fp.Literal:
    values = [(k, v) for k, v in raw.items() if k.startswith("value")]
    if len(values) != 1:
        raise ViewDefinitionUnsupported(view, f"the constant {raw.get('name')!r} with {len(values)} values")
    key, value = values[0]
    if key in ("valueInteger", "valuePositiveInt", "valueUnsignedInt", "valueInteger64"):
        return fp.Literal(int(value))
    if key == "valueDecimal":
        return fp.Literal(float(value))
    if key == "valueBoolean":
        return fp.Literal(bool(value))
    if isinstance(value, str):
        return fp.Literal(value)
    raise ViewDefinitionUnsupported(view, f"the constant {raw.get('name')!r} of type {key}")


def _check_functions(view: str, expr: fp.Expr, allowed: frozenset[str], where: str) -> str | None:
    """The first function outside ``allowed``, or None. A refused function raises."""
    names = fp.functions(expr)
    refused = names & REFUSED_FUNCTIONS
    if refused:
        raise ViewDefinitionUnsupported(view, f"{sorted(refused)[0]}() in {where}")
    outside = sorted(names - allowed)
    return outside[0] if outside else None


def _check_variables(view: str, expr: fp.Expr, where: str) -> None:
    unknown = sorted(fp.variables(expr) - {ROW_INDEX})
    if unknown:
        raise ViewDefinitionUnsupported(view, f"the variable %{unknown[0]} in {where}",
                                        "Declare it as a constant of the ViewDefinition")


def _filter_expr(view: str, text: str, constants: dict[str, fp.Literal], where: str) -> fp.Expr:
    """A ``where`` criterion or a ``forEach`` path: parsed, constants substituted, and refused if outside the subset."""
    try:
        expr = fp.substitute(fp.parse(text), constants)
    except fp.FhirPathUnsupported as e:
        raise ViewDefinitionUnsupported(view, f"{e} in {where} {text!r}") from e
    _check_variables(view, expr, where)
    outside = _check_functions(view, expr, FILTER_FUNCTIONS | {"getResourceKey", "getReferenceKey"}, where)
    if outside:
        raise ViewDefinitionUnsupported(view, f"{outside}() in {where} {text!r}")
    for inner in _where_args(expr):
        _check_simple(view, inner, text, where)
    return expr


def _where_args(expr: fp.Expr) -> list[fp.Expr]:
    """The criteria inside every ``.where(...)``, ``.exists(...)`` in ``expr``."""
    out: list[fp.Expr] = []
    if isinstance(expr, fp.Binary):
        return _where_args(expr.left) + _where_args(expr.right)
    if isinstance(expr, fp.Path):
        for s in expr.steps:
            if isinstance(s, fp.Call):
                if s.name in ("where", "exists") and s.args:
                    out.append(s.args[0])
                for a in s.args:
                    out.extend(_where_args(a))
    return out


def _check_simple(view: str, expr: fp.Expr, text: str, where: str) -> None:
    """BIND-VIEWDEF-SUBSET: ``<simple>``: a path compared with a literal, a boolean path, or a path ending in
    ``exists``, ``empty`` or ``not``, joined by ``and`` or ``or``."""
    if isinstance(expr, fp.Binary):
        if expr.op in ("and", "or"):
            _check_simple(view, expr.left, text, where)
            _check_simple(view, expr.right, text, where)
            return
        sides = (expr.left, expr.right)
        if any(isinstance(s, fp.Path) for s in sides) and any(isinstance(s, fp.Literal) for s in sides):
            return
        raise ViewDefinitionUnsupported(view, f"a comparison of two paths or two literals in {where} {text!r}")
    if isinstance(expr, fp.Path):
        # A path to a boolean, or one ending in exists(), empty() or not(). Whether a bare path is a boolean is
        # known from the model, when the view runs forward or is rebuilt.
        return
    if isinstance(expr, fp.Literal) and isinstance(expr.value, bool):
        return
    raise ViewDefinitionUnsupported(view, f"the criterion {fp.render(expr)!r} in {where} {text!r}",
                                    "A criterion compares a path with a literal, or is a boolean path")


def _column(view: str, raw: Mapping[str, Any], constants: dict[str, fp.Literal]) -> Column:
    name, text = raw.get("name"), raw.get("path")
    if not isinstance(name, str) or not isinstance(text, str):
        raise ViewDefinitionUnsupported(view, f"a column without a name and a path: {dict(raw)!r}")
    tags = []
    for t in raw.get("tag") or ():
        if not isinstance(t, Mapping) or not isinstance(t.get("name"), str) or not isinstance(t.get("value"), str):
            raise ViewDefinitionUnsupported(view, f"column {name!r}: a tag without a name and a value: {t!r}")
        tags.append((t["name"], t["value"]))
    base = dict(name=name, path=text, collection=bool(raw.get("collection", False)), type=raw.get("type"),
                tags=tuple(tags))
    try:
        expr = fp.substitute(fp.parse(text), constants)
    except fp.FhirPathUnsupported as e:
        return Column(**base, expr=None, opaque=str(e))
    _check_variables(view, expr, f"column {name!r}")
    if expr == PRESENCE:
        return Column(**base, expr=expr)
    outside = _check_functions(view, expr, COLUMN_FUNCTIONS, f"column {name!r}")
    if outside:
        return Column(**base, expr=None, opaque=f"the function {outside}()")
    if isinstance(expr, fp.Binary) or isinstance(expr, fp.Literal):
        return Column(**base, expr=None, opaque="a computed value")
    for inner in _where_args(expr):
        _check_simple(view, inner, text, f"column {name!r}")
    return Column(**base, expr=expr)


def _select(view: str, raw: Mapping[str, Any], constants: dict[str, fp.Literal]) -> Select:
    for key in ("unionAll", "repeat"):
        if key in raw:
            raise ViewDefinitionUnsupported(view, key)
    unknown = sorted(set(raw) - {"column", "select", "forEach", "forEachOrNull"})
    if unknown:
        raise ViewDefinitionUnsupported(view, f"the select key {unknown[0]!r}")
    if "forEach" in raw and "forEachOrNull" in raw:
        raise ViewDefinitionUnsupported(view, "forEach and forEachOrNull on one select")
    text = raw.get("forEach", raw.get("forEachOrNull"))
    for_each = None
    if text is not None:
        expr = _filter_expr(view, text, constants, "forEach")
        if not isinstance(expr, fp.Path):
            raise ViewDefinitionUnsupported(view, f"the forEach expression {text!r}")
        for_each = expr
    return Select(columns=tuple(_column(view, c, constants) for c in raw.get("column") or ()),
                  selects=tuple(_select(view, s, constants) for s in raw.get("select") or ()),
                  for_each=for_each, for_each_text=text, or_null="forEachOrNull" in raw)


def read_view_definition(raw: Mapping[str, Any], *, source: str = "",
                         modeled: Iterable[str] | None = None) -> ViewDefinition:
    """BIND-VIEWDEF-SUBSET: one ViewDefinition, as JSON, read into the model. ``modeled`` lists the FHIR types the
    compiler models; a ViewDefinition over another type is refused."""
    if raw.get("resourceType") not in (None, "ViewDefinition"):
        raise ViewDefinitionUnsupported(str(raw.get("name") or source), f"resourceType {raw.get('resourceType')!r}")
    name = str(raw.get("name") or raw.get("id") or source or "<unnamed>")
    resource = raw.get("resource")
    if not isinstance(resource, str):
        raise ViewDefinitionUnsupported(name, "no resource type")
    if modeled is not None and resource not in set(modeled):
        raise ViewDefinitionUnsupported(name, f"the resource type {resource}, which the compiler does not model")
    versions = raw.get("fhirVersion")
    if versions is not None and "4.0.1" not in (versions if isinstance(versions, list) else [versions]):
        raise ViewDefinitionUnsupported(name, f"fhirVersion {raw.get('fhirVersion')!r}; the compiler models FHIR R4")
    constants: dict[str, fp.Literal] = {}
    for c in raw.get("constant") or ():
        if not isinstance(c, Mapping) or not isinstance(c.get("name"), str):
            raise ViewDefinitionUnsupported(name, f"the constant {c!r}")
        constants[c["name"]] = _constant(name, c)
    wheres = [w.get("path") for w in raw.get("where") or ()]
    if any(not isinstance(w, str) for w in wheres):
        raise ViewDefinitionUnsupported(name, "a where without a path")
    where = tuple(_filter_expr(name, w, constants, "where") for w in wheres)
    for w, text in zip(where, wheres):
        _check_simple(name, w, text, "where")
    root = Select(selects=tuple(_select(name, s, constants) for s in raw.get("select") or ()))
    if not root.selects:
        raise ViewDefinitionUnsupported(name, "no select")
    view = ViewDefinition(name=name, resource=resource, select=root, where=where, where_text=tuple(wheres),
                          constants=constants, source=source, raw=raw)
    names = [c.name for c in view.columns()]
    dupes = sorted({n for n in names if names.count(n) > 1})
    if dupes:
        raise ViewDefinitionUnsupported(name, f"the column name {dupes[0]!r} twice")
    return view


def read_view_definitions(paths: Iterable[str | FilePath], *,
                          modeled: Iterable[str] | None = None) -> list[ViewDefinition]:
    """BIND-VIEWDEF-SUBSET: every ViewDefinition in ``paths``: files of one ViewDefinition each, or folders of them
    (``*.json``). The first refusal raises."""
    files: list[FilePath] = []
    for p in paths:
        p = FilePath(p)
        files.extend(sorted(p.glob("*.json")) if p.is_dir() else [p])
    out = []
    for f in files:
        with open(f, encoding="utf-8") as fh:
            out.append(read_view_definition(json.load(fh), source=str(f), modeled=modeled))
    return out
