"""BIND-VIEWDEF-CHECK: run a measure over a rebuild only when every data requirement is shown safe for its path's
label, or covered by a declaration. Refuse unless shown safe.

The measure's data requirements come from ``describe`` (`EMIT-DESCRIBE-DATA-REQUIREMENTS`); the labels from the
rebuild (`BIND-VIEWDEF-LOSS`). A requirement on a path needs that path and every path above it. A read of an element
whole also needs every path the model has under it, other than ``id``, ``extension`` and ``modifierExtension``.

When a loss is safe:

| Label | Safe when |
|---|---|
| ``exact`` | always |
| ``subset`` of resources | every retrieve of the type has a code filter, and each of its codes passes the criterion |
| ``subset`` of elements | every read under the list is a terminology test, and each code it tests passes the criterion |
| ``unordered`` | every read under the list is a terminology test, and none reads it by position |
| ``merged`` | the same as ``unordered`` |
| ``first-only`` | never |
| ``truncated`` | the path is compared at ``Year`` precision only: a SQL ``DATE`` pads a value coarser than a day |
| ``absent`` | never |

A terminology test is what ``describe`` records as ``tests`` on a code leaf, with no ``other`` read. A criterion is
evaluated on a minimal element holding the tested code (`_holds`), so ``system = 'x'`` passes exactly the codes in
``x``. A value set's codes come from the run's terminology. A criterion the evaluator can't decide is not shown safe.
"""
from __future__ import annotations

from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field

from cql_databricks.compiler.providers import PathRequirement, TypeRequirements

from . import fhirpath as fp
from . import labels as lb
from .declarations import PRECISION, Declaration
from .rebuild import Rebuild

#: What a code source answers: the (system, code) pairs of a value set, by its id.
ValueSetCodes = Callable[[str], Sequence[tuple[str, str]]]

RUNS, RUNS_DECLARED, REFUSED = "runs", "runs under declarations", "refused"

_SKIPPED_CHILDREN = ("id", "extension", "modifierExtension")


@dataclass(frozen=True, kw_only=True)
class Refusal:
    """BIND-VIEWDEF-CHECK: one requirement not shown safe: the measure, the defines, the path, the loss, the need and
    the fix."""
    measure: str | None
    fhir_type: str
    path: str
    defines: tuple[str, ...]
    loss: lb.Loss | None
    need: str
    fix: str

    def __str__(self) -> str:
        where = f"{self.fhir_type}.{self.path}" if self.path else self.fhir_type
        names = [f'"{d}"' for d in self.defines]
        if not names:
            who = "the measure"
        else:
            who = names[-1] if len(names) == 1 else ", ".join(names[:-1]) + " and " + names[-1]
        need = self.need
        if len(names) > 1:
            # Every need starts with its verb: several defines take its plural form.
            verb, _, rest = need.partition(" ")
            need = f"{_PLURAL.get(verb, verb)} {rest}".rstrip()
        what = self.loss.describe().replace(self.loss.path or "the resource", where, 1) if self.loss else where
        return f"{what}. {who} {need}. {self.fix}"


_PLURAL = {"reads": "read", "retrieves": "retrieve", "compares": "compare", "has": "have"}


@dataclass(frozen=True, kw_only=True)
class CheckReport:
    """BIND-VIEWDEF-CHECK: the outcome for one measure: its refusals, and the declarations it runs under."""
    measure: str | None
    refusals: tuple[Refusal, ...] = ()
    declarations: tuple[Declaration, ...] = ()

    @property
    def outcome(self) -> str:
        if self.refusals:
            return REFUSED
        return RUNS_DECLARED if self.declarations else RUNS

    def __str__(self) -> str:
        head = f"{self.measure or 'The library'}: {self.outcome}"
        lines = [head] + [f"  - {r}" for r in self.refusals] + [f"  * {d.describe()}" for d in self.declarations]
        return "\n".join(lines)


class ViewDefinitionRefused(RuntimeError):
    """BIND-VIEWDEF-CHECK: a measure the ViewDefinitions can't answer as its FHIR would. Names every refusal."""

    def __init__(self, report: CheckReport) -> None:
        self.report = report
        super().__init__("The tables made by these ViewDefinitions can't answer this measure as its FHIR would.\n"
                         + str(report))


# ---------------------------------------------------------------------------------------------------------------
# Evaluating a simple criterion on a minimal element
# ---------------------------------------------------------------------------------------------------------------

_UNKNOWN = object()


