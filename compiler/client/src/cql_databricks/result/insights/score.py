"""RUN-CLIENT-MEASURE-SCORE — a measure's score, the one figure the population cascade applies to.

**POPULATIONS ARE COUNTED AS WRITTEN; ONLY THE SCORE IS CASCADED.** A population define returns its own
result, like any other define. HL7 CQF Measures makes each population a subset of the one before it and
leaves that to the evaluator, so a measure's CQL does not say it: a Numerator written as "HbA1c > 9% or
missing" is true for every patient without diabetes too. The score is where that rule belongs, and this
module is its one owner: the Explorer, the agent and a notebook score a measure here, so their scores
agree (`SPEC-POPULATION-CASCADE`).

**THE SCORING TYPE IS DECLARED, NOT INFERRED** (`SPEC-SCORING-METHODOLOGY`). It comes from
``Measure.scoring`` (:func:`parse_scoring`) or from the caller. The population names of a proportion and
of a ratio overlap, so inferring the type from them is wrong silently.

**A DECLARED POPULATION WITH NO RESULT RAISES.** A proportion scored without the Denominator Exclusions
it declares is the wrong number, not a missing one. So the caller names the populations the measure
declares, and every one must be counted.

**A CONTINUOUS-VARIABLE SCORE COMBINES THE MEASURE OBSERVATION'S VALUES.** The observation is a function. A
caller runs it as a target, and the compiler builds a define that applies it to each member of the Measure
Population less the Measure Population Exclusions (`BUILD-CLIENT-OBSERVATION`): a list of values per patient for
an episode-based measure, one value for a patient-based one. The score combines the values of the patients in
the cascade by the declared aggregate method (:func:`parse_observation`, `cqfm-aggregateMethod`). A null value is
left out, as SQL aggregates leave it out. Without a declared observation the score is stated unsupported, never
approximated.
"""
from __future__ import annotations

from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from typing import Any

from ..relation import ORDINAL, SUBJECT_ID, met_expr, quote, value_column
from ..results import Execute, PinnedRelation, relation_columns, result_relation
from .evaluation import ClosureSource, MetricsUnavailable, locate
from .metrics import cohort_count_by_sql, cohort_count_sql
from .extractors import UNKNOWN_BIN
from .model import PROVENANCE_RUN
from cql_databricks.compiler.providers import ObservedPopulation

INITIAL = "Initial Population"
DENOMINATOR = "Denominator"
EXCLUSIONS = "Denominator Exclusions"
EXCEPTIONS = "Denominator Exceptions"
NUMERATOR = "Numerator"
NUM_EXCLUSIONS = "Numerator Exclusions"
MEASURE_POPULATION = "Measure Population"
MEASURE_POP_EXCLUSIONS = "Measure Population Exclusions"

#: The scoring codes FHIR defines for ``Measure.scoring``
#: (http://terminology.hl7.org/CodeSystem/measure-scoring).
SCORING_KINDS = frozenset({"proportion", "ratio", "continuous-variable", "cohort"})

#: SPEC-POPULATION-CASCADE — the populations each population is counted among, inside the score:
#: ``(all_of, none_of)``. A proportion's Denominator Exception removes only a patient outside the
#: Numerator, so the Numerator is in its ``none_of``.
CASCADES: dict[str, dict[str, tuple[tuple[str, ...], tuple[str, ...]]]] = {
    "proportion": {
        INITIAL: ((), ()),
        DENOMINATOR: ((INITIAL,), ()),
        EXCLUSIONS: ((INITIAL, DENOMINATOR), ()),
        NUMERATOR: ((INITIAL, DENOMINATOR), (EXCLUSIONS,)),
        EXCEPTIONS: ((INITIAL, DENOMINATOR), (EXCLUSIONS, NUMERATOR)),
    },
    "ratio": {
        INITIAL: ((), ()),
        DENOMINATOR: ((INITIAL,), ()),
        EXCLUSIONS: ((INITIAL, DENOMINATOR), ()),
        NUMERATOR: ((INITIAL,), ()),
        NUM_EXCLUSIONS: ((INITIAL, NUMERATOR), ()),
    },
    "continuous-variable": {
        INITIAL: ((), ()),
        MEASURE_POPULATION: ((INITIAL,), ()),
        MEASURE_POP_EXCLUSIONS: ((INITIAL, MEASURE_POPULATION), ()),
    },
    "cohort": {
        INITIAL: ((), ()),
    },
}

