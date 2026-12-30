"""APP-ANALYTICS — the Analytics view's derivations: two defines compared, the patient list, one patient, and the
codes the data carries for each value set a measure reads.

Each reads the tables a run already wrote, or the environment's data and value sets, as the signed-in user. None of
them restates CQL semantics. Membership is `relation.met_expr`'s, and a population's cascade is `score.py`'s.

**PATIENT ROWS REACH THE BROWSER HERE, AND ONLY HERE.** The figure routes return counts only (`flow.py`). The patient
list and one patient's values (`APP-MEMBER-LIST`, `APP-MEMBER-DETAIL`) return patient ids and values, because
naming the patient is what they are for. They read as the signed-in user, so Unity Catalog's grants, row filters and
column masks apply to every row (`SEC-OBO`). A page holds at most :data:`MAX_PAGE` patients.
"""
from __future__ import annotations

import json
from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field
from typing import Any

from ..relation import ORDINAL, SUBJECT_ID, literal, met_expr, patient_rows, quote, value_column
from ..results import Execute, PinnedRelation, relation_columns, result_relation, run_together
from .evaluation import ClosureSource, MetricsUnavailable, locate
from .metrics import cohort_count_sql
from .extractors import UNKNOWN_BIN
from .profile import AGE_BANDS, PATIENT_RESOURCE, _band_label, subject_cuts
from .shapes import PATH, struct_fields
from .score import (CASCADES, DENOMINATOR, EXCEPTIONS, EXCLUSIONS, INITIAL, NUMERATOR, POPULATIONS, StratumScore,
                    stratified_scores_of, stratified_scores_sql, subjects_sql)

#: APP-MEMBER-LIST — the most patients one page of the list returns.
MAX_PAGE = 200

#: APP-MEMBER-DETAIL — the most elements of one list-valued define one patient's detail returns.
MAX_ELEMENTS = 20

#: APP-MEMBER-LIST — where a patient of a proportion measure lands, in the order the list shows them. The open gaps
#: come first, since they are the ones a reader acts on.
LANDINGS = ("not-met", "numerator", "exception", "excluded", "initial-only")

DefineRef = tuple[str, str]


# ── APP-RATE-BY-STRATUM ───────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class StratifiedCut:
    """APP-RATE-BY-STRATUM — one cut, such as age band, with the measure scored in each of its bins."""

    id: str
    label: str
    note: str | None
    bins: list[StratumScore]

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"id": self.id, "label": self.label, "bins": [b.to_dict() for b in self.bins]}
        if self.note:
            out["note"] = self.note
        return out


def selection_strata(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                     results_catalog: str, execute: Execute, scoring: str | None, declared: Iterable[str],
                     patient_relation: str | None, period_start: str | None, **_: Any) -> list[StratifiedCut]:
    """APP-RATE-BY-STRATUM — the measure's score in each bin of each subject cut, from one selection's results.

    The cuts are the define profile's (:func:`profile.subject_cuts`), over the environment's Patient view, so a
    patient falls in one bin here and there. One statement per cut. With no Patient view there is nothing to cut."""
    if not patient_relation:
        raise MetricsUnavailable("the environment has no Patient view, so the measure cannot be cut by stratum")
    declared = list(declared)
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    located = {name: ref for name in POPULATIONS & set(declared)
               if (ref := locate(libraries, library, name)) is not None}
    columns = relation_columns(results_catalog, located.values())
    subjects = {name: subjects_sql(result_relation(ref, eval_id), columns[ref]) for name, ref in located.items()}
    patients = patient_rows(patient_relation, execute)
    cuts = subject_cuts(period_start)
    # RUN-CLIENT-SESSION-REUSE — every cut reads the same relations and none needs another's answer.
    statements = [stratified_scores_sql(
        scoring=scoring, declared=declared, subjects=subjects,
        bins_sql=f"SELECT p.{SUBJECT_ID}, {expression.replace(PATIENT_RESOURCE, 'p.__resource')} AS bin FROM {patients} p")
        for _, _, _, expression, _ in cuts]
    out = []
    for (cut_id, label, _, _, note), (_, present), rows in zip(
            cuts, statements, run_together(execute, [sql for sql, _ in statements])):
        bins = stratified_scores_of(rows, scoring=scoring, present=present)
        out.append(StratifiedCut(id=cut_id, label=label, note=note, bins=sorted(bins, key=_bin_order(cut_id))))
    return out