def _values(expr: fp.Path, element) -> list | object:
    """The values ``expr`` navigates to in ``element`` (a dict tree), or _UNKNOWN for a step it can't follow."""
    current = [element]
    for step in expr.steps:
        if isinstance(step, fp.Member):
            nxt = []
            for v in current:
                if not isinstance(v, dict):
                    return _UNKNOWN
                child = v.get(step.name)
                nxt.extend(child if isinstance(child, list) else ([] if child is None else [child]))
            current = nxt
        elif isinstance(step, fp.Call) and step.name == "where" and step.args:
            kept = []
            for v in current:
                h = _holds(step.args[0], v)
                if h is _UNKNOWN:
                    return _UNKNOWN
                if h:
                    kept.append(v)
            current = kept
        elif isinstance(step, fp.Call) and step.name == "exists":
            if step.args:
                hs = [_holds(step.args[0], v) for v in current]
                if any(h is _UNKNOWN for h in hs):
                    return _UNKNOWN
                current = [any(hs)]
            else:
                current = [bool(current)]
        elif isinstance(step, fp.Call) and step.name == "empty":
            current = [not current]
        elif isinstance(step, (fp.Index,)) or (isinstance(step, fp.Call) and step.name == "first"):
            current = current[:1]
        else:
            return _UNKNOWN
    return current


def _holds(expr: fp.Expr, element) -> bool | object:
    """Whether ``expr`` holds on ``element``: True, False, or _UNKNOWN when the evaluator can't decide."""
    if isinstance(expr, fp.Binary) and expr.op in ("and", "or"):
        a, b = _holds(expr.left, element), _holds(expr.right, element)
        if expr.op == "and":
            if a is False or b is False:
                return False
            return _UNKNOWN if _UNKNOWN in (a, b) else True
        if a is True or b is True:
            return True
        return _UNKNOWN if _UNKNOWN in (a, b) else False
    if isinstance(expr, fp.Binary):
        path, lit = (expr.left, expr.right) if isinstance(expr.right, fp.Literal) else (expr.right, expr.left)
        if not isinstance(path, fp.Path) or not isinstance(lit, fp.Literal):
            return _UNKNOWN
        vals = _values(path, element)
        if vals is _UNKNOWN or len(vals) > 1:
            return _UNKNOWN
        if not vals:
            return False
        return (vals[0] == lit.value) == (expr.op == "=")
    if isinstance(expr, fp.Path):
        vals = _values(expr, element)
        if vals is _UNKNOWN or len(vals) != 1 or not isinstance(vals[0], bool):
            return _UNKNOWN
        return vals[0]
    if isinstance(expr, fp.Literal) and isinstance(expr.value, bool):
        return expr.value
    return _UNKNOWN


def _element_with(relative: str, system: str, code: str) -> dict:
    """The smallest element holding the coding ``(system, code)`` at ``relative``, a path ending in the coding or
    in its parent concept."""
    leaf: dict = {"system": system, "code": code}
    parts = [p for p in relative.split(".") if p]
    for part in reversed(parts):
        leaf = {part: [leaf]}
    return leaf


# ---------------------------------------------------------------------------------------------------------------
# The check
# ---------------------------------------------------------------------------------------------------------------

@dataclass
class _Ctx:
    measure: str | None
    fhir_type: str
    needs: TypeRequirements
    rebuild: Rebuild
    struct: object
    codes: ValueSetCodes | None
    declarations: Sequence[Declaration]
    used: list[Declaration] = field(default_factory=list)
    refusals: list[Refusal] = field(default_factory=list)


def _codes_of(test: Mapping, codes: ValueSetCodes | None) -> list[tuple[str, str]] | None:
    """The codes a test compares with, or None when they are not known."""
    if "codes" in test:
        return [(c["system"], c["code"]) for c in test["codes"]]
    if "valueSet" in test and codes is not None:
        return list(codes(test["valueSet"]))
    return None


def _reads_under(needs: TypeRequirements, path: str) -> list[PathRequirement]:
    return [p for p in needs.paths if p.path == path or p.path.startswith(path + ".")]


def _tests_pass(ctx: _Ctx, list_path: str, criterion: fp.Expr | None, reads: list[PathRequirement]) -> str | None:
    """None when every read under ``list_path`` is a terminology test whose codes all pass ``criterion``; else why
    not."""
    for r in reads:
        if r.other or r.positional or not r.tests:
            return f"reads {ctx.fhir_type}.{r.path} other than through a terminology test"
    if criterion is None:
        return None
    for r in reads:
        relative = r.path[len(list_path):].lstrip(".").rsplit(".", 1)[0] if r.path != list_path else ""
        relative = relative if relative not in ("system", "code") else ""
        for test in r.tests:
            pairs = _codes_of(test, ctx.codes)
            if pairs is None:
                return f"tests {ctx.fhir_type}.{r.path} against codes the check can't read"
            for system, code in pairs:
                if _holds(criterion, _element_with(relative, system, code)) is not True:
                    return f"tests {ctx.fhir_type}.{r.path} against a code in {system}"
    return None


