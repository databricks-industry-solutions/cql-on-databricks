"""BIND-VIEWDEF-FORWARD: run a ViewDefinition forward, from a relation on the data contract to the table it describes.

The forward query is Spark SQL over the relation's ``resource`` struct. A ``forEach`` is a ``LATERAL VIEW posexplode``,
``forEachOrNull`` its ``OUTER`` form, and selects side by side make the cross product the specification defines. A
FHIRPath collection is an array, navigated with ``transform`` and ``filter``. A column that isn't a ``collection``
fails the query when its path holds more than one value, as the specification requires.

It runs the allowlisted part (`BIND-VIEWDEF-SUBSET`) and ``join()``, which opaque columns in the examples use. Any
other opaque column, and a path into an element the relation's struct doesn't hold, raises :class:`ForwardError`.
The forward run makes the tables for the round trip (`BIND-VIEWDEF-REBUILD`) and for the examples.
"""
from __future__ import annotations

from dataclasses import dataclass
from itertools import count

from cql_databricks.compiler.reshape import RESOURCE, _ident, _literal, sql_type

from . import fhirpath as fp
from .reader import ROW_INDEX, Column, Select, ViewDefinition


class ForwardError(ValueError):
    """BIND-VIEWDEF-FORWARD: a ViewDefinition the forward runner can't run, naming it and the path."""

    def __init__(self, view: str, what: str) -> None:
        super().__init__(f"ViewDefinition {view!r}: {what}")


@dataclass(frozen=True)
class _Val:
    """A FHIRPath value as SQL: one value of ``dtype``, or, when ``many``, an array of them. Null is empty."""
    sql: str
    dtype: object
    many: bool


def _fields(dtype):
    return {f.name: f.dataType for f in dtype.fields} if hasattr(dtype, "fields") else None


def _element(dtype):
    return dtype.elementType if hasattr(dtype, "elementType") else None


def _is_boolean(dtype) -> bool:
    return dtype is _BOOLEAN or (hasattr(dtype, "simpleString") and dtype.simpleString() == "boolean")


class _Bool:
    """The type of a computed boolean."""

    def simpleString(self) -> str:
        return "boolean"


class _Str:
    def simpleString(self) -> str:
        return "string"


class _Int:
    def simpleString(self) -> str:
        return "bigint"


_BOOLEAN, _STRING, _INTEGER = _Bool(), _Str(), _Int()


