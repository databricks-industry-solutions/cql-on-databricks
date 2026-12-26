"""BIND-VIEWDEF-REBUILD, BIND-VIEWDEF-LOSS: rebuild a FHIR type on the data contract from one ViewDefinition's table.

The rebuild is a query over the table the ViewDefinition made. It returns ``resource``, a struct of FHIR's fields
holding only the paths the ViewDefinition keeps, typed as the compiler's model types them (`BIND-CONTRACT`,
`DATA-MODEL-SUBSET`), and ``patient_id`` when the ViewDefinition keeps the patient's key (`DATA-SUBJECT-KEY`).
A run binds it without the reshape (`BIND-RESHAPE`), so a CQL path it leaves out fails the compile
(`DATA-PATH-IN-SCHEMA`). Every kept path carries the losses the ViewDefinition made (:mod:`.labels`).

How each construct comes back:

- A ``forEach`` select's rows are regrouped by the resource key into the list it iterates. With a ``%rowIndex``
  column the list keeps its order; without one it is sorted, and equal elements collapse (``unordered``).
  A ``forEach`` drops resources with no element (``subset``). A ``forEachOrNull`` keeps them, and drops an element
  none of whose kept values is set, since its row looks like the row of a resource with no element (``subset``).
  ``%rowIndex`` marks every element but the first. A column ``exists()`` marks every element, so none is dropped.
- A column whose path crosses a list without a ``forEach`` makes a one-element list: ``first-only`` for a single
  value, ``merged`` for a ``collection`` column.
- ``.where(...)`` keeps the elements that passed (``subset``). What the criterion fixes is filled in where no column
  keeps it, since every kept element holds it: ``system = 'x'`` fills ``system``, and ``coding.exists(code = 'x')``
  fills one coding with that code (a ``subset`` of the codings). ``profile = 'x'`` on a list of values fills the list
  with ``x`` alone, since FHIRPath equality holds only for a list of one equal value. A view ``where`` fills the
  resource the same way. So
  running the ViewDefinition forward over the rebuild passes the same filters.
- ``ofType(T)`` fills the ``<name>T`` slot (``arm-only``). ``extension('url')`` fills an extension with that ``url``.
- ``getResourceKey()`` (or the path ``id``) fills ``id``; ``getReferenceKey(T)`` fills ``reference`` as ``T/<key>``.
  A column a table numbers its own rows by holds a surrogate key, so the ``id`` or ``reference`` it fills is
  ``opaque``.
- A date or time held as SQL ``DATE`` or ``TIMESTAMP`` becomes a FHIR string at the precision of that type, never
  finer (``truncated``). A ``DATE`` is a FHIR date, ``YYYY-MM-DD``, never a dateTime.
- An opaque column fills nothing.

The SQL uses grouping and ``collect_set`` / ``collect_list`` only, no lambda. Every identifier is quoted, and every
value is a quoted literal (`EMIT-SQL-LITERAL`).
"""
from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field

# The client's one quoting rule for identifiers and string literals (EMIT-SQL-LITERAL).
from cql_databricks.compiler.reshape import PATIENT_ID, RESOURCE, _ident, _literal, quote_name

from . import fhirpath as fp
from . import labels as lb
from .reader import PRESENCE, ROW_INDEX, Column, Select, ViewDefinition

#: DATA-SUBJECT-KEY: the reference fields a Patient-compartment resource names its patient in.
SUBJECT_REFERENCES = ("subject", "patient", "beneficiary", "for")

_INTEGRAL = ("tinyint", "smallint", "int", "integer", "bigint", "long", "short", "byte")
_NUMERIC = _INTEGRAL + ("float", "double", "real")


class RebuildError(ValueError):
    """BIND-VIEWDEF-REBUILD: a ViewDefinition that can't be rebuilt, naming it, the column or path, and the fix."""

    def __init__(self, view: str, what: str, fix: str = "") -> None:
        self.view = view
        super().__init__(f"ViewDefinition {view!r}: {what}" + (f". {fix}" if fix else ""))


@dataclass(frozen=True, kw_only=True)
class Rebuild:
    """BIND-VIEWDEF-REBUILD: one FHIR type rebuilt from one ViewDefinition's ``table``. ``sql`` is the query, with
    ``patient_id`` first when ``has_patient_id``, then ``resource``."""
    fhir_type: str
    view: str
    table: str
    sql: str
    labels: lb.PathLabels
    opaque: tuple[Column, ...] = ()
    has_patient_id: bool = False


# ---------------------------------------------------------------------------------------------------------------
# The model's types: duck-typed PySpark types, so this module imports no PySpark.
# ---------------------------------------------------------------------------------------------------------------