def _bin_order(cut_id: str):
    """APP-RATE-BY-STRATUM — age bands low to high, any other cut by its base, largest first; ``Unknown`` last."""
    bands = [_band_label(lo, hi) for lo, hi in AGE_BANDS]

    def key(b: StratumScore) -> tuple:
        unknown = b.bin == UNKNOWN_BIN
        if cut_id == "age":
            return (unknown, bands.index(b.bin) if b.bin in bands else len(bands), b.bin)
        return (unknown, -(b.score.base or 0), b.bin)
    return key


# ── APP-COMPARE-DEFINES ───────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class DefineComparison:
    """APP-COMPARE-DEFINES — the patients two defines name, split three ways, within an optional population."""

    a_only: int
    both: int
    b_only: int
    within: int | None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"aOnly": self.a_only, "both": self.both, "bOnly": self.b_only}
        if self.within is not None:
            out["within"] = self.within
        return out


def compare_defines(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                    results_catalog: str, execute: Execute, a: DefineRef, b: DefineRef,
                    within: DefineRef | None = None, **_: Any) -> DefineComparison:
    """APP-COMPARE-DEFINES — who meets ``a`` only, both, and ``b`` only, in one counting statement.

    ``within`` limits all three to the patients a third define names, such as the Initial Population, and its own
    size is reported beside them. A define this selection holds no result for raises, naming it."""
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    refs = [a, b] + ([within] if within else [])
    located = _located(libraries, refs)
    columns = relation_columns(results_catalog, located.values())
    subjects = [subjects_sql(result_relation(located[r], eval_id), columns[located[r]]) for r in refs]
    w = [2] if within else []
    cohorts = [([0, *w], [1]), ([0, 1, *w], []), ([1, *w], [0])] + ([([2], [])] if within else [])
    rows = execute(cohort_count_sql(subjects, cohorts, [])) or []
    sizes = {int(r[0]): int(r[2] or 0) for r in rows if int(r[1]) == -1}
    return DefineComparison(a_only=sizes.get(0, 0), both=sizes.get(1, 0), b_only=sizes.get(2, 0),
                            within=sizes.get(3, 0) if within else None)


# ── APP-MEMBER-LIST ───────────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class Member:
    """APP-MEMBER-LIST — one patient: the populations they are in, the criteria they meet, and where they land."""

    id: str
    populations: list[str]
    criteria: list[bool]
    landing: str | None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"id": self.id, "populations": self.populations, "criteria": self.criteria}
        if self.landing is not None:
            out["landing"] = self.landing
        return out


@dataclass(frozen=True)
class MemberPage:
    """APP-MEMBER-LIST — one page of the patients in the Initial Population, and how many match the filter."""

    total: int
    members: list[Member] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {"total": self.total, "members": [m.to_dict() for m in self.members]}