#: Every population name any scoring type uses.
POPULATIONS = frozenset(name for rules in CASCADES.values() for name in rules)

#: The aggregate methods of `cqfm-aggregateMethod`
#: (http://hl7.org/fhir/us/cqfmeasures/CodeSystem/aggregate-method), each as the SQL aggregate over the values.
AGGREGATE_METHODS: dict[str, str] = {
    "count": "COUNT({v})",
    "sum": "SUM({v})",
    "average": "AVG({v})",
    "median": "percentile({v}, 0.5)",
    "minimum": "MIN({v})",
    "maximum": "MAX({v})",
}

AGGREGATE_METHOD_URL = "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-aggregateMethod"
_OBSERVATION_CODE = "measure-observation"
_VALUE = "__value"
_NUMERIC = ("tinyint", "smallint", "int", "integer", "bigint", "long", "short", "byte", "decimal", "double", "float",
            "real", "numeric")

_CV_UNSUPPORTED = ("A continuous-variable score combines the values of its Measure Observation, and no observation "
                   "was given: pass the observation that parse_observation reads from the Measure.")


def parse_scoring(resource: Mapping[str, Any] | None) -> str | None:
    """SPEC-SCORING-METHODOLOGY — ``Measure.scoring`` as a plain code, or None.

    An unrecognized code is dropped rather than passed through: a typo reaching a surface as a string
    would be indistinguishable from a measure that declared nothing. ``text`` is the human label, and is
    accepted only where it happens to be a code.
    """
    scoring = (resource or {}).get("scoring")
    if not isinstance(scoring, dict):
        return None
    for coding in scoring.get("coding") or ():
        code = coding.get("code") if isinstance(coding, dict) else None
        if isinstance(code, str) and code.strip() in SCORING_KINDS:
            return code.strip()
    text = scoring.get("text")
    return text.strip() if isinstance(text, str) and text.strip() in SCORING_KINDS else None


@dataclass(frozen=True)
class MeasureObservation:
    """RUN-CLIENT-MEASURE-SCORE — a measure's declared observation: the function and its aggregate method."""

    function: str
    aggregate: str

    def __post_init__(self) -> None:
        if self.aggregate not in AGGREGATE_METHODS:
            raise ValueError(f"an aggregate method is one of {sorted(AGGREGATE_METHODS)}; got {self.aggregate!r}")


def parse_observation(resource: Mapping[str, Any] | None) -> MeasureObservation | None:
    """RUN-CLIENT-MEASURE-SCORE — the first group's Measure Observation and its ``cqfm-aggregateMethod``, or None.

    The function is the population's ``criteria.expression``. A population with no function or no recognized
    aggregate method gives None, as an unrecognized scoring code does in :func:`parse_scoring`: the method is
    declared, never inferred.
    """
    for group in (resource or {}).get("group") or ():
        for population in (group.get("population") or ()) if isinstance(group, dict) else ():
            if not isinstance(population, dict):
                continue
            codes = {c.get("code") for c in ((population.get("code") or {}).get("coding") or ()) if isinstance(c, dict)}
            if _OBSERVATION_CODE not in codes:
                continue
            function = (population.get("criteria") or {}).get("expression")
            method = next((e.get("valueCode") for e in population.get("extension") or ()
                           if isinstance(e, dict) and e.get("url") == AGGREGATE_METHOD_URL), None)
            if isinstance(function, str) and function.strip() and method in AGGREGATE_METHODS:
                return MeasureObservation(function=function.strip(), aggregate=method)
            return None
        return None
    return None


CRITERIA_REFERENCE_URL = "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-criteriaReference"
#: The population whose members are taken out of each population a measure observation may observe.
_EXCLUSION_OF = {"denominator": "denominator-exclusion", "numerator": "numerator-exclusion",
                 "measure-population": "measure-population-exclusion"}


