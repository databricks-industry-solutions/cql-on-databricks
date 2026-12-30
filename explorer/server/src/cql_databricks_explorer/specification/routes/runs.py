"""RUN-CLIENT-MIGRATION, RUN-CLIENT-REQUEST-REOPEN — Explorer runs and current reads as the caller.

The ``draft`` wire field is a presentation/cache label. The resultSet JSON body carries calculation
request context for recompilation and tag discovery. DOC-ENVIRONMENT-PICKER, RUN-CLIENT-DRAFT-RESULTS: every run is
in the environment the Explorer has picked (None is the default), reads its data and terminology with the open
folder's libraries over its knowledge, and writes its draft schema as the user. It reuses the caller's own results
there, then the environment's official ones in its ``results``, never another user's (`RUN-CLIENT-RESULT-OWNERSHIP`).
APP-COMPUTE-TARGET: every request may name the SQL warehouse it runs on; none means the deployment's.
APP-RUN-LOG: every Refresh and Automatic run, and every window of a sweep, completed or failed, is handed to the
background run log before its last frame is sent.
APP-ROLLING-WINDOWS: ``/api/explorer/sweep-stream`` runs one library over several windows, one run per window.
RUN-PROGRESS-TASKS: ``/api/run-stream`` sends the run's definitions and their states as each one finishes.
"""
from __future__ import annotations

import base64
import hashlib
import json
import logging
from collections.abc import Callable, Iterator
from contextvars import copy_context
from dataclasses import dataclass, replace
from datetime import date, datetime, timezone
from queue import SimpleQueue
from threading import Event, Lock, Thread
from typing import Any, Literal

from fastapi import APIRouter, Header
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, Field

from cql_databricks.resolvers.environment import Environment, EnvironmentLookupError, EnvironmentResolver, quoted
from cql_databricks.resolvers.in_flight import InFlight
from cql_databricks.resolvers.interfaces import Resolvers
from cql_databricks.compiler.libraries import LibraryFiles
from cql_databricks.compiler.resolve import ResolutionError
from cql_databricks.data_bindings import ContentResolver, StatementObserver, WarehouseSession
from cql_databricks_explorer.specification.data_bindings import user_workspace_files
from cql_databricks.result import (ResultsUnavailable, RunStopped, StepRecord, materialize, open_result_set,
                                     prepare_calculation, request_key)
from cql_databricks.result.change_log import latest_change
from cql_databricks.result.store import current_principal
from cql_databricks.result.insights.evaluation import MetricsUnavailable
from cql_databricks.result.insights.flow import (GateRequest, cohort_flow as build_cohort_flow,
                                                 combinations_by_stratum)
from cql_databricks.result.insights.metrics import Cohort, measure_metrics as build_measure_metrics
from cql_databricks.result.insights.profile import define_profile as build_define_profile
from cql_databricks.result.insights.score import selection_score
from cql_databricks.result.selection_reading import (SelectionClosure, open_selection, selection_address,
                                                       selection_counts)
from cql_databricks.result.insights.analytics import (ValueSetRead, compare_defines, member_detail, member_list,
                                                      rate_at_risk, selection_strata, value_set_hits)
from cql_databricks.result.insights.fitness import TypeRead, data_fitness
from cql_databricks.result.insights.journey import RecordRead, StandingRequest, member_standing, member_timeline
from cql_databricks.result.insights.shapes import DateRead
from cql_databricks.result.insights.trend import movement, rolling_windows, window_landings
from cql_databricks_explorer.specification.dto import (CohortFlowRequest, CompareRequest, FitnessRequest, MeasureMetricsRequest,
                                         MemberDetailRequest, MembersRequest, MemberStandingRequest,
                                         MemberTimelineRequest, MemberWindowsRequest, MovementRequest,
                                         RateAtRiskRequest, RunRequest, StrataRequest,
                                         StratumCombinationsRequest, ValueSetHitsRequest)
from cql_databricks_explorer.specification.result_record import Record, ResultRecords, record_key, standing
from cql_databricks_explorer.specification.run_log import RunContext, RunLogEntry, RunRecorder

log = logging.getLogger(__name__)

#: APP-RESULT-RECORD — why a define a recorded run returns was reused.
RECORDED = "recorded complete result (APP-RESULT-RECORD)"


@dataclass(frozen=True)
class CalculationSettings:
    """RUN-CLIENT-DRAFT-RESULTS — bounded interactive storage."""
    capacity: int = 10_000


@dataclass
class CalculationEnv:
    """SEC-OBO — capture request transports before a stream enters a worker thread.

    APP-COMPUTE-TARGET — the transports take the chosen warehouse ID, or None for the deployment's.
    ``warehouses`` lists the warehouses the signed-in user can see, plus that default.
    RUN-CLIENT-SESSION-REUSE — ``user_session`` is the signed-in user's held warehouse session, built on the
    request thread (SEC-OBO). The App keeps it open across runs and requests, so no route closes it.
    APP-RUN-LOG — a run observes its own statements through ``session.observed``; ``run_context`` resolves who
    runs and on which warehouse, on the request thread; ``run_log`` hands a finished run to the background writer.
    """
    user_session: Callable[[str | None], WarehouseSession]
    settings: Callable[[], CalculationSettings]
    run_context: Callable[[str | None], RunContext]
    run_log: Callable[[RunLogEntry], None]
    warehouses: Callable[[], dict] = lambda: {"default": None, "warehouses": []}
    #: RUN-ADDRESS-LOCATION — reads a folder location as the signed-in user; built on the request thread.
    files: Callable[[], LibraryFiles] = user_workspace_files
    #: CLIENT-ENVIRONMENT-CACHE — the signed-in user's environments on a runner; the App's is the process's cache
    #: (``cql_databricks_common.environments.user_environments``). Built on the request thread.
    environments: Callable[[Any], EnvironmentResolver] = EnvironmentResolver
    #: KNOWLEDGE-LAKE-DIRECT — the signed-in user's content of an environment. The App's is the user's corpus its
    #: knowledge routes hold (``EnvironmentContents``), so a page's runs and figure reads load it once, not once per
    #: request. Built on the request thread.
    content: Callable[[Environment, EnvironmentResolver], ContentResolver] = (
        lambda environment, environments: environments.content(environment))


