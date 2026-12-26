"""BIND-VIEWDEF-LOSS: what a ViewDefinition did to each FHIR path of the rebuild.

A path's labels are the losses recorded on it and on every path above it, since a loss on a list holds for every
element under it. A path no ViewDefinition keeps is ``absent``. A path with no loss is ``exact``.

Paths are FHIR's physical names, dotted from the resource: ``code.coding.system``, ``valueQuantity.value``. The root,
the resource itself, is the empty path ``""``.
"""
from __future__ import annotations

from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field

SUBSET = "subset"
UNORDERED = "unordered"
FIRST_ONLY = "first-only"
ARM_ONLY = "arm-only"
TRUNCATED = "truncated"
MERGED = "merged"
OPAQUE = "opaque"
ABSENT = "absent"

#: The criterion of a forEachOrNull's element subset: an element none of whose kept values is set is gone, since its
#: row looks like the row of a resource with no element. No terminology test can match such an element.
KEPT_VALUE = "a kept value is set"

#: BIND-VIEWDEF-LOSS: what each label means, in plain words, for reports and refusals.
MEANING = {
    SUBSET: "keeps only the {scope} where {detail}",
    UNORDERED: "keeps the list without its order, and equal elements collapse",
    FIRST_ONLY: "keeps only the first element of the list",
    ARM_ONLY: "keeps the choice only in its {detail} form",
    TRUNCATED: "holds the value as a SQL {detail}, so its precision in the source is unknown",
    MERGED: "merges the elements of this list into one, so which element each value came from is lost",
    OPAQUE: "is computed by a function the reader does not invert",
    ABSENT: "is not kept by any ViewDefinition",
}


@dataclass(frozen=True, order=True)
class Loss:
    """One loss on one path. ``detail`` is the criterion of a subset, the type of an arm or the SQL type of a
    truncated value. ``element`` is true for a subset of a list's elements, false for a subset of resources.
    ``criterion`` is a subset's criterion as a FHIRPath tree, relative to the element or resource it filters; None when
    it is not one (an element with no kept value is gone)."""
    kind: str
    path: str
    detail: str = ""
    element: bool = False
    view: str = ""
    criterion: object = field(default=None, compare=False)

    def __str__(self) -> str:
        return f"{self.kind}({self.detail})" if self.detail else self.kind

    def describe(self) -> str:
        """The loss in plain words, naming the path."""
        where = self.path or "the resource"
        scope = "elements" if self.element else "resources"
        return f"{where} " + MEANING[self.kind].format(scope=scope, detail=self.detail)


@dataclass(frozen=True)
class PathLabels:
    """BIND-VIEWDEF-LOSS: the kept paths of one FHIR type's rebuild, each with the losses recorded on it."""
    fhir_type: str
    kept: Mapping[str, frozenset[Loss]] = field(default_factory=dict)

    def is_kept(self, path: str) -> bool:
        return path in self.kept

    def of(self, path: str) -> frozenset[Loss]:
        """Every loss that holds for ``path``: its own and those of the paths above it, or ``absent`` when no
        ViewDefinition keeps it."""
        if path not in self.kept:
            return frozenset({Loss(ABSENT, path)})
        out: set[Loss] = set(self.kept.get("", frozenset()))
        parts = path.split(".") if path else []
        for i in range(1, len(parts) + 1):
            out |= self.kept.get(".".join(parts[:i]), frozenset())
        return frozenset(out)

    def is_exact(self, path: str) -> bool:
        return not self.of(path)

    def table(self) -> list[tuple[str, str]]:
        """Each kept path and its own losses as text, sorted, for reports. ``exact`` when it has none."""
        return [(p or "(resource)", ", ".join(sorted({str(x) for x in ls})) or "exact")
                for p, ls in sorted(self.kept.items())]


def merge(fhir_type: str, labels: Iterable[tuple[str, Loss | None]]) -> PathLabels:
    """A :class:`PathLabels` from ``(path, loss)`` pairs; a pair with no loss only marks the path kept."""
    kept: dict[str, set[Loss]] = {}
    for path, loss in labels:
        kept.setdefault(path, set())
        if loss is not None:
            kept[path].add(loss)
    return PathLabels(fhir_type, {p: frozenset(ls) for p, ls in kept.items()})


def union(fhir_type: str, parts: Iterable[tuple[str, PathLabels]]) -> PathLabels:
    """BIND-VIEWDEF-UNION: the labels of ``fhir_type`` rebuilt from several ViewDefinitions, ``(view, labels)`` each.

    A path carries every loss each view that keeps it records. A path some view leaves out is also a ``subset``: only
    the resources of the views that keep it hold it. The resources are a ``subset`` where some view's filter held,
    unless a view keeps every resource."""
    from . import fhirpath as fp

    parts = list(parts)
    if len(parts) == 1:
        return parts[0][1]
    kept: dict[str, set[Loss]] = {}
    for path in sorted(set().union(*(set(lbl.kept) for _, lbl in parts)) - {""}):
        holders = [view for view, lbl in parts if path in lbl.kept]
        losses = set().union(*(lbl.kept[path] for _, lbl in parts if path in lbl.kept))
        if len(holders) < len(parts):
            losses.add(Loss(SUBSET, path, f"kept by {', '.join(holders)} only", element=True))
        kept[path] = losses
    root: set[Loss] = set()
    filters = []
    for view, lbl in parts:
        own = [x for x in lbl.kept.get("", frozenset()) if x.kind == SUBSET and not x.element]
        root |= {x for x in lbl.kept.get("", frozenset()) if not (x.kind == SUBSET and not x.element)}
        filters.append(own)
    if all(filters):
        def conj(losses):
            out = losses[0].criterion
            for x in losses[1:]:
                out = fp.Binary("and", out, x.criterion)
            return out
        criteria = [conj(f) for f in filters]
        either = criteria[0]
        for c in criteria[1:]:
            either = fp.Binary("or", either, c)
        text = " or ".join("(" + " and ".join(x.detail for x in f) + ")" for f in filters)
        root.add(Loss(SUBSET, "", text, criterion=either))
    kept[""] = root
    return PathLabels(fhir_type, {p: frozenset(ls) for p, ls in kept.items()})