def observed_populations(resource: Mapping[str, Any] | None) -> dict[str, ObservedPopulation]:
    """BUILD-CLIENT-OBSERVATION — the population each Measure Observation of the Measure observes, by function.

    A measure observation's ``cqfm-criteriaReference`` names, by ``id``, the population of its group whose members it
    observes (a ratio measure's Denominator or Numerator). That population's exclusions are the group's population of
    the matching exclusion code (``denominator-exclusion`` for ``denominator``), when the group has one. An
    observation with no reference is left out: it observes the Measure Population (``CqlQuery.with_observations``).
    A reference to no population of its group is refused, as is one function observing two populations.
    """
    observed: dict[str, ObservedPopulation] = {}
    for group in (resource or {}).get("group") or ():
        populations = [p for p in (group.get("population") or ()) if isinstance(p, dict)] \
            if isinstance(group, dict) else []

        def codes(p: Mapping[str, Any]) -> set[str]:
            return {c.get("code") for c in ((p.get("code") or {}).get("coding") or ()) if isinstance(c, dict)}

        def expression(p: Mapping[str, Any]) -> str | None:
            e = (p.get("criteria") or {}).get("expression")
            return e.strip() if isinstance(e, str) and e.strip() else None

        for p in populations:
            ref = next((e.get("valueString") for e in p.get("extension") or ()
                        if isinstance(e, dict) and e.get("url") == CRITERIA_REFERENCE_URL), None)
            function = expression(p)
            if _OBSERVATION_CODE not in codes(p) or ref is None or function is None:
                continue
            target = next((q for q in populations if q.get("id") == ref), None)
            if target is None or expression(target) is None:
                raise ValueError(f"the measure observation {function!r} references {ref!r}, which names no population "
                                 "of its group")
            excluded = next((expression(q) for q in populations
                             if any(_EXCLUSION_OF.get(c) in codes(q) for c in codes(target))), None)
            stated = ObservedPopulation(population=expression(target), exclusions=excluded)
            if observed.get(function, stated) != stated:
                raise ValueError(f"the measure observation {function!r} observes two populations: "
                                 f"{observed[function].population!r} and {stated.population!r}")
            observed[function] = stated
    return observed


@dataclass(frozen=True)
class ObservationValues:
    """The values of a built observation define (`BUILD-CLIENT-OBSERVATION`), as SQL selecting ``__subject_id``
    and ``__value``, one row per member. ``episode`` is true when each patient holds a list of values."""

    sql: str
    episode: bool


def observation_values(relation: str, columns: Mapping[str, str]) -> ObservationValues:
    """RUN-CLIENT-MEASURE-SCORE — SQL over a built observation define's relation, one row per member's value.

    A patient-based observation holds one value per patient. An episode-based one holds a list per patient, which
    is exploded. Each patient's row is taken once (``DISTINCT``), so a join fan-out repeats no value. Only a numeric
    value is combined: a Quantity, a duration with its unit, or any other value raises.
    """
    col = value_column(columns)
    if col is None:
        raise MetricsUnavailable(f"the observation relation {relation} has no value column")
    if ORDINAL in columns and not _is_list(columns[col]):
        raise MetricsUnavailable(f"the observation relation {relation} holds one row per element with no populated "
                                 "element key, so its members cannot be told apart")
    episode = _is_list(columns[col])
    element = columns[col].split("<", 1)[1].rsplit(">", 1)[0] if episode else columns[col]
    if not element.strip().lower().startswith(_NUMERIC):
        raise MetricsUnavailable(f"the observation's values are {element}; only numeric values are combined")
    distinct = f"SELECT DISTINCT {SUBJECT_ID}, {quote(col)} AS {_VALUE} FROM {relation}"
    if episode:
        return ObservationValues(
            sql=f"SELECT {SUBJECT_ID}, explode({_VALUE}) AS {_VALUE} FROM ({distinct})", episode=True)
    return ObservationValues(sql=distinct, episode=False)