def member_list(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                results_catalog: str, execute: Execute, scoring: str | None, declared: Iterable[str],
                criteria: list[DefineRef], landing: str | None = None, search: str | None = None,
                limit: int = 100, offset: int = 0, **_: Any) -> MemberPage:
    """APP-MEMBER-LIST — the patients in the Initial Population, a page at a time.

    Each patient carries the declared populations they are in, whether they meet each of ``criteria`` (the
    criteria of a gate, as the client names them), and, for a proportion measure, where the score's cascade puts
    them (:func:`landing_sql`). ``landing`` filters to one landing and ``search`` to ids that contain it. Patients
    are ordered by landing, then by id."""
    if not 0 < limit <= MAX_PAGE:
        raise ValueError(f"a page holds 1 to {MAX_PAGE} patients, not {limit}")
    if offset < 0:
        raise ValueError(f"a page starts at 0 or later, not {offset}")
    if landing is not None and (scoring != "proportion" or landing not in LANDINGS):
        raise ValueError(f"a landing filter is one of {list(LANDINGS)} on a proportion measure; got {landing!r}")
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    ctes, populations = landing_ctes(libraries, library=library, eval_id=eval_id, results_catalog=results_catalog,
                                     scoring=scoring, declared=declared, criteria=criteria)
    where = []
    if landing is not None:
        where.append(f"landing = {literal(landing)}")
    if search:
        where.append(f"instr({SUBJECT_ID}, {literal(search)}) > 0")
    filtered = "SELECT * FROM l" + (" WHERE " + " AND ".join(where) if where else "")
    head = "WITH " + ",\n".join(ctes) + "\n"
    order = " ".join(f"WHEN {literal(name)} THEN {i}" for i, name in enumerate(LANDINGS))
    page = (f"{head}SELECT * FROM ({filtered}) ORDER BY CASE landing {order} ELSE {len(LANDINGS)} END, "
            f"{SUBJECT_ID} LIMIT {int(limit)} OFFSET {int(offset)}")
    total_rows = execute(f"{head}SELECT COUNT(DISTINCT {SUBJECT_ID}) FROM ({filtered})") or []
    rows = execute(page) or []
    n_pop = len(populations)
    members = [Member(id=str(r[0]),
                      populations=[populations[i] for i in range(n_pop) if int(r[1 + i])],
                      criteria=[bool(int(r[1 + n_pop + i])) for i in range(len(criteria))],
                      landing=str(r[-1]) if r[-1] is not None else None) for r in rows]
    return MemberPage(total=int(total_rows[0][0] or 0) if total_rows else 0, members=members)


def landing_ctes(libraries, *, library: str, eval_id: str, results_catalog: str, scoring: str | None,
                 declared: Iterable[str], criteria: list[DefineRef], prefix: str = "") -> tuple[list[str], list[str]]:
    """APP-MEMBER-LIST, APP-RATE-MOVEMENT — the CTEs that put each Initial Population patient in one row of
    ``{prefix}l``: their id, a 0/1 flag per declared population and per criterion, and their landing.

    The flags are ``f_<i>``, the populations first in cascade order, then ``criteria``. ``prefix`` keeps two
    selections' CTEs apart in one statement. Returns the CTEs and the populations the flags name."""
    if scoring not in CASCADES:
        raise ValueError(f"a patient list needs a declared scoring type, one of {sorted(CASCADES)}; got {scoring!r}")
    declared = list(declared)
    populations = [name for name in CASCADES[scoring] if name in set(declared)]
    if INITIAL not in populations:
        raise MetricsUnavailable(f"a {scoring} measure must declare an {INITIAL!r} to list its patients")
    refs = [(library, name) for name in populations] + list(criteria)
    located = _located(libraries, refs)
    columns = relation_columns(results_catalog, set(located.values()))
    p = prefix
    ctes = [f"{p}s_{i} AS ({subjects_sql(result_relation(located[r], eval_id), columns[located[r]])})"
            for i, r in enumerate(refs)]
    flags = [f"CASE WHEN x_{i}.{SUBJECT_ID} IS NULL THEN 0 ELSE 1 END AS f_{i}" for i in range(len(refs))]
    joins = [f"LEFT JOIN {p}s_{i} x_{i} ON x_{i}.{SUBJECT_ID} = b.{SUBJECT_ID}" for i in range(len(refs))]
    ctes.append(f"{p}m AS (SELECT b.{SUBJECT_ID}, " + ", ".join(flags) + f" FROM {p}s_0 b " + " ".join(joins) + ")")
    flag_of = {name: f"f_{i}" for i, name in enumerate(populations)}
    land = landing_sql(flag_of) if scoring == "proportion" else "CAST(NULL AS STRING)"
    ctes.append(f"{p}l AS (SELECT {p}m.*, {land} AS landing FROM {p}m)")
    return ctes, populations