def _fields(dtype) -> dict[str, object] | None:
    return {f.name: f.dataType for f in dtype.fields} if hasattr(dtype, "fields") else None


def _element(dtype):
    return dtype.elementType if hasattr(dtype, "elementType") else None


def _is_primitive(dtype) -> bool:
    return dtype is not None and _fields(dtype) is None and _element(dtype) is None


def _filled(literal, dtype) -> str:
    """The value a filter fixes, at the model's type ``dtype``: a primitive, or a list of one."""
    value = literal.value
    lit = _literal(value) if isinstance(value, str) else str(value).lower()
    if _is_primitive(dtype):
        return f"CAST({lit} AS {dtype.simpleString().upper()})"
    # FHIRPath N1 6.1.1 Equals: a list equals one value only when it holds that value alone.
    return f"array(CAST({lit} AS {_element(dtype).simpleString().upper()}))"


def _primitive_name(dtype) -> str:
    return dtype.simpleString().lower()


def _join(parent: str, name: str) -> str:
    return f"{parent}.{name}" if parent else name


# ---------------------------------------------------------------------------------------------------------------
# Paths to segments
# ---------------------------------------------------------------------------------------------------------------

@dataclass
class _Seg:
    """One step down the FHIR tree: an element, with the filters and cuts applied to it."""
    name: str
    of_type: str | None = None
    filters: list[fp.Expr] = field(default_factory=list)
    first: bool = False
    extension_url: str | None = None


def _type_arg(view: str, call: fp.Call) -> str:
    arg = call.args[0] if len(call.args) == 1 else None
    if not isinstance(arg, fp.Path) or not arg.steps or not all(isinstance(s, fp.Member) for s in arg.steps):
        raise RebuildError(view, f"{call.name}() needs one type name")
    return arg.steps[-1].name


def _segments(view: str, what: str, path: fp.Path) -> tuple[list[_Seg], tuple[str, ...]]:
    """The segments of ``path`` and its terminal: ``()``, ``("key",)`` or ``("refkey", T)``."""
    segs: list[_Seg] = []
    terminal: tuple[str, ...] = ()
    for step in path.steps:
        if terminal:
            raise RebuildError(view, f"{what} continues after {terminal[0]}")
        if isinstance(step, fp.Member):
            segs.append(_Seg(step.name))
        elif isinstance(step, fp.Index):
            if step.n != 0 or not segs:
                raise RebuildError(view, f"{what} uses the indexer [{step.n}]", "Use [0] or first()")
            segs[-1].first = True
        elif step.name == "ofType":
            if not segs:
                raise RebuildError(view, f"{what} calls ofType() on the resource")
            segs[-1].of_type = _type_arg(view, step)
        elif step.name == "extension":
            if len(step.args) != 1 or not isinstance(step.args[0], fp.Literal) \
                    or not isinstance(step.args[0].value, str):
                raise RebuildError(view, f"{what} calls extension() without a url")
            segs.append(_Seg("extension", extension_url=step.args[0].value))
        elif step.name == "where":
            if not segs or segs[-1].first:
                raise RebuildError(view, f"{what} filters with where() where no list is filtered")
            segs[-1].filters.append(step.args[0])
        elif step.name == "first":
            if not segs:
                raise RebuildError(view, f"{what} calls first() on the resource")
            segs[-1].first = True
        elif step.name == "getResourceKey":
            terminal = ("key",)
        elif step.name == "getReferenceKey":
            if not step.args:
                raise RebuildError(view, f"{what} calls getReferenceKey() without a type",
                                   "Name the type, as getReferenceKey(Patient), so the reference can be rebuilt")
            terminal = ("refkey", _type_arg(view, step))
        else:
            raise RebuildError(view, f"{what} calls {step.name}()")
    return segs, terminal


def _equalities(expr: fp.Expr) -> dict[str, fp.Literal]:
    """The ``child = literal`` conjuncts of a criterion, by child name."""
    if isinstance(expr, fp.Binary) and expr.op == "and":
        return {**_equalities(expr.left), **_equalities(expr.right)}
    if isinstance(expr, fp.Binary) and expr.op == "=":
        a, b = expr.left, expr.right
        if isinstance(b, fp.Path):
            a, b = b, a
        if isinstance(a, fp.Path) and len(a.steps) == 1 and isinstance(a.steps[0], fp.Member) \
                and isinstance(b, fp.Literal):
            return {a.steps[0].name: b}
    return {}


