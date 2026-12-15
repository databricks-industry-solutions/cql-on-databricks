"""Request models that more than one PACKAGE needs — and a note on why each is here.

A model two packages construct cannot live in either without making one depend on the other for a
dataclass.

`TranslateRequest` is shared by three endpoints that belong to three DIFFERENT systems:

| endpoint | system | fields it actually reads |
|---|---|---|
| `POST /api/translate` | the compiler proxy | `cql`, `includes`, `include_elm` |
| `POST /api/libraries/resolve` | knowledge (`KNOWLEDGE-RESOLVE-API`) | `cql` |
| `POST /api/sample-run` | Specification Explorer (`APP-NO-UI-MOCK`) | `cql` |

**It is not a shared CONTRACT; it is one class reused for convenience.** Two of the three consumers read
a single field, so there is no coupling here to resolve — only a class to stop sharing, by letting each
router declare the body it actually reads.

That is deliberately NOT done in the routerizing change, because narrowing a model changes the generated
OpenAPI schema (three declared fields become one) while changing no request handling at all — Pydantic
defaults to `extra="ignore"`, so a client posting all three fields is unaffected either way. A schema
change buried inside a 1,800-line mechanical move is invisible; it belongs in a commit where the schema
diff IS the commit. `CALC-API` owns the compiler/calculation base-path split and is the natural home,
but this is small enough not to wait for it.
"""
from __future__ import annotations

from datetime import datetime

from pydantic import BaseModel, Field


class TranslateRequest(BaseModel):
    cql: str = ""
    includes: list[str] | None = None
    #: RUN-ADDRESS-LOCATION — where the includes resolve first; None is the environment's knowledge.
    location: str | None = None
    #: DOC-ENVIRONMENT-PICKER — the environment whose knowledge resolves the includes; None is the default.
    environment: str | None = None
    # APP-SPEC-MODEL: also return the ELM (and source) of every library in the include closure.
    # The Define lens derives its whole model from ELM — membership, signatures, bodies via statement
    # locators, dependency edges — so it needs the includes compiled, not just resolved. Off by default:
    # callers that only want diagnostics (the authoring editor) should not pay for N extra translates.
    include_elm: bool = False


# SPEC-READ-REF, APP-COHORT-ALGEBRA — the insight request bodies of the Specification Explorer's
# `/api/libraries/…` routes (`routes/runs.py`).

class DefineRefDto(BaseModel):
    """A define, library-qualified."""

    name: str
    library: str

class MetricCohortDto(BaseModel):
    """SPEC-POPULATION-CASCADE — the subjects a define is counted among: in every `allOf` define and in no
    `noneOf` define. Both empty is every evaluated subject. The client derives it from the declared
    scoring; the server only counts."""

    model_config = {"populate_by_name": True}
    all_of: list[DefineRefDto] = Field(alias="allOf")
    none_of: list[DefineRefDto] = Field(alias="noneOf")

class MetricDefineDto(BaseModel):
    """One define the client wants a figure for, as IT derived the define from the ELM."""

    name: str
    library: str
    #: The ELM result type (`Boolean`, `List<Encounter>`). Decides the element grain, nothing else.
    resultType: str | None = None
    #: SPEC-POPULATION-CASCADE — required: a define with no stated cohort has no counted figure.
    cohort: MetricCohortDto

class ReadDto(BaseModel):
    """SPEC-READ-REF — one READ the client wants a figure for, as IT derived the read from the ELM.

    The client owns what a measure reads (`specRetrieves.ts`, `APP-SPEC-MODEL`); this carries just
    enough of that determination to identify the materialized scan answering it. `key` is the client's
    own dedupe key and comes straight back on the response, so neither side has to know the other's
    identifiers.
    """

    key: str
    #: Unqualified FHIR resource type — `Condition`, `Encounter`.
    type: str
    #: The QICore / US Core profiles this read resolves against, last segment only. The EXACT
    #: discriminator where one resource type is read through more than one profile.
    profiles: list[str] = []

class ReadMetricsRequest(BaseModel):
    """SPEC-READ-REF — the read-metrics request body. Module scope, for the reason `MeasureMetricsRequest`
    records: postponed annotations make a locally-defined body model silently degrade to a query param."""

    model_config = {"populate_by_name": True}
    reads: list[ReadDto] = []
    #: DOC-ENVIRONMENT-PICKER — the environment the figures are read in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    #: RUN-CLIENT-RESULT-SETS — the label of the complete selection to read, as its run returned it.
    draft: str = ""
    result_set: dict | None = Field(default=None, alias="resultSet")

class FlowCriterionDto(BaseModel):
    """One sibling criterion of a gate, library-qualified."""

    name: str
    library: str