def _retrieves_pass(ctx: _Ctx, criterion: fp.Expr | None) -> str | None:
    """None when every retrieve's code filter passes ``criterion``, a criterion on the resource; else why not."""
    if criterion is None:
        return "has no criterion the check can test"
    if not ctx.needs.retrieves:
        return f"reads {ctx.fhir_type} with no retrieve the check can see"
    for r in ctx.needs.retrieves:
        if not r.code_filter or not r.code_path:
            return f"retrieves every {ctx.fhir_type} with no code filter"
        pairs = _codes_of(r.code_filter, ctx.codes)
        if pairs is None:
            return f"retrieves {ctx.fhir_type} by codes the check can't read"
        for system, code in pairs:
            element = _element_with(r.code_path + ".coding", system, code)
            if _holds(criterion, element) is not True:
                return f"retrieves {ctx.fhir_type} by a code in {system} that may fail the filter"
    return None


#: The finest precision each SQL type a ``truncated`` loss names keeps. A ``DATE`` drops the time of day.
KEPT_PRECISION = {"date": "Day", "timestamp": "Millisecond"}


def _precision_ok(read: PathRequirement, declared: str, loss: lb.Loss) -> bool:
    """BIND-VIEWDEF-DECLARE: a precision fact covers a read at the declared precision or coarser, and never one finer
    than the SQL type keeps: a source known to the second, held as a ``DATE``, still lost its time of day."""
    if read.precision in (None, "full"):
        return False
    order = ("Year", "Month", "Week", "Day", "Hour", "Minute", "Second", "Millisecond")
    kept = KEPT_PRECISION.get(loss.detail)
    if kept is None:
        return False
    return order.index(read.precision) <= min(order.index(declared), order.index(kept))


def _fix(fhir_type: str, loss: lb.Loss) -> str:
    where = f"{fhir_type}.{loss.path}" if loss.path else fhir_type
    return {
        lb.ABSENT: f"Add {where} to a ViewDefinition",
        lb.SUBSET: (f"Keep {where} without the filter {loss.detail}, or declare that every {fhir_type} passes it "
                    f"(fact all-match on {where})" if loss.element or loss.path else
                    f"Remove the filter {loss.detail} from the ViewDefinition, or use forEachOrNull, or declare that "
                    f"every {fhir_type} passes it (fact all-match on {fhir_type})"),
        lb.UNORDERED: f"Add a %rowIndex column to the forEach over {where}",
        lb.MERGED: f"Keep {where} as a forEach of its own, or declare that it holds one element (fact single-element)",
        lb.FIRST_ONLY: f"Keep {where} as a forEach with its values, or declare that it holds one element "
                       f"(fact single-element on {where})",
        lb.TRUNCATED: f"Keep {where} as a string, or declare its precision (fact precision on {where})",
    }.get(loss.kind, f"Change the ViewDefinition that keeps {where}")


def _safe(ctx: _Ctx, read: PathRequirement, loss: lb.Loss) -> tuple[bool, str]:
    """Whether ``loss`` can't change what ``read`` reads, and what the read needs when it can."""
    if loss.kind == lb.ARM_ONLY:
        return True, ""
    if loss.kind == lb.ABSENT:
        return False, "reads it"
    if loss.kind == lb.FIRST_ONLY:
        return False, "reads the whole list"
    if loss.kind == lb.TRUNCATED:
        return (True, "") if read.precision == "Year" else \
            (False, f"compares it at {read.precision or 'full'} precision")
    if loss.kind == lb.SUBSET and not loss.element:
        why = _retrieves_pass(ctx, loss.criterion)
        return (why is None), (why or "")
    if loss.kind == lb.SUBSET:
        if loss.criterion is None and loss.detail != lb.KEPT_VALUE:
            return False, "reads elements a filter may have dropped"
        why = _tests_pass(ctx, loss.path, loss.criterion, _reads_under(ctx.needs, loss.path))
        return (why is None), (why or "")
    if loss.kind in (lb.UNORDERED, lb.MERGED):
        why = _tests_pass(ctx, loss.path, None, _reads_under(ctx.needs, loss.path))
        return (why is None), (why or "")
    return False, "reads it"