def _witness(expr: fp.Expr) -> dict:
    """What every element that passes ``expr`` holds, as a tree of child names ending in literals: ``code = 'x'``
    gives ``{code: 'x'}``, ``coding.exists(code = 'x')`` gives ``{coding: {code: 'x'}}``. A criterion that fixes
    nothing (``or``, ``!=``, ``empty()``) gives nothing."""
    if isinstance(expr, fp.Binary) and expr.op == "and":
        return _merge(_witness(expr.left), _witness(expr.right))
    if isinstance(expr, fp.Binary) and expr.op == "=":
        a, b = expr.left, expr.right
        if isinstance(b, fp.Path):
            a, b = b, a
        if isinstance(a, fp.Path) and isinstance(b, fp.Literal) and a.steps \
                and all(isinstance(x, fp.Member) for x in a.steps):
            return _nest([x.name for x in a.steps], b)
        return {}
    if isinstance(expr, fp.Path) and expr.steps and isinstance(expr.steps[-1], fp.Call):
        steps = list(expr.steps)
        last = steps.pop()
        if last.name == "exists" and not last.args and steps and isinstance(steps[-1], fp.Call) \
                and steps[-1].name == "where":
            last = fp.Call("exists", steps.pop().args)
        if last.name == "exists" and last.args and steps and all(isinstance(x, fp.Member) for x in steps):
            inner = _witness(last.args[0])
            return _nest([x.name for x in steps], inner) if inner else {}
    return {}


def _sub_criterion(expr: fp.Expr, name: str) -> fp.Expr | None:
    """The part of a criterion on child ``name`` of each element it passes, relative to that child's elements:
    ``coding.exists(code = 'x')`` gives ``code = 'x'`` for ``coding``. None when the criterion says nothing of it."""
    if isinstance(expr, fp.Binary) and expr.op == "and":
        parts = [p for p in (_sub_criterion(expr.left, name), _sub_criterion(expr.right, name)) if p is not None]
        return parts[0] if len(parts) == 1 else (fp.Binary("and", *parts) if parts else None)
    if isinstance(expr, fp.Path) and expr.steps and isinstance(expr.steps[0], fp.Member) and expr.steps[0].name == name:
        rest = expr.steps[1:]
        if len(rest) == 1 and isinstance(rest[0], fp.Call) and rest[0].name == "exists" and rest[0].args:
            return rest[0].args[0]
        if not rest:
            return None
        return fp.Path(rest)
    return None


def _nest(names: list[str], leaf) -> dict:
    out = leaf
    for name in reversed(names):
        out = {name: out}
    return out


def _merge(a: dict, b: dict) -> dict:
    out = dict(a)
    for k, v in b.items():
        if k not in out:
            out[k] = v
        elif isinstance(out[k], dict) and isinstance(v, dict):
            out[k] = _merge(out[k], v)
        elif out[k] != v:
            del out[k]
    return out


# ---------------------------------------------------------------------------------------------------------------
# The kept tree
# ---------------------------------------------------------------------------------------------------------------

@dataclass
class _Leaf:
    column: Column
    kind: str = "value"          # value, key or refkey
    ref_type: str | None = None


@dataclass
class _Branch:
    """One way a node's value is built: from a forEach select's rows, or inline from the columns that cross it."""
    key: tuple
    filters: tuple[fp.Expr, ...] = ()
    first: bool = False
    select: int | None = None
    children: dict[str, "_Node"] = field(default_factory=dict)
    leaf: _Leaf | None = None
    literals: dict[str, fp.Literal] = field(default_factory=dict)
    witness: bool = False        # holds only what a filter fixes, so it exists wherever its parent does


@dataclass
class _Node:
    name: str
    path: str
    dtype: object
    branches: dict[tuple, _Branch] = field(default_factory=dict)

    @property
    def is_list(self) -> bool:
        return _element(self.dtype) is not None

    @property
    def element(self):
        return _element(self.dtype) if self.is_list else self.dtype


@dataclass
class _SelectInfo:
    id: int
    select: Select
    parent: int | None
    own: list[str] = field(default_factory=list)     # column names in this select's own context
    children: list[int] = field(default_factory=list)
    index: str | None = None                          # the %rowIndex column
    presence: str | None = None                       # the exists() column of a forEachOrNull