class _Compiler:
    def __init__(self, view: ViewDefinition) -> None:
        self.view = view
        self.names = count(1)

    def fail(self, what: str) -> ForwardError:
        return ForwardError(self.view.name, what)

    def var(self) -> str:
        return f"x{next(self.names)}"

    # -- values ---------------------------------------------------------------------------------------------

    def one(self, v: _Val) -> str:
        """``v`` as one value: null when empty, its value when one. A comparison of several values is empty."""
        if not v.many:
            return v.sql
        return f"CASE WHEN size({v.sql}) = 1 THEN {v.sql}[0] END"

    def exists(self, v: _Val) -> str:
        if v.many:
            return f"coalesce(size({v.sql}) > 0, false)"
        return f"({v.sql} IS NOT NULL)"

    def member(self, v: _Val, name: str, of_type: str | None) -> _Val:
        fields = _fields(v.dtype)
        if fields is None:
            raise self.fail(f"navigates to {name} on a value with no fields")
        if of_type is not None and name not in fields:
            name = name + of_type[:1].upper() + of_type[1:]
        if name not in fields:
            raise self.fail(f"navigates to {name}, which the data's struct does not hold")
        target = fields[name]
        elem = _element(target)
        if not v.many:
            sql = f"{v.sql}.{_ident(name)}"
            return _Val(sql, elem if elem is not None else target, elem is not None)
        x = self.var()
        inner = f"transform({v.sql}, {x} -> {x}.{_ident(name)})"
        if elem is not None:
            inner = f"flatten(filter({inner}, {x} -> {x} IS NOT NULL))"
            y = self.var()
            return _Val(f"filter({inner}, {y} -> {y} IS NOT NULL)", elem, True)
        y = self.var()
        return _Val(f"filter({inner}, {y} -> {y} IS NOT NULL)", target, True)

    def where(self, v: _Val, criterion: fp.Expr, env: dict[str, str]) -> _Val:
        x = self.var()
        cond = self.boolean(criterion, _Val(x, v.dtype, False), env)
        if v.many:
            return _Val(f"filter({v.sql}, {x} -> coalesce({cond}, false))", v.dtype, True)
        # One value: bind it once through a one-element array.
        return _Val(f"filter(array({v.sql}), {x} -> {x} IS NOT NULL AND coalesce({cond}, false))", v.dtype, True)

    def path(self, expr: fp.Path, ctx: _Val, env: dict[str, str]) -> _Val:
        v = ctx
        steps = list(expr.steps)
        i = 0
        while i < len(steps):
            s = steps[i]
            if isinstance(s, fp.Member):
                nxt = steps[i + 1] if i + 1 < len(steps) else None
                of_type = None
                if isinstance(nxt, fp.Call) and nxt.name == "ofType" and s.name not in (_fields(v.dtype) or {}):
                    of_type = _type_name(nxt)
                    i += 1
                v = self.member(v, s.name, of_type)
            elif isinstance(s, fp.Index):
                v = _Val(f"try_element_at({v.sql}, {s.n + 1})", v.dtype, False) if v.many else \
                    (v if s.n == 0 else _Val("NULL", v.dtype, False))
            elif s.name == "first":
                v = _Val(f"try_element_at({v.sql}, 1)", v.dtype, False) if v.many else v
            elif s.name == "where":
                v = self.where(v, s.args[0], env)
            elif s.name == "exists":
                target = self.where(v, s.args[0], env) if s.args else v
                v = _Val(self.exists(target), _BOOLEAN, False)
            elif s.name == "empty":
                v = _Val(f"NOT {self.exists(v)}", _BOOLEAN, False)
            elif s.name == "not":
                v = _Val(f"(NOT {self.one(v)})", _BOOLEAN, False)
            elif s.name == "extension":
                url = s.args[0] if s.args else None
                if not isinstance(url, fp.Literal) or not isinstance(url.value, str):
                    raise self.fail("calls extension() without a url")
                v = self.member(v, "extension", None)
                v = self.where(v, fp.Binary("=", fp.Path((fp.Member("url"),)), url), env)
            elif s.name == "ofType":
                raise self.fail(f"calls ofType() on a value that is not a choice: {fp.render(expr)}")
            elif s.name == "getResourceKey":
                v = self.member(v, "id", None)
            elif s.name == "getReferenceKey":
                ref = self.member(v, "reference", None)
                typed = _type_name(s) if s.args else None
                pattern = (f"(?:^|/){typed}/([^/]+)(?:/_history/[^/]+)?$" if typed
                           else r"([^/]+)(?:/_history/[^/]+)?$")
                x = self.var()
                key = f"nullif(regexp_extract({{}}, {_literal(pattern)}, 1), '')"
                if ref.many:
                    y = self.var()
                    v = _Val(f"filter(transform({ref.sql}, {x} -> {key.format(x)}), {y} -> {y} IS NOT NULL)",
                             _STRING, True)
                else:
                    v = _Val(key.format(ref.sql), _STRING, False)
            elif s.name == "join":
                sep = s.args[0] if s.args else fp.Literal("")
                if not isinstance(sep, fp.Literal) or not isinstance(sep.value, str):
                    raise self.fail("calls join() without a separator literal")
                items = v.sql if v.many else f"array({v.sql})"
                v = _Val(f"nullif(array_join({items}, {_literal(sep.value)}), '')", _STRING, False)
            else:
                raise self.fail(f"calls {s.name}(), which the forward runner does not run")
            i += 1
        return v

    def value(self, expr: fp.Expr, ctx: _Val, env: dict[str, str]) -> _Val:
        if isinstance(expr, fp.Literal):
            if isinstance(expr.value, bool):
                return _Val("true" if expr.value else "false", _BOOLEAN, False)
            if isinstance(expr.value, str):
                return _Val(_literal(expr.value), _STRING, False)
            return _Val(repr(expr.value), _INTEGER, False)
        if isinstance(expr, fp.Variable):
            if expr.name != ROW_INDEX:
                raise self.fail(f"uses the variable %{expr.name}")
            return _Val(env[ROW_INDEX], _INTEGER, False)
        if isinstance(expr, fp.Binary):
            return _Val(self.boolean(expr, ctx, env), _BOOLEAN, False)
        return self.path(expr, ctx, env)

    def boolean(self, expr: fp.Expr, ctx: _Val, env: dict[str, str]) -> str:
        if isinstance(expr, fp.Binary):
            if expr.op in ("and", "or"):
                return f"({self.boolean(expr.left, ctx, env)} {expr.op.upper()} {self.boolean(expr.right, ctx, env)})"
            left, right = self.value(expr.left, ctx, env), self.value(expr.right, ctx, env)
            op = "=" if expr.op == "=" else "!="
            return f"({self.one(left)} {op} {self.one(right)})"
        v = self.value(expr, ctx, env)
        if not _is_boolean(v.dtype):
            raise self.fail(f"uses {fp.render(expr)}, which is not a boolean, as a criterion")
        return self.one(v)

    # -- the view ---------------------------------------------------------------------------------------------

    def column(self, col: Column, ctx: _Val, env: dict[str, str]) -> str:
        expr = col.expr
        if expr is None:
            try:
                expr = fp.substitute(fp.parse(col.path), dict(self.view.constants))
            except fp.FhirPathUnsupported as e:
                raise self.fail(f"column {col.name!r}: {e}") from e
        v = self.value(expr, ctx, env)
        if col.collection:
            # An empty collection is an empty array, as the specification's tests expect.
            items = v.sql if v.many else f"CASE WHEN {v.sql} IS NULL THEN NULL ELSE array({v.sql}) END"
            return f"coalesce({items}, CAST(array() AS ARRAY<{sql_type(v.dtype)}>))"
        if not v.many:
            return v.sql
        message = _literal(f"ViewDefinition {self.view.name!r}: column {col.name!r} holds more than one value")
        return f"CASE WHEN size({v.sql}) > 1 THEN raise_error({message}) ELSE try_element_at({v.sql}, 1) END"

    def select(self, sel: Select, ctx: _Val, env: dict[str, str], laterals: list[str],
               out: list[str]) -> None:
        if sel.for_each is not None:
            arr = self.path(sel.for_each, ctx, env)
            x = self.var()
            items = arr.sql if arr.many else f"filter(array({arr.sql}), {x} -> {x} IS NOT NULL)"
            n = next(self.names)
            outer = "OUTER " if sel.or_null else ""
            laterals.append(f"LATERAL VIEW {outer}posexplode({items}) `t{n}` AS `i{n}`, `e{n}`")
            ctx = _Val(f"`e{n}`", arr.dtype, False)
            env = {**env, ROW_INDEX: f"coalesce(`i{n}`, 0)"}
        for col in sel.columns:
            out.append(f"{self.column(col, ctx, env)} AS {_ident(col.name)}")
        for child in sel.selects:
            self.select(child, ctx, env, laterals, out)