@dataclass(frozen=True)
class MeasureScore:
    """RUN-CLIENT-MEASURE-SCORE — what a measure reports, with the counted figures it was taken from.

    ``kind`` is ``rate`` (proportion), ``ratio``, ``count`` (cohort), ``observation`` (continuous-variable)
    or ``unsupported``. ``numerator`` and ``base`` are the CASCADED counts the score divides, which are not the
    populations' own counts: a rate reads "3,100 of 8,150", the Numerator within the Denominator less its
    removals. ``value`` is None when the base is empty: no patient is in the denominator, so there is no rate
    to state. For an ``observation`` score, ``value`` is the ``aggregate`` of the observation's values and
    ``base`` is the number of values combined.
    """

    scoring: str
    kind: str
    value: float | None = None
    numerator: int | None = None
    base: int | None = None
    population: str | None = None
    why: str | None = None
    provenance: str = PROVENANCE_RUN
    aggregate: str | None = None

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"scoring": self.scoring, "kind": self.kind, "provenance": self.provenance}
        for key, value in (("value", self.value), ("numerator", self.numerator), ("base", self.base),
                           ("population", self.population), ("why", self.why), ("aggregate", self.aggregate)):
            if value is not None:
                out[key] = value
        return out


def subjects_sql(relation: str, columns: Mapping[str, str]) -> str:
    """SQL selecting the distinct subjects who met one define, over its result relation and columns.

    The met predicate is `relation.met_expr`'s: a boolean contributes only ``true``, a list only when
    non-empty, anything else its presence."""
    col = value_column(columns)
    met = met_expr(col, columns.get(col) if col else None)
    return f"SELECT DISTINCT {met} AS {SUBJECT_ID} FROM {relation} WHERE {met} IS NOT NULL"


def measure_score(*, scoring: str | None, declared: Iterable[str], subjects: Mapping[str, str],
                  execute: Execute, observation: MeasureObservation | None = None,
                  values: ObservationValues | None = None) -> MeasureScore:
    """RUN-CLIENT-MEASURE-SCORE — score a measure from each declared population's met-subject SQL.

    ``declared`` is every define the measure's root library declares; the populations among them are the
    formula's terms. ``subjects`` maps each declared population to SQL selecting its met subjects
    (:func:`subjects_sql`). One statement counts every term. A continuous-variable score also takes the declared
    ``observation`` and its ``values`` (:func:`observation_values`).
    """
    if scoring not in SCORING_KINDS:
        raise ValueError(f"a score needs a declared scoring type, one of {sorted(SCORING_KINDS)}; got {scoring!r}")
    if scoring == "continuous-variable":
        if observation is None:
            return MeasureScore(scoring=scoring, kind="unsupported", why=_CV_UNSUPPORTED)
        if values is None:
            raise MetricsUnavailable(f"the observation {observation.function!r} has no result to score from "
                                     "(BUILD-CLIENT-OBSERVATION): run it as a target")
        return _observation_score(declared, subjects, execute, observation, values)
    rules = CASCADES[scoring]
    present = [name for name in rules if name in set(declared)]
    if INITIAL not in present:
        raise MetricsUnavailable(f"a {scoring} measure must declare an {INITIAL!r} to be scored")
    unread = [name for name in present if name not in subjects]
    if unread:
        raise MetricsUnavailable(f"the declared population(s) {unread} have no result to score from "
                                 "(SPEC-POPULATION-CASCADE)")
    counted = _cascaded_counts(scoring, present, subjects, execute)
    return _score_from_counts(scoring, counted)


def _score_from_counts(scoring: str, counted: Mapping[str, int]) -> MeasureScore:
    """RUN-CLIENT-MEASURE-SCORE — the score's arithmetic over the cascaded counts, the one place it is written.

    The whole population score and each stratum's score (:func:`stratified_scores`) divide here, so they agree."""
    if scoring == "cohort":
        return MeasureScore(scoring=scoring, kind="count", population=INITIAL, numerator=counted[INITIAL])
    if scoring == "proportion":
        numerator = counted.get(NUMERATOR)
        if numerator is None:
            raise MetricsUnavailable(f"a proportion measure must declare a {NUMERATOR!r} to be scored")
        denominator = counted.get(DENOMINATOR, counted[INITIAL])
        base = denominator - counted.get(EXCLUSIONS, 0) - counted.get(EXCEPTIONS, 0)
        return MeasureScore(scoring=scoring, kind="rate", numerator=numerator, base=base,
                            value=numerator / base if base > 0 else None)
    # HL7 CQF Measures ratio: (Numerator - Numerator Exclusions) / (Denominator - Denominator Exclusions).
    if NUMERATOR not in counted or DENOMINATOR not in counted:
        raise MetricsUnavailable(f"a ratio measure must declare a {NUMERATOR!r} and a {DENOMINATOR!r}")
    numerator = counted[NUMERATOR] - counted.get(NUM_EXCLUSIONS, 0)
    base = counted[DENOMINATOR] - counted.get(EXCLUSIONS, 0)
    return MeasureScore(scoring=scoring, kind="ratio", numerator=numerator, base=base,
                        value=numerator / base if base > 0 else None)