class FlowGateDto(BaseModel):
    """APP-COHORT-ALGEBRA — one gate the client wants decomposed.

    THE BODY IS THE QUESTION. `specDocument.ts` already derives each population's Concepts
    (`SPEC-CONCEPTS` / `SPEC-PLACEMENT`) and the client re-reads that determination into these gates;
    the server has no ELM graph and building one would be a second opinion able to disagree with the
    first (`APP-SPEC-MODEL`). Same argument as the metrics request above.
    """

    model_config = {"populate_by_name": True}
    #: The population being entered.
    stage: str
    stage_library: str = Field(alias="stageLibrary")
    #: The cohort entering it. Absent means the stage's own relation bounds it.
    base: str | None = None
    base_library: str | None = Field(default=None, alias="baseLibrary")
    #: `all-of` (an entry conjunction) or `any-of` (the exclusion disjunction). Decides only whether a
    #: subject fails a criterion by missing it or by meeting it.
    polarity: str = "all-of"
    criteria: list[FlowCriterionDto] = []

class CohortFlowRequest(BaseModel):
    """APP-COHORT-ALGEBRA — the flow request body. Module scope for the reason above."""

    model_config = {"populate_by_name": True}
    gates: list[FlowGateDto] = []
    #: DOC-ENVIRONMENT-PICKER — the environment the figures are read in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    #: RUN-CLIENT-RESULT-SETS — the label of the complete selection to read, as its run returned it.
    draft: str = ""
    result_set: dict | None = Field(default=None, alias="resultSet")

class MeasureMetricsRequest(BaseModel):
    """APP-SPEC-MODEL — the metric request body.

    MODULE SCOPE, not nested in `create_app`. This file uses postponed annotations, so FastAPI resolves
    a handler's types through the MODULE namespace: a locally-defined body model is unresolvable there
    and silently degrades to a required QUERY parameter, which fails every request with
    `missing: query.req` rather than with anything naming the real problem.

    **THE EVALUATION SCOPE IS PART OF THE QUESTION.** A figure is a fact about one evaluation — one
    environment's data over one measurement period — so asking for "the measure's numbers" without naming it is
    asking something with several different true answers. The sample builder could
    ignore the scope because it invented the figures; a warehouse-backed one cannot even find the tables.
    """

    model_config = {"populate_by_name": True}
    defines: list[MetricDefineDto] = []
    #: DOC-ENVIRONMENT-PICKER — the environment the figures are read in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    #: RUN-CLIENT-RESULT-SETS — the label of the complete selection to read, as its run returned it.
    draft: str = ""
    result_set: dict | None = Field(default=None, alias="resultSet")
    #: RUN-CLIENT-MEASURE-SCORE — the measure's DECLARED scoring (`Measure.scoring`), which the score is
    #: computed under. Absent means none is declared, and no score is returned.
    scoring: str | None = None


class RunRequest(BaseModel):
    """SVC-RUN-STAGE — a run: the CQL, the environment it runs in and its overrides (``periodStart``, ``periodEnd``).
    The Specification Explorer's `/api/run` takes this body."""
    model_config = {"populate_by_name": True}
    cql: str = ""
    #: RUN-ADDRESS-LOCATION — where the library's includes resolve first (``store:<catalog>.knowledge`` or
    #: ``folder:<path>``); None is the environment's knowledge.
    location: str | None = None
    defines: list[str] | None = None
    overrides: dict[str, str] | None = None
    #: DOC-ENVIRONMENT-PICKER — the environment the run is in; None is the default.
    environment: str | None = None
    #: RUN-RECOMPUTE-OVERRIDE — run every define of the closure even where its rows are current.
    recompute: bool = False
    #: RUN-CLIENT-REFRESH-RESUME — explicit cutoff and stable logical session for retries.
    computed_since: datetime | None = None
    session_id: str | None = None


class SelectionScopeRequest(BaseModel):
    """APP-ANALYTICS — the evaluation an Analytics read is about: one complete selection of one environment and period.
    Module scope for the reason `MeasureMetricsRequest` records."""

    model_config = {"populate_by_name": True}
    #: DOC-ENVIRONMENT-PICKER — the environment the figures are read in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    #: RUN-CLIENT-RESULT-SETS — the label of the complete selection to read, as its run returned it.
    draft: str = ""
    result_set: dict | None = Field(default=None, alias="resultSet")
    #: APP-COMPUTE-TARGET — the SQL warehouse to read on; None means the deployment's.
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


class StrataRequest(SelectionScopeRequest):
    """APP-RATE-BY-STRATUM — the measure scored in each bin of each subject cut, under its declared scoring."""

    scoring: str


class CompareRequest(SelectionScopeRequest):
    """APP-COMPARE-DEFINES — two defines, and optionally the population both are counted within."""

    a: DefineRefDto
    b: DefineRefDto
    within: DefineRefDto | None = None