class CalculationRequest(RunRequest):
    """RUN-CLIENT-MIGRATION — do not silently accept legacy modes, subject limits or data_as_of."""
    model_config = {"populate_by_name": True, "extra": "forbid"}
    #: APP-COMPUTE-TARGET — the SQL warehouse to run on; None means the deployment's.
    warehouse_id: str | None = None
    #: APP-RUN-LOG — the Explorer action that started the run. Recorded, never acted on.
    trigger: Literal["refresh", "automatic"]
    #: APP-RUN-STOP — the page's own name for this run, which ``/api/explorer/run-stop`` stops it by. None is a run
    #: that only its end stops.
    stop_key: str | None = None


class StopRequest(BaseModel):
    """APP-RUN-STOP — the run to stop, by the key its page sent with it."""
    model_config = {"extra": "forbid"}
    stop_key: str


class SweepRequest(CalculationRequest):
    """APP-ROLLING-WINDOWS — a run request whose period the windows step back from, and the scoring each window's
    score is read with."""
    windows: int = 12
    #: How far apart the windows end: ``month`` (rolling) or ``year`` (the same season each year).
    step: Literal["month", "year"] = "month"
    scoring: str | None = None
    #: APP-RUN-LOG — each window is logged as a run started by a sweep.
    trigger: Literal["sweep"] = "sweep"


class ReopenRequest(BaseModel):
    """RUN-CLIENT-REQUEST-REOPEN — the displayed calculation, to reopen read-only. CQL travels in JSON."""
    model_config = {"populate_by_name": True, "extra": "forbid"}
    cql: str
    #: RUN-ADDRESS-LOCATION — where the library's includes resolve first; None is the environment's knowledge.
    location: str | None = None
    #: DOC-ENVIRONMENT-PICKER — the environment the calculation ran in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


class ResultReadRequest(BaseModel):
    """RUN-CLIENT-REQUEST-REOPEN — the calculation request travels in JSON, never the URL."""
    model_config = {"populate_by_name": True, "extra": "forbid"}
    result_set: dict = Field(alias="resultSet")
    library: str = ""
    version: str = ""
    #: DOC-ENVIRONMENT-PICKER — the environment the calculation ran in; None is the default.
    environment: str | None = None
    period_start: str | None = Field(default=None, alias="periodStart")
    period_end: str | None = Field(default=None, alias="periodEnd")
    draft: str = ""
    define_library: str | None = Field(default=None, alias="defineLibrary")
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


class MetricsBody(MeasureMetricsRequest):
    """APP-COMPUTE-TARGET — a metrics read on the chosen warehouse."""
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


class FlowBody(CohortFlowRequest):
    """APP-COMPUTE-TARGET — a cohort-flow read on the chosen warehouse."""
    warehouse_id: str | None = Field(default=None, alias="warehouseId")


def _cohort(dto) -> Cohort:
    """SPEC-POPULATION-CASCADE — the wire cohort as the counting module takes it."""
    return Cohort(all_of=tuple((r.library, r.name) for r in dto.all_of),
                  none_of=tuple((r.library, r.name) for r in dto.none_of))


def _session(instance: str, library: str, version: str, population: str, period,
             location: str | None = None) -> str:
    """RUN-CLIENT-RESULT-SETS — scope the logical session; CQL edits replace its selection.

    RUN-ADDRESS-LOCATION — the location is part of the scope, so a folder's copy of a library and a store's copy of
    the same name and version keep separate selections in one tab."""
    if not instance.strip():
        raise ValueError("a logical session instance is required")
    year = date.today().year
    scope = [instance, library, version, population, period[0] or f"{year}-01-01",
             period[1] or f"{year}-12-31"] + ([location] if location else [])
    return hashlib.sha256(json.dumps(scope, separators=(",", ":")).encode()).hexdigest()


def _handle(instance: str, selection_id: str) -> str:
    return "durable." + base64.urlsafe_b64encode(json.dumps([instance, selection_id]).encode()).decode()


class TaskProgress:
    """RUN-PROGRESS-TASKS — the run's planned definitions and the state of each, as ``executing`` frames.

    ``planned`` is the client's ``on_plan``, ``started`` its ``on_start`` and ``step`` its ``on_step``; each sends
    one frame through ``emit``. A started definition is ``running`` until its step arrives (RUN-CLIENT-PARALLEL-DEFINES:
    several may run at once). A reused or computed step is ``completed``, a failed one ``failed`` and one cancelled
    because another failed ``skipped``.
    """

    def __init__(self, emit: Callable[[dict], None]) -> None:
        self._emit = emit
        self._keys: tuple[str, ...] = ()
        self._states: dict[str, str] = {}

    def planned(self, keys: tuple[str, ...]) -> None:
        self._keys = keys
        self._emit(self.frame())

    def started(self, key: str) -> None:
        self._states[key] = "running"
        self._emit(self.frame())

    def step(self, step: StepRecord) -> None:
        self._states[step.definition] = ("skipped" if step.decision == "cancelled" else
                                         "failed" if step.error else "completed")
        self._emit(self.frame())

    def frame(self) -> dict:
        tasks = [{"taskKey": key, "status": self._states.get(key, "pending")} for key in self._keys]
        return {"stage": "executing", "status": "running", "tasks": tasks}