@dataclass(frozen=True)
class StratumScore:
    """APP-RATE-BY-STRATUM — one bin of one cut, with the measure scored among its patients only."""

    bin: str
    score: MeasureScore

    def to_dict(self) -> dict[str, Any]:
        return {"bin": self.bin, "score": self.score.to_dict()}


def stratified_scores(*, scoring: str | None, declared: Iterable[str], subjects: Mapping[str, str],
                      bins_sql: str, execute: Execute) -> list[StratumScore]:
    """APP-RATE-BY-STRATUM — the measure's score within each bin of one cut, in one statement.

    ``bins_sql`` selects ``(__subject_id, bin)``, one row per patient. Each population is counted within the
    cascade as :func:`measure_score` counts it, then grouped by the patient's bin, and each bin is scored by the
    same arithmetic (:func:`_score_from_counts`). A bin holds the patients the cut puts there; a patient the cut
    has no value for falls in the ``Unknown`` bin. Proportion, ratio and cohort scores are stratified. A
    continuous-variable score is not, and asking raises."""
    sql, present = stratified_scores_sql(scoring=scoring, declared=declared, subjects=subjects, bins_sql=bins_sql)
    return stratified_scores_of(execute(sql), scoring=scoring, present=present)


def stratified_scores_sql(*, scoring: str | None, declared: Iterable[str], subjects: Mapping[str, str],
                          bins_sql: str) -> tuple[str, list[str]]:
    """:func:`stratified_scores`'s statement and the populations it counts, for a caller that runs several cuts'
    statements side by side (``run_together``)."""
    if scoring not in SCORING_KINDS:
        raise ValueError(f"a score needs a declared scoring type, one of {sorted(SCORING_KINDS)}; got {scoring!r}")
    if scoring == "continuous-variable":
        raise ValueError("a continuous-variable score is not stratified (APP-RATE-BY-STRATUM)")
    rules = CASCADES[scoring]
    present = [name for name in rules if name in set(declared)]
    if INITIAL not in present:
        raise MetricsUnavailable(f"a {scoring} measure must declare an {INITIAL!r} to be scored")
    unread = [name for name in present if name not in subjects]
    if unread:
        raise MetricsUnavailable(f"the declared population(s) {unread} have no result to score from "
                                 "(SPEC-POPULATION-CASCADE)")
    index = {name: i for i, name in enumerate(present)}
    cohorts = []
    for name in present:
        all_of, none_of = rules[name]
        cohorts.append(([index[p] for p in (*all_of, name) if p in index],
                        [index[p] for p in none_of if p in index]))
    return cohort_count_by_sql([subjects[name] for name in present], cohorts, bins_sql), present


def stratified_scores_of(rows: list[tuple] | None, *, scoring: str, present: list[str]) -> list[StratumScore]:
    """:func:`stratified_scores`'s scores, from the rows of :func:`stratified_scores_sql`."""
    by_bin: dict[str, dict[str, int]] = {}
    for row in rows or []:
        label = str(row[1]) if row[1] is not None else UNKNOWN_BIN
        counts = by_bin.setdefault(label, {})
        name = present[int(row[0])]
        counts[name] = counts.get(name, 0) + int(row[2] or 0)
    out = []
    for label, counts in by_bin.items():
        if not counts.get(INITIAL):
            continue
        out.append(StratumScore(bin=label, score=_score_from_counts(
            scoring, {name: counts.get(name, 0) for name in present})))
    return out