class MembersRequest(SelectionScopeRequest):
    """APP-MEMBER-LIST — one page of the Initial Population, with the criteria of one gate."""

    scoring: str
    criteria: list[DefineRefDto] = []
    landing: str | None = None
    search: str | None = None
    limit: int = 100
    offset: int = 0


class MemberDetailRequest(SelectionScopeRequest):
    """APP-MEMBER-DETAIL — one patient's result at each define. The id travels in the body, never in the URL."""

    subject: str
    defines: list[DefineRefDto] = []


class ValueSetReadDto(BaseModel):
    """APP-VALUESET-HITS — one read filtered by a value set: the type, the coded element and the value set."""

    type: str
    path: str
    name: str
    id: str
    version: str | None = None


class ValueSetHitsRequest(BaseModel):
    """APP-VALUESET-HITS — the value-set reads of a measure, counted over the environment's data."""

    model_config = {"populate_by_name": True}
    reads: list[ValueSetReadDto] = []
    environment: str | None = None
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


class SelectionAddressDto(BaseModel):
    """APP-RATE-MOVEMENT — one window's complete selection, as its run returned it."""

    model_config = {"populate_by_name": True}
    period_start: str = Field(alias="periodStart")
    period_end: str = Field(alias="periodEnd")
    draft: str = ""
    result_set: dict = Field(alias="resultSet")


class MovementRequest(BaseModel):
    """APP-RATE-MOVEMENT — two windows of one measure in one environment, and the measure's scoring."""

    model_config = {"populate_by_name": True}
    environment: str | None = None
    warehouse_id: str | None = Field(default=None, alias="warehouseId")
    scoring: str
    earlier: SelectionAddressDto
    later: SelectionAddressDto


class DateReadDto(BaseModel):
    """APP-DATA-FITNESS — one element the measure reads as a date, with the FHIR types the ELM gives it."""

    path: str
    types: list[str] = []


class TypeReadDto(BaseModel):
    """APP-DATA-FITNESS — one type the measure retrieves: the elements it reads, and those it reads as dates."""

    type: str
    elements: list[str] = []
    dates: list[DateReadDto] = []


class FitnessRequest(BaseModel):
    """APP-DATA-FITNESS — the types a measure reads, over the environment's data, and how far back its logic looks."""

    model_config = {"populate_by_name": True}
    environment: str | None = None
    warehouse_id: str | None = Field(default=None, alias="warehouseId")
    reads: list[TypeReadDto] = []
    period_end: str = Field(alias="periodEnd")
    months: int = 24
    #: The earliest date the logic reads, as the page derived it from the ELM; None when none looks back.
    reaches: str | None = None


class RecordReadDto(BaseModel):
    """APP-PATIENT-TIMELINE — one type the measure retrieves: its date reads, coded element and value sets."""

    model_config = {"populate_by_name": True}
    type: str
    dates: list[DateReadDto] = []
    code_path: str | None = Field(default=None, alias="codePath")
    value_sets: list[ValueSetReadDto] = Field(default=[], alias="valueSets")


class MemberTimelineRequest(SelectionScopeRequest):
    """APP-PATIENT-TIMELINE — one patient's records. The id travels in the body, never in the URL."""

    subject: str
    reads: list[RecordReadDto] = []
    #: The defines whose result is a resource or a list of them, as the ELM types them.
    defines: list[DefineRefDto] = []


class StandingDefineDto(BaseModel):
    """APP-PATIENT-STANDING — one define to rank, and how: a number, a Quantity's value or a list's length."""

    library: str
    name: str
    kind: str


class MemberStandingRequest(SelectionScopeRequest):
    """APP-PATIENT-STANDING — where one patient's values sit. The id travels in the body, never in the URL."""

    subject: str
    defines: list[StandingDefineDto] = []


class RateAtRiskRequest(SelectionScopeRequest):
    """APP-RATE-AT-RISK — the Numerator gate's criteria and polarity, and the criteria the page found reading a thin
    month, by index."""

    scoring: str
    criteria: list[DefineRefDto] = []
    polarity: str = "all-of"
    risky: list[int] = []


class StratumCombinationsRequest(SelectionScopeRequest):
    """APP-FAILURE-COMBINATIONS-BY-STRATUM — one gate, as `specDocument.ts` derived it, to cut by each stratum."""

    gate: FlowGateDto


class MemberWindowsRequest(BaseModel):
    """APP-PATIENT-WINDOWS — one patient's landing in each swept window. The id travels in the body, never in the URL."""

    model_config = {"populate_by_name": True}
    environment: str | None = None
    warehouse_id: str | None = Field(default=None, alias="warehouseId")
    scoring: str
    subject: str
    windows: list[SelectionAddressDto] = []