def landing_sql(flag_of: Mapping[str, str]) -> str:
    """APP-MEMBER-LIST, SPEC-POPULATION-CASCADE — where a proportion measure's cascade puts one patient.

    ``flag_of`` maps each declared population to a 0/1 column. The order follows ``CASCADES["proportion"]``: an
    exclusion within the Denominator wins, then the Numerator, then an exception outside the Numerator. A patient
    in the Denominator and none of those is ``not-met``, and one in the Initial Population only is
    ``initial-only``."""
    def is_in(name: str) -> str:
        return f"{flag_of[name]} = 1" if name in flag_of else "FALSE"
    denominator = is_in(DENOMINATOR) if DENOMINATOR in flag_of else is_in(INITIAL)
    return (f"CASE WHEN NOT ({denominator}) THEN 'initial-only' "
            f"WHEN {is_in(EXCLUSIONS)} THEN 'excluded' "
            f"WHEN {is_in(NUMERATOR)} THEN 'numerator' "
            f"WHEN {is_in(EXCEPTIONS)} THEN 'exception' "
            f"ELSE 'not-met' END")


# ── APP-RATE-AT-RISK ──────────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class RateAtRisk:
    """APP-RATE-AT-RISK — the Numerator and base the rate is scored from, and the not-met patients who could cross."""

    numerator: int
    not_met: int
    at_risk: int

    def to_dict(self) -> dict[str, Any]:
        return {"numerator": self.numerator, "notMet": self.not_met, "atRisk": self.at_risk,
                "base": self.numerator + self.not_met}


def rate_at_risk(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                 results_catalog: str, execute: Execute, scoring: str | None, declared: Iterable[str],
                 criteria: list[DefineRef], polarity: str, risky: Iterable[int], **_: Any) -> RateAtRisk:
    """APP-RATE-AT-RISK — of the not-met patients, those whose every failed criterion is one of ``risky``.

    ``criteria`` are the Numerator gate's, and ``risky`` indexes the ones the page found reading a type with a thin
    month in the period. A patient who fails any other criterion could not cross into the Numerator if the thin
    months filled in, so is not counted. An ``all-of`` gate's criterion is failed by not meeting it, an ``any-of``
    gate's by meeting it (`APP-DECISIVE-COUNT`). The base is the Numerator and the not-met, the cascade's own
    (`SPEC-POPULATION-CASCADE`). One statement, counts only."""
    if scoring != "proportion":
        raise ValueError(f"a rate at risk needs a proportion measure, whose cascade lands each patient; got {scoring!r}")
    if polarity not in ("all-of", "any-of"):
        raise ValueError(f"a gate's polarity is all-of or any-of, not {polarity!r}")
    risky = sorted(set(risky))
    if any(not 0 <= i < len(criteria) for i in risky):
        raise ValueError(f"a risky criterion indexes the {len(criteria)} criteria; got {risky}")
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    ctes, populations = landing_ctes(libraries, library=library, eval_id=eval_id, results_catalog=results_catalog,
                                     scoring=scoring, declared=declared, criteria=criteria)
    met = 1 if polarity == "any-of" else 0
    failed = [f"f_{len(populations) + i} = {met}" for i in range(len(criteria))]
    others = [failed[i] for i in range(len(criteria)) if i not in risky]
    could = (" OR ".join(failed[i] for i in risky) or "FALSE") + "".join(f" AND NOT ({o})" for o in others)
    row = (execute("WITH " + ",\n".join(ctes) + "\n"
                   f"SELECT COUNT(DISTINCT CASE WHEN landing = 'numerator' THEN {SUBJECT_ID} END), "
                   f"COUNT(DISTINCT CASE WHEN landing = 'not-met' THEN {SUBJECT_ID} END), "
                   f"COUNT(DISTINCT CASE WHEN landing = 'not-met' AND ({could}) THEN {SUBJECT_ID} END) FROM l")
           or [[0, 0, 0]])[0]
    return RateAtRisk(numerator=int(row[0] or 0), not_met=int(row[1] or 0), at_risk=int(row[2] or 0))


# ── APP-MEMBER-DETAIL ─────────────────────────────────────────────────────────────────────────────────────────────