class _Builder:
    def __init__(self, view: ViewDefinition, struct, table_types: Mapping[str, str],
                 assertions: Mapping[str, str], surrogate_keys: frozenset[str] = frozenset()) -> None:
        self.view = view
        self.surrogate_keys = surrogate_keys
        self.assertions = dict(assertions)
        self.name = view.name
        self.struct = struct
        self.types = {k: v.lower() for k, v in table_types.items()}
        self.root = _Node("", "", struct)
        self.root_branch = _Branch(key=("root",))
        self.root.branches[self.root_branch.key] = self.root_branch
        self.pairs: list[tuple[str, lb.Loss | None]] = [("", None)]
        self.opaque: list[Column] = []
        self.selects: dict[int, _SelectInfo] = {}
        self.key_column: str | None = None
        self.patient_column: str | None = None
        self.witnesses: list[tuple[_Branch, object, str, fp.Expr]] = []

    def loss(self, kind: str, path: str, detail: str = "", element: bool = False, criterion=None) -> None:
        self.pairs.append((path, lb.Loss(kind, path, detail, element, self.name, criterion)))

    def keep(self, path: str) -> None:
        self.pairs.append((path, None))

    # -- placement ------------------------------------------------------------------------------------------

    def child(self, branch: _Branch, parent: _Node, seg: _Seg, what: str) -> _Node:
        fields = _fields(parent.element)
        if fields is None:
            raise RebuildError(self.name, f"{what} navigates into {parent.path or self.view.resource}, which has no "
                                          f"fields")
        name = seg.name
        if seg.of_type is not None:
            slot = name + seg.of_type[:1].upper() + seg.of_type[1:]
            if name in fields:
                raise RebuildError(self.name, f"{what} calls ofType() on {_join(parent.path, name)}, which is not a "
                                              f"choice")
            if slot not in fields:
                raise RebuildError(self.name, f"{what}: {_join(parent.path, name)} has no {seg.of_type} form")
            self.loss(lb.ARM_ONLY, _join(parent.path, name), seg.of_type)
            name = slot
        elif name not in fields:
            raise RebuildError(self.name, f"{what} names {_join(parent.path, name)}, which the model of "
                                          f"{self.view.resource} does not have")
        node = branch.children.get(name)
        if node is None:
            node = branch.children[name] = _Node(name, _join(parent.path, name), fields[name])
        self.keep(node.path)
        return node

    def branch(self, node: _Node, seg: _Seg, select: int | None, what: str) -> _Branch:
        filters = list(seg.filters)
        if seg.extension_url is not None:
            filters.insert(0, fp.Binary("=", fp.Path((fp.Member("url"),)), fp.Literal(seg.extension_url)))
        key = (("select", select) if select is not None else ("inline",),
               tuple(fp.render(f) for f in filters), seg.first)
        existing = node.branches.get(key)
        if existing is not None:
            return existing
        if not node.is_list and node.branches:
            raise RebuildError(self.name, f"{what} keeps {node.path} a second way")
        if node.is_list and node.branches:
            self._check_disjoint(node, filters, what)
        b = _Branch(key=key, filters=tuple(filters), first=seg.first, select=select)
        for f in filters:
            self.witnesses.append((b, node.element, node.path, f))
            self.loss(lb.SUBSET, node.path, fp.render(f), element=True, criterion=f)
        if seg.first:
            self.loss(lb.FIRST_ONLY, node.path)
        node.branches[key] = b
        return b

    def apply_witness(self, branch: _Branch, elem, path: str, tree: dict, criterion: str,
                      witness_of: fp.Expr | None = None) -> None:
        """Fill what a filter fixes into ``branch``, where no column keeps it. The data a column keeps wins."""
        fields = _fields(elem) or {}
        for name, sub in tree.items():
            dtype = fields.get(name)
            if dtype is None or name in branch.children or name in branch.literals:
                continue
            target = _join(path, name)
            if isinstance(sub, fp.Literal):
                if _is_primitive(dtype) or _is_primitive(_element(dtype)):
                    branch.literals[name] = sub
                    self.keep(target)
                continue
            node = _Node(name, target, dtype)
            wb = _Branch(key=("witness",), witness=True)
            node.branches[wb.key] = wb
            self.apply_witness(wb, node.element, target, sub, criterion,
                               _sub_criterion(witness_of, name) if witness_of is not None else None)
            if wb.literals or wb.children:
                branch.children[name] = node
                self.keep(target)
                if node.is_list:
                    self.loss(lb.SUBSET, target, f"a witness of {criterion}", element=True, criterion=witness_of)

    def _check_disjoint(self, node: _Node, filters: list[fp.Expr], what: str) -> None:
        """Two branches of one list are allowed only when equality filters on one child keep them apart."""
        mine = {k: v.value for f in filters for k, v in _equalities(f).items()}
        for other in node.branches.values():
            theirs = {k: v.value for f in other.filters for k, v in _equalities(f).items()}
            if not any(k in theirs and theirs[k] != v for k, v in mine.items()):
                raise RebuildError(self.name, f"{what} keeps {node.path} a second way, and the two may hold the same "
                                              f"elements",
                                   "Keep each list once, or filter each on one child with different values")

    def place_context(self, branch: _Branch, node: _Node, segs: list[_Seg], select: int,
                      what: str) -> tuple[_Branch, _Node]:
        """Walk a forEach path from ``node``: lists crossed before its end merge; its end is the select's branch."""
        for i, seg in enumerate(segs):
            nxt = self.child(branch, node, seg, what)
            last = i == len(segs) - 1
            if last:
                branch = self.branch(nxt, seg, select, what)
            else:
                branch = self.branch(nxt, seg, None, what)
                if nxt.is_list and not seg.first:
                    self.loss(lb.MERGED, nxt.path)
            node = nxt
        return branch, node

    def place_column(self, info: _SelectInfo, branch: _Branch, node: _Node, col: Column) -> None:
        what = f"column {col.name!r}"
        if col.expr == PRESENCE:
            # BIND-VIEWDEF-SUBSET: true for each element of a forEachOrNull; elsewhere it holds nothing.
            if info.select.or_null:
                info.presence = col.name
            return
        if isinstance(col.expr, fp.Variable):
            if col.expr.name != ROW_INDEX:
                raise RebuildError(self.name, f"{what} is the variable %{col.expr.name}")
            info.index = col.name
            return
        if col.expr is None and col.name in self.assertions:
            # BIND-VIEWDEF-DECLARE: an assertion says this opaque column equals a FHIR path, so it fills that path.
            if info.parent is not None:
                raise RebuildError(self.name, f"{what} is asserted to equal a path, and it is inside a forEach",
                                   "Assert only a column at the top of the view")
            col = Column(name=col.name, path=col.path, expr=fp.parse(self.assertions[col.name]),
                         collection=col.collection, type=col.type)
        if col.expr is None or not isinstance(col.expr, fp.Path):
            self.opaque.append(col)
            return
        segs, terminal = _segments(self.name, what, col.expr)
        if terminal == ("key",):
            if segs or info.parent is not None or info.select.for_each is not None:
                raise RebuildError(self.name, f"{what} takes getResourceKey() inside a forEach or of an element")
            self._key(col)
            return
        if not segs:
            raise RebuildError(self.name, f"{what} has no path")
        if segs == [_Seg("id")] and info.select.for_each is None and info.parent is None and self.key_column is None:
            self._key(col)
            return
        for i, seg in enumerate(segs):
            nxt = self.child(branch, node, seg, what)
            last = i == len(segs) - 1 and not terminal
            if last:
                self._leaf(nxt, seg, col, what)
                return
            branch = self.branch(nxt, seg, None, what)
            if nxt.is_list and not seg.first:
                self.loss(lb.MERGED if col.collection else lb.FIRST_ONLY, nxt.path)
            node = nxt
        # A terminal getReferenceKey(T): ``reference`` under the element reached.
        ref = self.child(branch, node, _Seg("reference"), what)
        ref_branch = self.branch(ref, _Seg("reference"), None, what)
        if ref_branch.leaf is not None:
            raise RebuildError(self.name, f"{what} keeps {ref.path} a second time")
        ref_branch.leaf = _Leaf(col, "refkey", terminal[1])
        if col.name in self.surrogate_keys:
            self.loss(lb.OPAQUE, ref.path, "a surrogate key")
        self._source_type(col, "string")
        if terminal[1] == "Patient" and info.parent is None and info.select.for_each is None \
                and node.path in SUBJECT_REFERENCES and self.patient_column is None:
            self.patient_column = col.name

    def _key(self, col: Column) -> None:
        if self.key_column is not None:
            raise RebuildError(self.name, f"column {col.name!r} is a second resource key")
        self.key_column = col.name
        node = self.child(self.root_branch, self.root, _Seg("id"), f"column {col.name!r}")
        b = self.branch(node, _Seg("id"), None, f"column {col.name!r}")
        b.leaf = _Leaf(col, "key")
        if col.name in self.surrogate_keys:
            # BIND-VIEWDEF-LOSS: the table numbers its own rows, so the key is not the resource's id.
            self.loss(lb.OPAQUE, "id", "a surrogate key")
        if self.view.resource == "Patient":
            self.patient_column = col.name

    def _leaf(self, node: _Node, seg: _Seg, col: Column, what: str) -> None:
        elem = node.element
        if _fields(elem) is not None:
            self.opaque.append(Column(name=col.name, path=col.path, expr=None, collection=col.collection,
                                      type=col.type, opaque="a whole element in one column"))
            return
        b = self.branch(node, seg, None, what)
        if b.leaf is not None:
            raise RebuildError(self.name, f"{what} keeps {node.path} a second time")
        if node.is_list and not col.collection and not seg.first:
            self.loss(lb.FIRST_ONLY, node.path)
        if not node.is_list and col.collection:
            raise RebuildError(self.name, f"{what} is a collection of {node.path}, which holds one value")
        b.leaf = _Leaf(col)
        precision = self._source_type(col, _primitive_name(elem), collection=col.collection)
        if precision:
            self.loss(lb.TRUNCATED, node.path, precision)

    def _source_type(self, col: Column, target: str, collection: bool = False) -> str | None:
        """The SQL type of ``col`` in the table, checked against ``target``; the truncation it makes, if any."""
        source = self.types.get(col.name)
        if source is None:
            raise RebuildError(self.name, f"the table has no column {col.name!r}")
        if collection:
            if not source.startswith("array<"):
                raise RebuildError(self.name, f"column {col.name!r} is a collection, and the table holds it as "
                                              f"{source}")
            source = source[len("array<"):-1]
        base = source.split("(")[0]
        if target == "string":
            if base in ("date", "timestamp", "timestamp_ntz"):
                return "date" if base == "date" else "timestamp"
            if base == "string" or base in _NUMERIC or base in ("decimal", "boolean"):
                return None
        elif target in ("bigint", "int") and base in _INTEGRAL:
            return None
        elif target == "double" and (base in _NUMERIC or base == "decimal"):
            return None
        elif target == "boolean" and base == "boolean":
            return None
        raise RebuildError(self.name, f"column {col.name!r} is {source} in the table, and FHIR holds {target}",
                           "Give the column the type FHIR has")

    # -- the select tree ----------------------------------------------------------------------------------------

    def visit(self, sel: Select, info: _SelectInfo, branch: _Branch, node: _Node) -> None:
        for col in sel.columns:
            info.own.append(col.name)
            self.place_column(info, branch, node, col)
        for child in sel.selects:
            if child.for_each is None:
                self.visit(child, info, branch, node)
                continue
            cid = len(self.selects) + 1
            cinfo = _SelectInfo(cid, child, info.id)
            self.selects[cid] = cinfo
            info.children.append(cid)
            what = f"forEach {child.for_each_text!r}"
            segs, terminal = _segments(self.name, what, child.for_each)
            if terminal or not segs:
                raise RebuildError(self.name, f"{what} does not iterate an element")
            cbranch, cnode = self.place_context(branch, node, segs, cid, what)
            if _fields(cnode.element) is None:
                raise RebuildError(self.name, f"{what} iterates {cnode.path}, a list of primitive values",
                                   "Select the list as a collection column instead")
            if not child.or_null:
                self.loss(lb.SUBSET, node.path, f"exists({child.for_each_text})", element=bool(node.path),
                          criterion=fp.Path(child.for_each.steps + (fp.Call("exists"),)))
            self.visit(child, cinfo, cbranch, cnode)
            if cnode.is_list and cinfo.index is None:
                self.loss(lb.UNORDERED, cnode.path)
            if child.or_null and cinfo.presence is None:
                self.loss(lb.SUBSET, cnode.path, lb.KEPT_VALUE, element=True)
            if cnode.is_list and cinfo.index is None and not cinfo.own:
                self.loss(lb.MERGED, cnode.path)

    def build(self) -> None:
        root = _SelectInfo(0, self.view.select, None)
        self.selects[0] = root
        self.visit(self.view.select, root, self.root_branch, self.root)
        if self.key_column is None:
            raise RebuildError(self.name, "no column holds the resource key",
                               "Add a column with getResourceKey(), or the path id, at the top of the view")
        for w, text in zip(self.view.where, self.view.where_text):
            self.loss(lb.SUBSET, "", text, criterion=w)
            self.witnesses.append((self.root_branch, self.struct, "", w))
        for branch, elem, path, f in self.witnesses:
            self.apply_witness(branch, elem, path, _witness(f), fp.render(f), f)
        self.keep("resourceType")

    # -- SQL ------------------------------------------------------------------------------------------------

    def subtree_columns(self, sid: int) -> list[str]:
        info = self.selects[sid]
        out = list(info.own)
        for c in info.children:
            out += self.subtree_columns(c)
        return out

    def leaf_sql(self, leaf: _Leaf, target) -> str:
        col = _ident(leaf.column.name)
        if leaf.kind == "key":
            return f"CAST({col} AS STRING)"
        if leaf.kind == "refkey":
            return f"concat({_literal(leaf.ref_type + '/')}, CAST({col} AS STRING))"
        source = self.types[leaf.column.name]
        if leaf.column.collection:
            source = source[len("array<"):-1]
            if _primitive_name(target) == "string" and source.split("(")[0] in ("date", "timestamp", "timestamp_ntz"):
                raise RebuildError(self.name, f"column {leaf.column.name!r} is a collection of {source}",
                                   "Hold each date as a string")
            return f"CASE WHEN size({col}) > 0 THEN CAST({col} AS ARRAY<{target.simpleString()}>) END"
        base = source.split("(")[0]
        if _primitive_name(target) == "string" and base == "date":
            return f"date_format({col}, 'yyyy-MM-dd')"
        if _primitive_name(target) == "string" and base in ("timestamp", "timestamp_ntz"):
            utc = col if base == "timestamp_ntz" else f"to_utc_timestamp({col}, current_timezone())"
            return f"date_format({utc}, \"yyyy-MM-dd'T'HH:mm:ss.SSS'Z'\")"
        return f"CAST({col} AS {target.simpleString().upper()})"

    def element_sql(self, branch: _Branch, elem, *, present: bool = False) -> str:
        """The struct of one element: its kept children in the model's order. Null when no kept child is set, unless
        the element is ``present``: a forEach row is an element even when none of its kept values is set."""
        fields = _fields(elem)
        entries, tests = [], []
        for name, dtype in fields.items():
            if name in branch.children:
                child = branch.children[name]
                expr = self.node_sql(child)
                entries.append(f"{_literal(name)}, {expr}")
                if not all(b.witness for b in child.branches.values()):
                    tests.append(f"({expr}) IS NULL")
            elif name in branch.literals:
                entries.append(f"{_literal(name)}, {_filled(branch.literals[name], dtype)}")
        if not entries:
            raise RebuildError(self.name, "an element keeps no value")
        if present or branch.witness:
            return f"named_struct({', '.join(entries)})"
        if not tests:
            raise RebuildError(self.name, "an element keeps only what its filter fixes",
                               "Keep a value of the element in a column")
        return f"CASE WHEN {' AND '.join(tests)} THEN NULL ELSE named_struct({', '.join(entries)}) END"

    def branch_sql(self, node: _Node, branch: _Branch) -> str:
        if branch.select is not None:
            arr = _ident(f"__arr_{branch.select}")
            return arr if node.is_list else f"element_at({arr}, 1)"
        if branch.leaf is not None:
            leaf = self.leaf_sql(branch.leaf, node.element)
            if node.is_list and not branch.leaf.column.collection:
                return f"CASE WHEN {leaf} IS NULL THEN NULL ELSE array({leaf}) END"
            return leaf
        elem = self.element_sql(branch, node.element)
        if node.is_list:
            return f"CASE WHEN ({elem}) IS NULL THEN NULL ELSE array({elem}) END"
        return elem

    def node_sql(self, node: _Node) -> str:
        parts = [self.branch_sql(node, b) for b in node.branches.values()]
        out = parts[0]
        for p in parts[1:]:
            out = f"CASE WHEN ({out}) IS NULL THEN {p} WHEN ({p}) IS NULL THEN {out} ELSE concat({out}, {p}) END"
        return out

    def agg_sql(self, sid: int, group: list[str], node_of: dict[int, tuple[_Node, _Branch]]) -> str:
        """Per ``group``, the elements of select ``sid`` as ``__arr_<sid>``: an array of the element structs."""
        info = self.selects[sid]
        node, branch = node_of[sid]
        idc = f"__id_{sid}"
        own = list(info.own)
        cols = ", ".join([_ident(g) for g in group] + [_ident(idc)] + [_ident(c) for c in own])
        if info.select.or_null and info.presence:
            present = f"coalesce({_ident(info.presence)}, false)"
        elif info.select.or_null:
            # The specification gives an empty forEachOrNull row the index 0, so the index can't mark element 0.
            index_columns = {self.selects[s].index for s in self.selects} | \
                {self.selects[s].presence for s in self.selects}
            tests = [f"{_ident(c)} IS NOT NULL" for c in self.subtree_columns(sid) if c not in index_columns]
            if info.index:
                tests.append(f"{_ident(info.index)} > 0")
            present = " OR ".join(tests) or "FALSE"
        else:
            present = "TRUE"
        inner = f"SELECT DISTINCT {cols} FROM `__base` WHERE {present}"
        joins = []
        for kid in info.children:
            keys = group + [idc]
            on = " AND ".join(f"`i`.{_ident(k)} <=> `k{kid}`.{_ident(k)}" for k in keys)
            joins.append(f"LEFT JOIN ({self.agg_sql(kid, keys, node_of)}) AS `k{kid}` ON {on}")
        elem = self.element_sql(branch, node.element, present=True)
        if info.index:
            collect = f"sort_array(collect_list(named_struct('i', `i`.{_ident(idc)}, 'e', {elem}))).e"
        else:
            collect = f"sort_array(collect_set({elem}))"
        gsel = ", ".join(f"`i`.{_ident(g)} AS {_ident(g)}" for g in group)
        ggrp = ", ".join(f"`i`.{_ident(g)}" for g in group)
        collect = f"CASE WHEN size({collect}) > 0 THEN {collect} END"
        return (f"SELECT {gsel}, {collect} AS {_ident('__arr_' + str(sid))} FROM ({inner}) AS `i` "
                f"{' '.join(joins)} GROUP BY {ggrp}")

    def sql(self, table: str) -> str:
        node_of: dict[int, tuple[_Node, _Branch]] = {}

        def find(node: _Node) -> None:
            for b in node.branches.values():
                if b.select is not None:
                    node_of[b.select] = (node, b)
                for c in b.children.values():
                    find(c)
        find(self.root)
        ids = []
        for sid, info in self.selects.items():
            if sid == 0:
                continue
            if info.index:
                ids.append(f"{_ident(info.index)} AS {_ident(f'__id_{sid}')}")
            else:
                own = info.own or []
                ids.append(f"named_struct({', '.join(f'{_literal(c)}, {_ident(c)}' for c in own)}) AS "
                           f"{_ident(f'__id_{sid}')}" if own else f"TRUE AS {_ident(f'__id_{sid}')}")
        base = f"SELECT *, {_ident(self.key_column)} AS `__key`{''.join(', ' + i for i in ids)} " \
               f"FROM {quote_name(table)}"
        root = self.selects[0]
        own = list(root.own)
        rsel = ", ".join(["`__key`"] + [f"any_value({_ident(c)}) AS {_ident(c)}" for c in own])
        rel = f"(SELECT {rsel} FROM `__base` GROUP BY `__key`) AS `r`"
        for kid in root.children:
            rel += (f" LEFT JOIN ({self.agg_sql(kid, ['__key'], node_of)}) AS `k{kid}` "
                    f"ON `r`.`__key` <=> `k{kid}`.`__key`")
        resource = self.element_sql_root()
        patient = f"CAST({_ident(self.patient_column)} AS STRING) AS {_ident(PATIENT_ID)}, " \
            if self.patient_column else ""
        return (f"WITH `__base` AS ({base}) SELECT {patient}{resource} AS {_ident(RESOURCE)} FROM {rel}")

    def element_sql_root(self) -> str:
        entries = []
        fields = _fields(self.struct)
        for name in fields:
            if name == "resourceType":
                entries.append(f"'resourceType', {_literal(self.view.resource)}")
            elif name in self.root_branch.children:
                entries.append(f"{_literal(name)}, {self.node_sql(self.root_branch.children[name])}")
            elif name in self.root_branch.literals:
                entries.append(f"{_literal(name)}, {_filled(self.root_branch.literals[name], fields[name])}")
        return f"named_struct({', '.join(entries)})"


def rebuild(view: ViewDefinition, *, table: str, table_types: Mapping[str, str], struct,
            assertions: Mapping[str, str] | None = None, surrogate_keys: frozenset[str] = frozenset()) -> Rebuild:
    """BIND-VIEWDEF-REBUILD: the rebuild of ``view.resource`` from ``table``, the table ``view`` made.
    ``table_types`` is each column's SQL type in the table; ``struct`` is the model's ``resource`` struct for the type
    (`CLIENT-RESOURCE-SCHEMA`), a PySpark ``StructType``. ``assertions`` maps an opaque column to the FHIR path, from
    the resource, an assertion says it equals (`BIND-VIEWDEF-DECLARE`). ``surrogate_keys`` names the columns that hold
    the table's own number for a row in place of a key, as in OMOP: the ``id`` or ``reference`` each fills is
    ``opaque``."""
    b = _Builder(view, struct, table_types, assertions or {}, frozenset(surrogate_keys))
    b.build()
    return Rebuild(fhir_type=view.resource, view=view.name, table=table, sql=b.sql(table),
                   labels=lb.merge(view.resource, b.pairs), opaque=tuple(b.opaque),
                   has_patient_id=b.patient_column is not None)