def selection_score(*, library: str, data_source_id: str, eval_id: str, draft: str, closure: ClosureSource,
                    results_catalog: str, execute: Execute, scoring: str | None,
                    declared: Iterable[str], **_: Any) -> MeasureScore:
    """RUN-CLIENT-MEASURE-SCORE — score a measure from one complete selection's saved results.

    Takes the same options the other derivations do (``**_`` absorbs the ones scoring does not read).
    The populations are the root library's. A saved selection holds no observation define, so a
    continuous-variable measure is stated unsupported here."""
    declared = list(declared)
    libraries = closure.closure(data_source_id, eval_id, root=library, draft=draft)
    located: dict[str, PinnedRelation] = {}
    for name in POPULATIONS & set(declared):
        ref = locate(libraries, library, name)
        if ref is not None:
            located[name] = ref
    columns = relation_columns(results_catalog, located.values())
    subjects = {name: subjects_sql(result_relation(ref, eval_id), columns[ref]) for name, ref in located.items()}
    return measure_score(scoring=scoring, declared=declared, subjects=subjects, execute=execute)


def _observation_score(declared: Iterable[str], subjects: Mapping[str, str], execute: Execute,
                       observation: MeasureObservation, values: ObservationValues) -> MeasureScore:
    """RUN-CLIENT-MEASURE-SCORE — the declared aggregate of the observation's values over the cascade's members.

    A member is a patient in the Initial Population and the Measure Population. For a patient-based measure the
    patient must also be outside the Measure Population Exclusions. For an episode-based one the built define
    already left the excluded members out, so a patient with one excluded visit keeps the others.
    """
    present = [name for name in CASCADES["continuous-variable"] if name in set(declared)]
    for required in (INITIAL, MEASURE_POPULATION):
        if required not in present:
            raise MetricsUnavailable(f"a continuous-variable measure must declare a {required!r} to be scored")
    unread = [name for name in present if name not in subjects]
    if unread:
        raise MetricsUnavailable(f"the declared population(s) {unread} have no result to score from "
                                 "(SPEC-POPULATION-CASCADE)")
    within = [f"{SUBJECT_ID} IN (SELECT {SUBJECT_ID} FROM ({subjects[name]}))" for name in (INITIAL, MEASURE_POPULATION)]
    if not values.episode and MEASURE_POP_EXCLUSIONS in present:
        within.append(f"{SUBJECT_ID} NOT IN (SELECT {SUBJECT_ID} FROM ({subjects[MEASURE_POP_EXCLUSIONS]}))")
    method = AGGREGATE_METHODS[observation.aggregate].format(v=_VALUE)
    rows = execute(f"SELECT {method}, COUNT({_VALUE}) FROM ({values.sql}) WHERE {' AND '.join(within)}") or []
    value, combined = (rows[0][0], int(rows[0][1] or 0)) if rows else (None, 0)
    if observation.aggregate == "count":
        value = combined
    return MeasureScore(scoring="continuous-variable", kind="observation", population=MEASURE_POPULATION,
                        aggregate=observation.aggregate, base=combined,
                        value=float(value) if value is not None else None)


def _is_list(type_name: str | None) -> bool:
    return bool(type_name) and type_name.strip().lower().split("<", 1)[0] == "array"


def _cascaded_counts(scoring: str, present: list[str], subjects: Mapping[str, str],
                     execute: Execute) -> dict[str, int]:
    """SPEC-POPULATION-CASCADE — each present population counted within the populations before it.

    Population ``p`` counted is the cohort "in every ``all_of``, in ``p``, in no ``none_of``", over the
    populations the measure declares. ``cohort_count_sql`` reports each cohort's size."""
    index = {name: i for i, name in enumerate(present)}
    cohorts = []
    for name in present:
        all_of, none_of = CASCADES[scoring][name]
        cohorts.append(([index[p] for p in (*all_of, name) if p in index],
                        [index[p] for p in none_of if p in index]))
    rows = execute(cohort_count_sql([subjects[name] for name in present], cohorts, [])) or []
    sizes = {int(row[0]): int(row[2] or 0) for row in rows if int(row[1]) == -1}
    return {name: sizes.get(i, 0) for i, name in enumerate(present)}