_REFUSED = (ResolutionError, ResultsUnavailable, MetricsUnavailable, ValueError, PermissionError,
            EnvironmentLookupError)


class SelectionMismatch(ResultsUnavailable):
    """RUN-CLIENT-RESULT-SETS — a read names a complete selection of another period, library or environment than the
    one it asks about: an error in the request, which reopening cannot mend."""


def router(*, compiler, env: CalculationEnv) -> APIRouter:
    """RUN-CLIENT-MIGRATION — one durable path for execution and result derivations."""
    router = APIRouter()
    #: APP-RESULT-RECORD — this process's records of each user's last complete runs.
    records = ResultRecords()
    #: RUN-CLIENT-REQUEST-REOPEN — each user's reopen of a selection while it runs, which the page's other reads of
    #: that selection wait on.
    reopening: InFlight = InFlight()
    #: APP-RUN-STOP — the stop of each run this process is streaming, by the key its page sent.
    stops: dict[str, Event] = {}
    stops_lock = Lock()

    @dataclass
    class Acting:
        settings: CalculationSettings
        execute: Callable
        run: Callable
        environment: Environment
        content: ContentResolver
        files: LibraryFiles
        environments: EnvironmentResolver
        #: SEC-OBO — who runs, and on which warehouse.
        context: RunContext

        def resolvers(self, *, capacity: int | None = None) -> Resolvers:
            """CLIENT-RESOLVERS, RUN-CLIENT-DRAFT-RESULTS — the environment's data and terminology, and a store that
            finds the user's own results, then the official ones, and writes into its draft schema."""
            return self.environments.resolvers(self.environment,
                                               self.environments.draft_store(self.environment, capacity=capacity))

        @property
        def patient(self) -> str:
            """BIND-PUBLISHED-VIEW — the environment's ``patient`` data table, which the demographics and totals read.
            An environment with none fails, naming it."""
            table = dict(self.environment.data).get("patient")
            if table is None:
                raise EnvironmentLookupError(f"environment {self.environment.name!r} has no data table patient "
                                             f"(DATA-ENVIRONMENT-LAYOUT)")
            return quoted(*table)

    def acting(warehouse: str | None, environment: str | None,
               observer: StatementObserver | None = None) -> Acting:
        """RUN-CLIENT-SESSION-REUSE — a run's runner and ``Execute`` share the user's held session.

        DOC-ENVIRONMENT-PICKER — the environment is found as the user (`CLIENT-ENVIRONMENT-RESOLVER`), and its content
        is the user's held content (`KNOWLEDGE-LAKE-DIRECT`)."""
        return acting_on(warehouse, environment, env.user_session(warehouse).observed(observer))

    def reading(warehouse: str | None, environment: str | None) -> Acting:
        """RUN-CLIENT-SESSION-REUSE — a read's runner and ``Execute`` are the user's held session's side connections,
        so a page's reads run beside each other and beside a run, as the user (`SEC-OBO`), and never wait on the main
        connection's run. A read writes nothing and calls no runtime function, so it needs no warm sandbox."""
        return acting_on(warehouse, environment, env.user_session(warehouse).background)

    def acting_on(warehouse: str | None, environment: str | None, run) -> Acting:
        environments = env.environments(run)
        picked = environments.resolve(environment)
        return Acting(env.settings(), run.execute, run, picked, env.content(picked, environments), env.files(),
                      environments, env.run_context(warehouse))

    def counts(results, root, handle, execute, counted=None):
        """The root library's defines and their counts: ``counted`` when a record holds them, else counted now."""
        counted = counted if counted is not None else selection_counts(results, execute=execute)
        origins = {d.key: json.loads(d.origin_json) for d in results.selection.definitions}
        defines = []
        for name, key in results.selection.targets.items():
            origin = origins[key]
            if origin["library"] == root:
                subjects, elements = counted[name]
                defines.append({"name": origin["define"], "define": origin["define"], "subjects": subjects,
                                "elements": elements, "status": "computed", "computed": True})
        return {"schema": ".".join(results.selection.destination), "libraryName": root,
                "version": next(o["version"] for o in origins.values() if o["library"] == root),
                "versionKind": "private",
                "draft": handle, "defines": defines}

    def run_events(req: RunRequest, a: Acting, instance: str, recorder: RunRecorder,
                   progress: TaskProgress, kept: list | None = None, stop: Event | None = None) -> Iterator[dict]:
        """``kept``, when given, receives the run's results, so a caller in this process reads them without
        reopening the selection (`APP-ROLLING-WINDOWS`). ``stop``, once set, stops the run after its compile or
        during its compute (`APP-RUN-STOP`, `RUN-CLIENT-STOP`)."""
        overrides = req.overrides or {}
        unknown = set(overrides) - {"periodStart", "periodEnd"}
        if unknown:
            raise ValueError(f"unsupported calculation overrides: {sorted(unknown)}")
        period = (overrides.get("periodStart"), overrides.get("periodEnd"))
        yield {"stage": "compiling", "message": "Resolving and compiling the CQL"}
        compile_started = datetime.now(timezone.utc)
        resolvers = a.resolvers(capacity=a.settings.capacity)
        prepared = prepare_calculation(content=a.content, run=a.run, compiler=compiler,
            resolvers=resolvers, period=period, cql=req.cql,
            targets=tuple(req.defines) if req.defines is not None else None,
            location=req.location, files=a.files)
        recorder.compiled(prepared.library, prepared.version, compile_started, a.environment.name)
        if stop is not None and stop.is_set():
            raise RunStopped("the run was stopped before it computed anything")
        session = _session(instance, prepared.library, prepared.version, prepared.population, period, req.location)
        yield {"stage": "executing", "status": "running", "message": "Computing or reusing completed results"}
        since = cutoff(a, period, req)
        owner = current_principal(a.run)
        key = record_key(request_key(prepared, *prepared.targets, destination=resolvers.results.destination), since)
        record = None if req.recompute else records.for_run(owner, key)
        if record is not None:
            why = standing(record, a.run, owner=owner, destination=resolvers.results.destination)
            if why is None:
                yield from recorded_run(record, prepared, instance, a, resolvers, recorder, progress, kept)
                return
            log.warning("APP-RESULT-RECORD: %s, so the run looks its results up again", why)
            records.forget(record)
        steps: list[StepRecord] = []
        # RUN-CLIENT-DRAFT-RESULTS: an Explorer run reuses the user's own and the official results, and writes the
        # rest to the environment's draft schema, as the user.
        results = materialize(prepared, *prepared.targets, results=resolvers.results, run=a.run, session_id=session,
                              mode="recompute" if req.recompute else "skip_if_computed",
                              computed_since=since, on_plan=progress.planned, on_start=progress.started,
                              on_step=lambda step: (steps.append(step), recorder.step(step), progress.step(step)),
                              stop=stop)
        if kept is not None:
            kept.append(results)
        # SVC-RUN-STAGE — every definition is done, and the counts below are warehouse reads of their own.
        yield {"stage": "counting", "message": "Counting the results"}
        counted = selection_counts(results, execute=a.execute)
        records.put(Record(owner=owner, key=key, results=results, counted=counted, steps=tuple(steps)))
        yield {"stage": "done", "status": "completed", **completed(results, prepared, instance, a, counted)}

    def cutoff(a: Acting, period, req: RunRequest) -> datetime | None:
        """APP-CHANGE-LOG-CUTOFF — the run reuses no result computed before the latest change that names its period
        in the environment's change log, nor before a resumed refresh's own cutoff. A Refresh with no cutoff of its own
        recomputes everything, as before."""
        if req.recompute and req.computed_since is None:
            return None
        changed = latest_change(a.run, a.environment.change_log, period) if a.environment.change_log else None
        given = req.computed_since.astimezone(timezone.utc) if req.computed_since else None
        return max((t for t in (changed, given) if t is not None), default=None)

    def recorded_run(record: Record, prepared, instance, a, resolvers, recorder, progress,
                     kept: list | None) -> Iterator[dict]:
        """APP-RESULT-RECORD — a run that matches a standing record: every define is reused from it, logged and shown
        as reused, and its counts are the record's."""
        progress.planned(tuple(step.definition for step in record.steps))
        for step in record.steps:
            reused = replace(step, decision="reused", reason=RECORDED,
                             statement=None, started_at=None, ended_at=None, error=None)
            recorder.step(reused)
            progress.step(reused)
        results = record.results.over(resolvers.results, a.run)
        if kept is not None:
            kept.append(results)
        yield {"stage": "counting", "message": "Counting the results"}
        yield {"stage": "done", "status": "completed",
               **completed(results, prepared, instance, a, record.counted, reason=RECORDED)}

    def completed(results, prepared, instance, a, counted=None, reason: str | None = None) -> dict:
        """RUN-CLIENT-REQUEST-REOPEN — one payload for a finished run and a reopened selection. With ``reason``, every
        outcome is reused for it (`APP-RESULT-RECORD`)."""
        handle = _handle(instance, results.selection.selection_id)
        return {"identity": {"library": prepared.library, "version": prepared.version,
                             "environment": prepared.population, "draft": handle},
                "resultSet": selection_address(results),
                "results": counts(results, prepared.library, handle, a.execute, counted),
                "outcomes": [{"definition": o.definition, "decision": "reused" if reason else o.decision,
                              "reason": reason or o.reason,
                              "completedAt": o.result.completed_at.isoformat()} for o in results.outcomes]}

    def logged(recorder: RunRecorder, error: str | None) -> None:
        """APP-RUN-LOG, DEC-RUN-LOG-FAILURE — hand the run to the background log; never alter the run."""
        try:
            env.run_log(recorder.finish(error))
        except Exception:
            log.exception("APP-RUN-LOG: run %s was not logged", recorder.run_id)

    def guarded(req, a, instance, recorder: RunRecorder, emit: Callable[[dict], None], kept: list | None = None,
                stop: Event | None = None):
        """APP-RUN-LOG — the run is logged before its last frame, so a closed stream cannot lose the row, and a
        stopped run is logged with its stop as its error.

        RUN-PROGRESS-TASKS — ``emit`` receives the progress frames sent while the definitions run. ``kept`` and
        ``stop`` go to ``run_events``."""
        try:
            for event in run_events(req, a, instance, recorder, TaskProgress(emit), kept, stop):
                if event["stage"] == "done":
                    logged(recorder, None)
                    event = {**event, "runId": recorder.run_id}
                yield event
        except Exception as error:  # SQL/transport failures must also finish the stream with an error frame.
            log.exception("durable calculation failed")
            message = f"{type(error).__name__}: {error}"
            logged(recorder, message)
            yield {"stage": "error", "error": message, "runId": recorder.run_id}

    def acting_or_refusal(req: CalculationRequest):
        """APP-RUN-LOG — the recorder observes every statement of the run's own runner.

        RUN-CLIENT-SESSION-REUSE — that runner is the user's held session, taken here on the request thread
        (SEC-OBO), so the run's statements run warm after the user's first."""
        try:
            overrides = req.overrides or {}
            recorder = RunRecorder(context=env.run_context(req.warehouse_id), environment=req.environment,
                                   period=(overrides.get("periodStart"), overrides.get("periodEnd")),
                                   trigger=req.trigger, mode="recompute" if req.recompute else "skip_if_computed")
            return acting(req.warehouse_id, req.environment, recorder.observe), recorder, None
        except Exception as error:
            return None, None, JSONResponse(status_code=503, content={"ok": False, "error": str(error)})

    def streamed(req, a, instance, recorder: RunRecorder) -> Iterator[dict]:
        """RUN-PROGRESS-TASKS — the run goes on a worker thread, so its progress frames leave while it runs.

        One queue carries every frame in the order the run produced it. The worker carries the request's
        context and runs to the end even if the stream closes, so the run is still logged (APP-RUN-LOG). A run
        sent with a ``stop_key`` can be stopped by it until it ends (`APP-RUN-STOP`)."""
        frames: SimpleQueue = SimpleQueue()
        stop = Event()
        if req.stop_key:
            with stops_lock:
                stops[req.stop_key] = stop

        def work() -> None:
            try:
                for event in guarded(req, a, instance, recorder, frames.put, stop=stop):
                    frames.put(event)
            finally:
                if req.stop_key:
                    with stops_lock:
                        stops.pop(req.stop_key, None)
                frames.put(None)

        Thread(target=copy_context().run, args=(work,), daemon=True, name="explorer-run").start()
        while (event := frames.get()) is not None:
            yield event

    def sweep_events(req: SweepRequest, a: Acting, instance: str, recorders: list) -> Iterator[dict]:
        """APP-ROLLING-WINDOWS — one run per window, oldest first, each through ``guarded`` like any run, so each is
        logged (`APP-RUN-LOG`). A window that fails says so and the sweep goes on to the next. A window that
        completes carries its address and its score, read from the results its run returned, without a reopen."""
        overrides = req.overrides or {}
        start, end = overrides.get("periodStart"), overrides.get("periodEnd")
        if not (start and end):
            raise ValueError("a sweep steps back from a measurement period, and the request names none")
        windows = rolling_windows(start, end, req.windows, req.step)
        yield {"stage": "planned", "windows": [{"periodStart": s, "periodEnd": e} for s, e in windows]}
        for index, (s, e) in enumerate(windows):
            window = req.model_copy(update={"overrides": {"periodStart": s, "periodEnd": e}})
            recorder = RunRecorder(context=recorders[0], environment=req.environment, period=(s, e),
                                   trigger=req.trigger, mode="recompute" if req.recompute else "skip_if_computed")
            recorders[1] = recorder
            last: dict = {}
            kept: list = []
            for event in guarded(window, a, instance, recorder, lambda frame: None, kept):
                if event["stage"] not in ("done", "error"):
                    yield {**event, "window": index}
                last = event
            frame = {"stage": "window", "window": index, "periodStart": s, "periodEnd": e}
            if last.get("stage") != "done":
                yield {**frame, "error": last.get("error", "the window did not complete")}
                continue
            score = None
            if req.scoring:
                try:
                    name, version, handle = (last["identity"][k] for k in ("library", "version", "draft"))
                    (results,) = kept
                    opts = selection_options(a, name, version, handle, (s, e), results,
                                             SelectionClosure(results, root=name, draft=handle))
                    score = selection_score(**opts, scoring=req.scoring, declared=declared_of(opts, name)).to_dict()
                except _REFUSED as error:
                    score = {"error": str(error)}
            yield {**frame, "draft": last["identity"]["draft"], "resultSet": last["resultSet"], "score": score}
        yield {"stage": "done", "status": "completed"}

    @router.post("/api/explorer/sweep-stream")
    def sweep_stream(req: SweepRequest, x_explorer_instance: str | None = Header(default=None)):
        """APP-ROLLING-WINDOWS — the windows' runs, streamed as each completes. The user's session and the run
        context are taken here, on the request thread (`SEC-OBO`); each window's recorder observes it in turn."""
        try:
            recorders: list = [env.run_context(req.warehouse_id), None]
            a = acting(req.warehouse_id, req.environment,
                       lambda statement: recorders[1].observe(statement) if recorders[1] else None)
        except Exception as error:
            return JSONResponse(status_code=503, content={"ok": False, "error": str(error)})
        instance = req.session_id or x_explorer_instance or ""
        frames: SimpleQueue = SimpleQueue()

        def work() -> None:
            try:
                for event in sweep_events(req, a, instance, recorders):
                    frames.put(event)
            except Exception as error:
                log.exception("sweep failed")
                frames.put({"stage": "error", "error": f"{type(error).__name__}: {error}"})
            finally:
                frames.put(None)

        Thread(target=copy_context().run, args=(work,), daemon=True, name="explorer-sweep").start()

        def events() -> Iterator[str]:
            while (event := frames.get()) is not None:
                yield f"data: {json.dumps(event)}\n\n"
        return StreamingResponse(events(), media_type="text/event-stream",
                                 headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})

    @router.post("/api/explorer/run-stream")
    def run_measure_stream(req: CalculationRequest, x_explorer_instance: str | None = Header(default=None)):
        a, recorder, refusal = acting_or_refusal(req)
        if refusal is not None:
            return refusal
        events = streamed(req, a, req.session_id or x_explorer_instance or "", recorder)
        return StreamingResponse((f"data: {json.dumps(event)}\n\n" for event in events),
                                 media_type="text/event-stream",
                                 headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})

    @router.post("/api/explorer/run-stop")
    def stop_run(req: StopRequest):
        """APP-RUN-STOP — stop the streaming run sent with ``stop_key``: its running statements are cancelled within
        about 5 s, and every result it finished stays kept. ``stopped`` is false when no such run is streaming,
        which is the case once it has ended."""
        with stops_lock:
            stop = stops.get(req.stop_key)
        if stop is not None:
            stop.set()
        return {"stopped": stop is not None}

    @router.post("/api/explorer/run")
    def run_measure(req: CalculationRequest, x_explorer_instance: str | None = Header(default=None)):
        a, recorder, refusal = acting_or_refusal(req)
        if refusal is not None:
            return refusal
        last = list(guarded(req, a, req.session_id or x_explorer_instance or "", recorder, lambda frame: None))[-1]
        if last.get("stage") != "done":
            return JSONResponse(status_code=400, content={"ok": False, "error": last["error"]})
        return {"ok": True, "identity": last["identity"], "draft": last["identity"]["draft"],
                "results": last["results"], "outcomes": last["outcomes"], "resultSet": last["resultSet"]}

    def evaluation(a, name, version, handle, period, address):
        results = recorded(a, address) or reopened(a, address)
        request = results.request
        if not request or list(period) != request["period"]:
            raise SelectionMismatch("complete selection does not match the requested measurement period")
        closure = SelectionClosure(results, root=name, draft=handle)
        if closure.environment != a.environment.name or closure.libraries[name].scope.version != version:
            raise SelectionMismatch("complete selection does not match the requested library and environment")
        return results, closure

    def reopened(a, address):
        """RUN-CLIENT-REQUEST-REOPEN — the selection ``address`` names, reopened as the user. A page's figure reads of
        one selection arrive together, so a read that arrives while the same user's reopen of it on the same warehouse
        and environment runs waits for that reopen, or its error, instead of recompiling and finding the results
        again."""
        key = (a.context.user, a.context.warehouse_id, a.environment.name, json.dumps(address, sort_keys=True))
        return reopening.run(key, lambda: open_selection(address, run=a.run, resolvers=a.resolvers(),
                                                         content=a.content, compiler=compiler, files=a.files))

    def recorded(a, address):
        """APP-RESULT-RECORD — the user's standing record of the selection ``address`` names, read through this
        request's session, or None. A record whose tables no longer stand is dropped and the selection reopened."""
        if not isinstance(address, dict) or not records.has_selection(address.get("selection_id")):
            return None
        owner = current_principal(a.run)
        record = records.for_selection(owner, address.get("selection_id") or "")
        if record is None or record.results.selection.request_hash != address.get("request_hash"):
            return None
        resolver = a.resolvers().results
        if tuple(address.get("destination") or ()) != tuple(resolver.destination):
            return None
        why = standing(record, a.run, owner=owner, destination=resolver.destination)
        if why is not None:
            log.warning("APP-RESULT-RECORD: %s, so the selection is reopened", why)
            records.forget(record)
            return None
        return record.results.over(resolver, a.run)

    def options(a, name, version, handle, period, address):
        return selection_options(a, name, version, handle, period, *evaluation(a, name, version, handle, period,
                                                                                address))

    def selection_options(a, name, version, handle, period, results, closure):
        """The derivations' arguments over one complete selection: reopened, or just returned by its run."""
        return dict(library=name, version=version, data_source_id=a.environment.name,
                    period_start=period[0], period_end=period[1], eval_id=results.selection.selection_id,
                    draft=handle, closure=closure, results_catalog=results.selection.destination[0],
                    execute=a.execute)

    def refused(error):
        """A refusal for this request. RUN-CLIENT-REQUEST-REOPEN — a read of a complete selection that finds a result
        unavailable means the selection no longer stands: a refresh replaced its results, or is replacing them now.
        That refusal is ``stale``, so the page reopens the calculation for its current selection instead of showing
        no figures."""
        stale = isinstance(error, ResultsUnavailable) and not isinstance(error, SelectionMismatch)
        return JSONResponse(status_code=409, content={"error": str(error), **({"stale": True} if stale else {})})

    def failed(error):
        # A transport/SQL failure (for example, no CAN_USE on the chosen warehouse) is shown, never retried
        # on another warehouse.
        log.exception("Explorer result read failed")
        return JSONResponse(status_code=502, content={"error": f"{type(error).__name__}: {error}"})

    @router.get("/api/explorer/warehouses")
    def list_warehouses():
        """APP-COMPUTE-TARGET — the SQL warehouses the signed-in user can see, and the deployment default."""
        try:
            return env.warehouses()
        except Exception as error:
            return failed(error)

    @router.post("/api/explorer/reopen")
    def reopen(req: ReopenRequest, x_explorer_instance: str | None = Header(default=None)):
        """RUN-CLIENT-REQUEST-REOPEN — the caller's own results for exactly this calculation, read-only.

        Never computes. It reads the caller's own results in the environment's draft schema, then the official
        ones in its ``results`` (`RUN-CLIENT-RESULT-OWNERSHIP`); never another user's. A miss is an answer
        (``found: false``), not an error.
        """
        try:
            a = reading(req.warehouse_id, req.environment)
            period = (req.period_start, req.period_end)
            resolvers = a.resolvers()
            prepared = prepare_calculation(content=a.content, run=a.run, compiler=compiler,
                resolvers=resolvers, period=period, cql=req.cql,
                location=req.location, files=a.files)
            instance = x_explorer_instance or ""
            session = _session(instance, prepared.library, prepared.version, prepared.population, period,
                               req.location)
            results = open_result_set(prepared, *prepared.targets, results=resolvers.results, run=a.run,
                                      session_id=session)
            return {"found": True, **completed(results, prepared, instance, a)}
        except ResultsUnavailable as error:
            return {"found": False, "reason": str(error)}
        except _REFUSED as error:
            return refused(error)
        except Exception as error:
            return failed(error)

    @router.post("/api/explorer/results")
    def get_results(req: ResultReadRequest) -> Any:
        if not (req.library and req.version):
            return JSONResponse(status_code=400, content={"error": "library and version are required"})
        try:
            a = reading(req.warehouse_id, req.environment)
            results, _ = evaluation(a, req.library, req.version, req.draft,
                                    (req.period_start, req.period_end), req.result_set)
            return counts(results, req.library, req.draft, a.execute)
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/defines/{define}/profile")
    def define_profile(name: str, version: str, define: str, req: ResultReadRequest):
        try:
            a = reading(req.warehouse_id, req.environment)
            opts = options(a, name, version, req.draft, (req.period_start, req.period_end), req.result_set)
            return build_define_profile(**opts, define=define, define_library=req.define_library or name,
                                         patient_relation=a.patient).to_dict()
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/metrics")
    def measure_metrics(name: str, version: str, req: MetricsBody):
        try:
            a = reading(req.warehouse_id, req.environment)
            opts = options(a, name, version, req.draft, (req.period_start, req.period_end), req.result_set)
            metrics = build_measure_metrics(**opts, defines=[(d.library, d.name, d.resultType) for d in req.defines],
                                            cohorts={(d.library, d.name): _cohort(d.cohort) for d in req.defines},
                                            patient_relation=a.patient).to_dict()
            # RUN-CLIENT-MEASURE-SCORE — the score is the client's, over the root library's populations.
            declared = list(opts["closure"].libraries[name].relations) if name in opts["closure"].libraries else []
            score = selection_score(**opts, scoring=req.scoring, declared=declared) if req.scoring else None
            return {**metrics, "score": score.to_dict() if score else None}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/flow")
    def cohort_flow(name: str, version: str, req: FlowBody):
        try:
            a = reading(req.warehouse_id, req.environment)
            opts = options(a, name, version, req.draft, (req.period_start, req.period_end), req.result_set)
            return build_cohort_flow(**opts, gates=[gate_of(g) for g in req.gates], patient_relation=a.patient).to_dict()
        except _REFUSED as error:
            return refused(error)

    def gate_of(g) -> GateRequest:
        return GateRequest(stage=g.stage, stage_library=g.stage_library, base=g.base, base_library=g.base_library,
                           polarity=g.polarity, criteria=[(c.library, c.name) for c in g.criteria])

    def declared_of(opts, name: str) -> list[str]:
        """RUN-CLIENT-MEASURE-SCORE — the defines the root library declares, which name its populations."""
        libraries = opts["closure"].libraries
        return list(libraries[name].relations) if name in libraries else []

    def scoped(name: str, version: str, req):
        a = reading(req.warehouse_id, req.environment)
        return a, options(a, name, version, req.draft, (req.period_start, req.period_end), req.result_set)

    @router.post("/api/explorer/libraries/{name}/{version}/strata")
    def measure_strata(name: str, version: str, req: StrataRequest):
        """APP-RATE-BY-STRATUM — the measure's score in each bin of each subject cut."""
        try:
            a, opts = scoped(name, version, req)
            cuts = selection_strata(**opts, scoring=req.scoring, declared=declared_of(opts, name),
                                    patient_relation=a.patient)
            return {"cuts": [c.to_dict() for c in cuts]}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/strata/combinations")
    def measure_stratum_combinations(name: str, version: str, req: StratumCombinationsRequest):
        """APP-FAILURE-COMBINATIONS-BY-STRATUM — one gate's failure sets within each bin of each subject cut."""
        try:
            a, opts = scoped(name, version, req)
            cuts = combinations_by_stratum(**opts, gate=gate_of(req.gate), patient_relation=a.patient)
            return {"cuts": [c.to_dict() for c in cuts]}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/at-risk")
    def measure_at_risk(name: str, version: str, req: RateAtRiskRequest):
        """APP-RATE-AT-RISK — the not-met patients whose every failed criterion reads a thin month."""
        try:
            _, opts = scoped(name, version, req)
            return rate_at_risk(**opts, scoring=req.scoring, declared=declared_of(opts, name),
                                criteria=[(c.library, c.name) for c in req.criteria], polarity=req.polarity,
                                risky=req.risky).to_dict()
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/compare")
    def measure_compare(name: str, version: str, req: CompareRequest):
        """APP-COMPARE-DEFINES — who meets one define only, both, and the other only."""
        try:
            _, opts = scoped(name, version, req)
            return compare_defines(**opts, a=(req.a.library, req.a.name), b=(req.b.library, req.b.name),
                                   within=(req.within.library, req.within.name) if req.within else None).to_dict()
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/members")
    def measure_members(name: str, version: str, req: MembersRequest):
        """APP-MEMBER-LIST — one page of the Initial Population, as the user, under their grants."""
        try:
            _, opts = scoped(name, version, req)
            return member_list(**opts, scoring=req.scoring, declared=declared_of(opts, name),
                               criteria=[(c.library, c.name) for c in req.criteria], landing=req.landing,
                               search=req.search, limit=req.limit, offset=req.offset).to_dict()
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/members/detail")
    def measure_member_detail(name: str, version: str, req: MemberDetailRequest):
        """APP-MEMBER-DETAIL — one patient's result at each define, as the user, under their grants."""
        try:
            _, opts = scoped(name, version, req)
            values = member_detail(**opts, subject=req.subject, defines=[(d.library, d.name) for d in req.defines])
            return {"subject": req.subject, "values": [v.to_dict() for v in values]}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/movement")
    def measure_movement(name: str, version: str, req: MovementRequest):
        """APP-RATE-MOVEMENT — how many patients moved between each pair of landings from one window to a later one."""
        try:
            a = reading(req.warehouse_id, req.environment)
            sides = [options(a, name, version, w.draft, (w.period_start, w.period_end), w.result_set)
                     for w in (req.earlier, req.later)]
            moved = movement(earlier=sides[0], later=sides[1], scoring=req.scoring, library=name,
                             declared=declared_of(sides[1], name), execute=a.execute)
            return {"transitions": [t.to_dict() for t in moved]}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/members/windows")
    def measure_member_windows(name: str, version: str, req: MemberWindowsRequest):
        """APP-PATIENT-WINDOWS — one patient's landing in each swept window, as the user."""
        try:
            a = reading(req.warehouse_id, req.environment)
            sides = [options(a, name, version, w.draft, (w.period_start, w.period_end), w.result_set)
                     for w in req.windows]
            if not sides:
                raise ValueError("a patient's landings read at least one window")
            got = window_landings(windows=sides, subject=req.subject, scoring=req.scoring, library=name,
                                  declared=declared_of(sides[-1], name), execute=a.execute)
            return {"subject": req.subject, "landings": got}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/members/timeline")
    def measure_member_timeline(name: str, version: str, req: MemberTimelineRequest):
        """APP-PATIENT-TIMELINE — one patient's records of each type the measure reads, as the user."""
        try:
            a, opts = scoped(name, version, req)
            types = member_timeline(
                **opts, subject=req.subject, defines=[(d.library, d.name) for d in req.defines],
                reads=[RecordRead(type=r.type, dates=tuple(DateRead(path=d.path, types=tuple(d.types)) for d in r.dates),
                                  code_path=r.code_path,
                                  value_sets=tuple(ValueSetRead(type=r.type, path=r.code_path or "", name=v.name,
                                                                id=v.id, version=v.version) for v in r.value_sets))
                       for r in req.reads],
                data={n: quoted(*address) for n, address in a.environment.data},
                valueset_table=quoted(*a.environment.knowledge_table("valueset")))
            return {"subject": req.subject, "types": [t.to_dict() for t in types]}
        except KeyError as error:
            return refused(EnvironmentLookupError(f"the environment has no knowledge table {error}"))
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/libraries/{name}/{version}/members/standing")
    def measure_member_standing(name: str, version: str, req: MemberStandingRequest):
        """APP-PATIENT-STANDING — where one patient's values sit among the Initial Population's, as the user."""
        try:
            _, opts = scoped(name, version, req)
            got = member_standing(**opts, subject=req.subject,
                                  defines=[StandingRequest(d.library, d.name, d.kind) for d in req.defines])
            return {"subject": req.subject, "standings": [s.to_dict() for s in got]}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/fitness")
    def fitness(req: FitnessRequest):
        """APP-DATA-FITNESS — the environment's data for each type the measure reads, as the user."""
        try:
            a = reading(req.warehouse_id, req.environment)
            types, history = data_fitness(
                reads=[TypeRead(type=r.type, elements=tuple(r.elements),
                                dates=tuple(DateRead(path=d.path, types=tuple(d.types)) for d in r.dates))
                       for r in req.reads],
                data={n: quoted(*address) for n, address in a.environment.data}, period_end=req.period_end,
                months=req.months, reaches=req.reaches, execute=a.execute)
            return {"types": [t.to_dict() for t in types], **({"history": history.to_dict()} if history else {})}
        except _REFUSED as error:
            return refused(error)

    @router.post("/api/explorer/valueset-hits")
    def valueset_hits(req: ValueSetHitsRequest):
        """APP-VALUESET-HITS — the codes the environment's data carries for each value set a measure reads."""
        try:
            a = reading(req.warehouse_id, req.environment)
            data = {name: quoted(*address) for name, address in a.environment.data}
            elements = value_set_hits(
                reads=[ValueSetRead(type=r.type, path=r.path, name=r.name, id=r.id, version=r.version)
                       for r in req.reads],
                data=data, valueset_table=quoted(*a.environment.knowledge_table("valueset")), execute=a.execute)
            return {"elements": [e.to_dict() for e in elements]}
        except KeyError as error:
            return refused(EnvironmentLookupError(f"the environment has no knowledge table {error}"))
        except _REFUSED as error:
            return refused(error)

    return router