def _declared(ctx: _Ctx, read: PathRequirement, loss: lb.Loss) -> Declaration | None:
    for d in ctx.declarations:
        if not d.covers(ctx.measure, loss, ctx.fhir_type):
            continue
        if d.kind == "fact" and d.fact == PRECISION and not _precision_ok(read, d.value, loss):
            continue
        return d
    return None


def _model_paths(struct, path: str) -> list[str]:
    """Every path the model has under ``path``, other than ids and extensions."""
    dtype = struct
    for part in [p for p in path.split(".") if p]:
        fields = {f.name: f.dataType for f in getattr(dtype, "fields", ())}
        if part not in fields:
            return []
        dtype = fields[part]
        dtype = getattr(dtype, "elementType", dtype)
    out: list[str] = []

    def walk(dt, prefix: str) -> None:
        for f in getattr(dt, "fields", ()):
            if f.name in _SKIPPED_CHILDREN:
                continue
            here = f"{prefix}.{f.name}"
            out.append(here)
            walk(getattr(f.dataType, "elementType", f.dataType), here)
    walk(dtype, path)
    return out


def _check_type(ctx: _Ctx) -> None:
    if ctx.needs.whole:
        ctx.refusals.append(Refusal(measure=ctx.measure, fhir_type=ctx.fhir_type, path="", defines=(), loss=None,
                                    need=f"reads whole {ctx.fhir_type} resources",
                                    fix="A ViewDefinition keeps chosen paths, so this measure can't run over one"))
        return
    seen: set[tuple[lb.Loss, tuple[str, ...]]] = set()
    for read in ctx.needs.paths:
        paths = [read.path] + (_model_paths(ctx.struct, read.path) if read.whole else [])
        for path in paths:
            for loss in sorted(ctx.rebuild.labels.of(path)):
                key = (loss, read.defines)
                if key in seen:
                    continue
                seen.add(key)
                ok, need = _safe(ctx, read, loss)
                if ok:
                    continue
                d = _declared(ctx, read, loss)
                if d is not None:
                    if d not in ctx.used:
                        ctx.used.append(d)
                    continue
                if loss.kind == lb.ABSENT and path != read.path:
                    need = f"reads {ctx.fhir_type}.{read.path} whole"
                ctx.refusals.append(Refusal(measure=ctx.measure, fhir_type=ctx.fhir_type, path=loss.path,
                                            defines=read.defines, loss=loss, need=need,
                                            fix=_fix(ctx.fhir_type, loss)))


def check(*, measure: str | None, requirements: Mapping[str, TypeRequirements] | None,
          rebuilds: Mapping[str, Rebuild], structs: Mapping[str, object], codes: ValueSetCodes | None,
          declarations: Sequence[Declaration] = ()) -> CheckReport:
    """BIND-VIEWDEF-CHECK: the report for ``measure``, whose ``requirements`` ``describe`` gave, over ``rebuilds`` (one
    per FHIR type, each with its model ``struct``). ``codes`` reads a value set's codes from the run's terminology;
    without it, a check that needs them refuses. Assertions are applied in the rebuilds; the report lists those the
    measure reads through."""
    if requirements is None:
        raise ViewDefinitionRefused(CheckReport(measure=measure, refusals=(Refusal(
            measure=measure, fhir_type="", path="", defines=(), loss=None,
            need="has no data requirements from the compiler service",
            fix="Deploy a compiler service from the same release as this client"),)))
    refusals: list[Refusal] = []
    used: list[Declaration] = []
    for t, needs in sorted(requirements.items()):
        rb = rebuilds.get(t)
        if rb is None:
            refusals.append(Refusal(measure=measure, fhir_type=t, path="", defines=tuple(sorted(
                {d for p in needs.paths for d in p.defines} | {r.define for r in needs.retrieves})), loss=None,
                need=f"reads {t}", fix=f"Add a ViewDefinition over {t}"))
            continue
        ctx = _Ctx(measure, t, needs, rb, structs[t], codes, declarations, used)
        _check_type(ctx)
        refusals.extend(ctx.refusals)
        for d in declarations:
            if d.kind == "assertion" and d.fhir_type == t and measure in d.measures and d not in used \
                    and any(p.path == d.relative_path or p.path.startswith(d.relative_path + ".") for p in needs.paths):
                used.append(d)
    return CheckReport(measure=measure, refusals=tuple(refusals), declarations=tuple(used))