@dataclass(frozen=True)
class MemberValue:
    """APP-MEMBER-DETAIL — one define's result for one patient: met or not, its value, and a list's length."""

    library: str
    define: str
    met: bool
    value: Any
    elements: int | None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"library": self.library, "define": self.define, "met": self.met, "value": self.value}
        if self.elements is not None:
            out["elements"] = self.elements
        return out


def member_detail(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                  results_catalog: str, execute: Execute, subject: str, defines: list[DefineRef],
                  **_: Any) -> list[MemberValue]:
    """APP-MEMBER-DETAIL — one patient's result at each define the selection holds, in one statement.

    A define with no result in this selection is left out, never reported as not met. A list-valued define returns
    its first :data:`MAX_ELEMENTS` elements in order and its full length. A value reaches the browser as JSON with
    its null fields dropped."""
    if not subject:
        raise ValueError("a patient's detail needs the patient's id")
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    found = [(r, ref) for r in defines if (ref := locate(libraries, *r)) is not None]
    if not found:
        return []
    columns = relation_columns(results_catalog, {ref for _, ref in found})
    branches = []
    for i, (_, ref) in enumerate(found):
        cols = columns[ref]
        col = value_column(cols)
        met = met_expr(col, cols.get(col) if col else None)
        relation = f"(SELECT * FROM {result_relation(ref, eval_id)} WHERE {SUBJECT_ID} = {literal(subject)})"
        if ORDINAL in cols and col is not None:
            branches.append(
                f"SELECT {i} AS i, MAX(CASE WHEN met IS NULL THEN 0 ELSE 1 END) AS met, "
                f"COUNT(DISTINCT o) AS elements, "
                f"to_json(named_struct('v', slice(transform(array_sort(collect_list(named_struct('o', o, 'v', v)), "
                f"(l, r) -> CASE WHEN l.o < r.o THEN -1 WHEN l.o > r.o THEN 1 ELSE 0 END), e -> e.v), "
                f"1, {MAX_ELEMENTS}))) AS value "
                f"FROM (SELECT {ORDINAL} AS o, first({quote(col)}) AS v, MAX({met}) AS met FROM {relation} "
                f"GROUP BY {ORDINAL})")
        else:
            value = f"to_json(named_struct('v', first({quote(col)})))" if col else "CAST(NULL AS STRING)"
            branches.append(
                f"SELECT {i} AS i, MAX(CASE WHEN {met} IS NULL THEN 0 ELSE 1 END) AS met, "
                f"CAST(NULL AS BIGINT) AS elements, {value} AS value FROM {relation}")
    rows = execute("\nUNION ALL\n".join(branches)) or []
    by_index = {int(r[0]): r for r in rows}
    out = []
    for i, ((lib, name), _) in enumerate(found):
        row = by_index.get(i)
        if row is None:
            continue
        value = json.loads(row[3]).get("v") if row[3] else None
        out.append(MemberValue(library=lib, define=name, met=bool(int(row[1] or 0)), value=value,
                               elements=int(row[2]) if row[2] is not None else None))
    return out


# ── APP-VALUESET-HITS ─────────────────────────────────────────────────────────────────────────────────────────────


@dataclass(frozen=True)
class ValueSetRead:
    """APP-VALUESET-HITS — one read the measure filters by a value set: the type, the coded element, the value set."""

    type: str
    path: str
    name: str
    id: str
    version: str | None = None


@dataclass(frozen=True)
class CodeHit:
    system: str | None
    code: str | None
    display: str | None
    records: int

    def to_dict(self) -> dict[str, Any]:
        return {k: v for k, v in (("system", self.system), ("code", self.code), ("display", self.display),
                                  ("records", self.records)) if v is not None}


@dataclass(frozen=True)
class ValueSetSystem:
    """APP-VALUESET-HITS — one code system within one value set: the codes it contributes, and the records hit."""

    system: str | None
    codes: int
    records: int

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"codes": self.codes, "records": self.records}
        if self.system is not None:
            out["system"] = self.system
        return out