def _type_name(call: fp.Call) -> str:
    arg = call.args[0] if call.args else None
    if not isinstance(arg, fp.Path) or not all(isinstance(s, fp.Member) for s in arg.steps):
        raise ValueError(f"{call.name}() needs one type name")
    return arg.steps[-1].name


def forward_sql(view: ViewDefinition, *, relation: str, struct, keep_resource: bool = False) -> str:
    """BIND-VIEWDEF-FORWARD: the query that makes ``view``'s table from ``relation`` (quoted SQL), a relation on the
    data contract for ``view.resource``, whose ``resource`` struct is ``struct`` (a PySpark ``StructType``). With
    ``keep_resource``, each row also holds the resource it came from, as ``resource`` (`DATA-CANONICAL-MODEL`)."""
    c = _Compiler(view)
    root = _Val(f"`r`.{_ident(RESOURCE)}", struct, False)
    env = {ROW_INDEX: "0"}
    laterals: list[str] = []
    out: list[str] = []
    if keep_resource:
        out.append(f"{root.sql} AS {_ident(RESOURCE)}")
    c.select(view.select, root, env, laterals, out)
    where = [f"coalesce({c.boolean(w, root, env)}, false)" for w in view.where]
    sql = f"SELECT {', '.join(out)} FROM {relation} AS `r` {' '.join(laterals)}".rstrip()
    if where:
        sql += " WHERE " + " AND ".join(where)
    return sql
