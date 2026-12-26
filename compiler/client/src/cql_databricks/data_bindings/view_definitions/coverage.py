"""BIND-VIEWDEF-COVERAGE: which measures a set of ViewDefinition tables can run, without running them.

For each measure the report gives its outcome: it runs, it runs under declarations, or it is refused; and each
refusal's fix. It runs the same check a run does (`BIND-VIEWDEF-CHECK`), over each measure's ``describe`` graph.
"""
from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass

from cql_databricks.resolvers.interfaces import TerminologyResolver

from .check import REFUSED, RUNS, RUNS_DECLARED, CheckReport
from .resolver import ViewDefinitionDataResolver


@dataclass(frozen=True)
class CoverageReport:
    """BIND-VIEWDEF-COVERAGE: one check report per measure, by name."""
    reports: Mapping[str, CheckReport]

    def count(self, outcome: str) -> int:
        return sum(1 for r in self.reports.values() if r.outcome == outcome)

    def rows(self) -> list[dict[str, object]]:
        """One row per measure: its outcome, how many refusals and declarations, and the fixes."""
        return [{"measure": m, "outcome": r.outcome, "refusals": len(r.refusals), "declarations": len(r.declarations),
                 "fixes": sorted({x.fix for x in r.refusals})} for m, r in sorted(self.reports.items())]

    @property
    def summary(self) -> str:
        """How many measures have each outcome, in one line."""
        return (f"{len(self.reports)} measures: {self.count(RUNS)} run, {self.count(RUNS_DECLARED)} run under "
                f"declarations, {self.count(REFUSED)} refused")

    def __str__(self) -> str:
        return "\n\n".join([self.summary] + [str(r) for _, r in sorted(self.reports.items())])


def coverage(resolver: ViewDefinitionDataResolver, measures: Mapping[str, object], *,
             terminology: TerminologyResolver | None = None, run=None) -> CoverageReport:
    """BIND-VIEWDEF-COVERAGE: the report over ``measures``, each a ``describe`` graph or a query that describes itself
    (``client.cql(...)``), by measure name. ``terminology`` and ``run`` read the value sets the check needs."""
    reports = {}
    for name, m in measures.items():
        graph = m.describe() if hasattr(m, "describe") else m
        reports[name] = resolver.report(graph, library=name, terminology=terminology, run=run)
    return CoverageReport(reports)