@dataclass(frozen=True)
class ValueSetHits:
    """APP-VALUESET-HITS — one value set at one read: the codes it holds that the data carries, and how many it holds
    that the data never carries."""

    name: str
    id: str
    version: str | None
    expansion: int
    hits: list[CodeHit]
    zero_hit: int
    #: The records on carried codes past the ``hits`` shown, so the codes shown and these add up to every hit.
    other_records: int = 0
    #: Each code system of the expansion or of its hits: how many codes of it the value set holds, and how many
    #: records carry one.
    systems: list[ValueSetSystem] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"name": self.name, "id": self.id, "expansion": self.expansion,
                               "hits": [h.to_dict() for h in self.hits], "zeroHit": self.zero_hit,
                               "otherRecords": self.other_records, "systems": [s.to_dict() for s in self.systems]}
        if self.version is not None:
            out["version"] = self.version
        return out


@dataclass(frozen=True)
class SystemShare:
    """APP-VALUESET-HITS — the records at one coded element whose codes come from one code system."""

    system: str | None
    records: int
    bound: bool

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"records": self.records, "bound": self.bound}
        if self.system is not None:
            out["system"] = self.system
        return out


@dataclass(frozen=True)
class ElementHits:
    """APP-VALUESET-HITS — one coded element of one type, such as ``Condition.code``, and every value set read there."""

    type: str
    path: str
    records: int = 0
    value_sets: list[ValueSetHits] = field(default_factory=list)
    systems: list[SystemShare] = field(default_factory=list)
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"type": self.type, "path": self.path, "records": self.records,
                               "valueSets": [v.to_dict() for v in self.value_sets],
                               "systems": [s.to_dict() for s in self.systems]}
        if self.error is not None:
            out["error"] = self.error
        return out


def value_set_hits(*, reads: list[ValueSetRead], data: Mapping[str, str], valueset_table: str,
                   execute: Execute, top: int = 50) -> list[ElementHits]:
    """APP-VALUESET-HITS — for each coded element the measure reads, the codes the environment's data carries there.

    ``data`` maps each lower-case FHIR type to its data table and ``valueset_table`` is the environment's
    ``valueset`` table, both quoted. For each value set read at an element: the codes of its expansion the data
    carries, ``top`` at most, by records, and how many codes of the expansion no record carries. For the element:
    its records' code systems, each marked by whether any value set read there holds codes of that system.

    The expansion is the one a run reads (`LANG-VALUESET-VERSION`): a pinned version's codes, else the value set's
    only version. Counts are records of the type in the environment, not patients of the measure. An element that
    cannot be read (no data table, or not a CodeableConcept) says why and the others stand."""
    by_element: dict[tuple[str, str], list[ValueSetRead]] = {}
    for read in reads:
        if not PATH.match(read.path):
            raise ValueError(f"not a FHIR element path: {read.path!r}")
        group = by_element.setdefault((read.type, read.path), [])
        if all((v.id, v.version) != (read.id, read.version) for v in group):
            group.append(read)
    expansions = _expansions([r for group in by_element.values() for r in group], valueset_table, execute)
    out = []
    for (fhir_type, path), group in by_element.items():
        table = data.get(fhir_type.lower())
        if table is None:
            out.append(ElementHits(type=fhir_type, path=path, error=f"the environment has no {fhir_type} data table"))
            continue
        element = "resource." + ".".join(quote(p) for p in path.split("."))
        probe = execute(f"SELECT typeof({element}) FROM {table} WHERE {element} IS NOT NULL LIMIT 1") or []
        if not probe:
            out.append(ElementHits(type=fhir_type, path=path, value_sets=[
                _hits(r, expansions[(r.id, r.version)], {}, top) for r in group]))
            continue
        shape = str(probe[0][0]).lower().replace(" ", "")
        if shape.startswith("struct<") and "coding" in struct_fields(shape):
            codings = f"{element}.coding"
        elif shape.startswith("array<struct<") and "coding" in struct_fields(shape[len("array<"):]):
            codings = f"flatten(transform({element}, c -> c.coding))"
        else:
            out.append(ElementHits(type=fhir_type, path=path,
                                   error=f"{fhir_type}.{path} holds {probe[0][0]}, not a CodeableConcept"))
            continue
        rows = execute(f"SELECT c.system, c.code, max(c.display), COUNT(*) FROM "
                       f"(SELECT explode({codings}) AS c FROM {table}) GROUP BY c.system, c.code") or []
        carried = {(r[0], r[1]): (r[2], int(r[3] or 0)) for r in rows}
        bound_systems = {system for r in group for system, _ in expansions[(r.id, r.version)]}
        systems: dict[str | None, int] = {}
        for (system, _), (_, n) in carried.items():
            systems[system] = systems.get(system, 0) + n
        out.append(ElementHits(
            type=fhir_type, path=path, records=sum(systems.values()),
            value_sets=[_hits(r, expansions[(r.id, r.version)], carried, top) for r in group],
            systems=sorted((SystemShare(system=s, records=n, bound=s in bound_systems) for s, n in systems.items()),
                           key=lambda s: -s.records)))
    return out


