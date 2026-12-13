"""BIND-DISCOVER-MEASURE-FACTS — the few facts a catalog card shows about a measure, read off its FHIR ``Measure``.

Each fact is what the resource declares, never a guess: a fact the resource does not declare is ``None``. Scoring
and improvement notation are ``Measure`` elements (FHIR R4 ``Measure.scoring``, ``Measure.improvementNotation``).
The subject is ``Measure.subjectCodeableConcept``, and FHIR R4 assumes ``Patient`` when it is absent. The population
basis is the HL7 CQF Measures ``cqfm-populationBasis`` extension on each group, and counts only when every group
declares the same one.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any

SCORING_SYSTEM = "http://terminology.hl7.org/CodeSystem/measure-scoring"
IMPROVEMENT_SYSTEM = "http://terminology.hl7.org/CodeSystem/measure-improvement-notation"
POPULATION_BASIS_URL = "http://hl7.org/fhir/us/cqfmeasures/StructureDefinition/cqfm-populationBasis"
SUBJECT_SYSTEM = "http://hl7.org/fhir/resource-types"


@dataclass(frozen=True)
class MeasureFacts:
    scoring: str | None  # "proportion" | "ratio" | "continuous-variable" | "cohort"
    improvement: str | None  # "increase" | "decrease"
    subject: str | None  # a resource type, "Patient" when the Measure names none; None when it names one we cannot read
    basis: str | None  # "boolean" (one result per subject) or a resource type, e.g. "Encounter"
    strata: int  # stratifiers over all groups


def _code(concept: Any, system: str) -> str | None:
    """The code of ``concept``'s coding in ``system``, or None."""
    if not isinstance(concept, dict):
        return None
    for coding in concept.get("coding") or []:
        if isinstance(coding, dict) and coding.get("system") == system and coding.get("code"):
            return str(coding["code"])
    return None


def _basis(group: dict[str, Any]) -> str | None:
    for ext in group.get("extension") or []:
        if isinstance(ext, dict) and ext.get("url") == POPULATION_BASIS_URL and ext.get("valueCode"):
            return str(ext["valueCode"])
    return None


def measure_facts(resource: dict[str, Any]) -> MeasureFacts:
    """The card facts of one FHIR ``Measure`` resource."""
    groups = [g for g in resource.get("group") or [] if isinstance(g, dict)]
    bases = {_basis(g) for g in groups}
    return MeasureFacts(
        scoring=_code(resource.get("scoring"), SCORING_SYSTEM),
        improvement=_code(resource.get("improvementNotation"), IMPROVEMENT_SYSTEM),
        subject=(_code(resource["subjectCodeableConcept"], SUBJECT_SYSTEM)
                 if "subjectCodeableConcept" in resource else "Patient"),
        basis=bases.pop() if len(bases) == 1 else None,
        strata=sum(len(g.get("stratifier") or []) for g in groups),
    )