def _hits(read: ValueSetRead, expansion: set[tuple[str, str]], carried: Mapping[tuple, tuple[str | None, int]],
          top: int) -> ValueSetHits:
    hit = sorted((CodeHit(system=s, code=c, display=carried[(s, c)][0], records=carried[(s, c)][1])
                  for s, c in expansion if (s, c) in carried), key=lambda h: (-h.records, h.code or ""))
    codes: dict[str | None, int] = {}
    for system, _ in expansion:
        codes[system] = codes.get(system, 0) + 1
    records: dict[str | None, int] = {}
    for h in hit:
        records[h.system] = records.get(h.system, 0) + h.records
    systems = sorted((ValueSetSystem(system=s, codes=codes.get(s, 0), records=records.get(s, 0))
                      for s in {*codes, *records}), key=lambda v: (-v.records, -v.codes, v.system or ""))
    return ValueSetHits(name=read.name, id=read.id, version=read.version, expansion=len(expansion),
                        hits=hit[:top], zero_hit=len(expansion) - len(hit),
                        other_records=sum(h.records for h in hit[top:]), systems=systems)


def _expansions(reads: list[ValueSetRead], table: str, execute: Execute) -> dict[tuple[str, str | None],
                                                                               set[tuple[str, str]]]:
    """LANG-VALUESET-VERSION — each value set's codes, ``(system, code)``, as a run reads them."""
    ids = sorted({r.id for r in reads})
    if not ids:
        return {}
    rows = execute(f"SELECT valueset_id, version, system, code FROM {table} "
                   f"WHERE valueset_id IN ({', '.join(literal(i) for i in ids)})") or []
    versions: dict[str, dict[str | None, set[tuple[str, str]]]] = {}
    for vid, version, system, code in rows:
        versions.setdefault(str(vid), {}).setdefault(version, set()).add((system, code))
    out = {}
    for read in reads:
        held = versions.get(read.id, {})
        if read.version is not None:
            if read.version not in held:
                raise MetricsUnavailable(f"the value set {read.name!r} ({read.id}) has no version {read.version!r} "
                                         f"in the environment's value sets (LANG-VALUESET-VERSION)")
            out[(read.id, read.version)] = held[read.version]
        elif len(held) == 1:
            out[(read.id, None)] = next(iter(held.values()))
        elif not held:
            raise MetricsUnavailable(f"the value set {read.name!r} ({read.id}) is not in the environment's value "
                                     f"sets (LANG-VALUESET-VERSION)")
        else:
            raise MetricsUnavailable(f"the value set {read.name!r} ({read.id}) holds {len(held)} versions and the "
                                     f"measure pins none (LANG-VALUESET-VERSION)")
    return out


def _located(libraries, refs: Iterable[DefineRef]) -> dict[DefineRef, PinnedRelation]:
    located = {}
    for ref in refs:
        found = locate(libraries, *ref)
        if found is None:
            raise MetricsUnavailable(f"this selection holds no result for {ref[0]}.{ref[1]!r}")
        located[ref] = found
    return located


__all__ = ["DefineComparison", "StratifiedCut", "selection_strata", "ElementHits", "LANDINGS", "MAX_PAGE", "Member", "MemberPage", "MemberValue",
           "ValueSetRead", "compare_defines", "landing_sql", "member_detail", "member_list",
           "value_set_hits"]
