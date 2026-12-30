"""RUN-CLIENT-REQUEST-REOPEN — real durable runtime, synthetic compiler and warehouse boundaries."""
from __future__ import annotations

import hashlib
import json
import re
from datetime import datetime, timezone
from threading import Lock
from types import SimpleNamespace
from unittest import mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks.resolvers import environment
from cql_databricks.resolvers.environment_rows import environment_rows
from cql_databricks.compiler.providers import DatasetRecipe, DurableIdentity, PipelinePlan
from cql_databricks.data_bindings import ExecutedStatement
from cql_databricks.result import durable
from cql_databricks.result.calculation import PreparedCalculation
from cql_databricks.result import selection_reading
from cql_databricks_explorer.specification.routes import runs
from cql_databricks_explorer.specification.run_log import RunContext

BODY = {"cql": "library Synthetic version '1'\ndefine Output: 1", "trigger": "automatic",
        "environment": "synthetic", "session_id": "tab",
        "overrides": {"periodStart": "2026-01-01", "periodEnd": "2026-12-31"}}
SCOPE = {"environment": "synthetic", "library": "Synthetic", "version": "1",
         "periodStart": "2026-01-01", "periodEnd": "2026-12-31"}


#: CLIENT-ENVIRONMENT — the environments the caller can see: the default one, and another.
ENVIRONMENT_TAGS = (environment_rows("synthetic", "synthetic_env", default=True)
                    + environment_rows("other", "other_env"))


@pytest.fixture
def setup(monkeypatch):
    """RUN-CLIENT-CATALOG-CHECKPOINTS — only compiler and warehouse I/O are synthesized."""
    # CLIENT-ENVIRONMENT — the client checks governance once per process. Each test starts unchecked, so each one
    # sends the check, alone or in a full run.
    monkeypatch.setattr(environment, "_governance_checked", False)
    monkeypatch.setattr(environment, "_ungoverned", ())
    state = SimpleNamespace(files=object(), tables={}, writes=[], sql=[], sessions={}, failed=False, denied=False,
                            results=None,
                            provisioned=False, warehouses=[], unusable=set(), logged=[], log_fails=False,
                            changed=None)
    #: KNOWLEDGE-LAKE-DIRECT — the user's content of an environment, as the App's held store gives it.
    state.content = lambda environment, environments: environments.content(environment)
    owner = "synthetic-user"
    lock = Lock()

    def prepare(**kwargs):
        state.preparation = kwargs
        compiled = PipelinePlan([DatasetRecipe(
            name="output", target="Output", library="Synthetic", library_version="1", define="Output",
            query="SELECT 'synthetic' AS __subject_id, true AS __val", reads=[], statements=[],
            # A different CQL text compiles to a different fingerprint, as with the real compiler.
            durable=DurableIdentity(format="cql-result-identity-v1",
                                    fingerprint=hashlib.sha256(kwargs.get("cql", "").encode()).hexdigest(),
                                    reusable=True, parameters={}))], "synthetic-compiler")
        request = {key: kwargs[key] for key in ("cql", "library", "version", "period") if key in kwargs}
        request["environment"] = kwargs["resolvers"].environment
        request["period"] = list(request["period"])
        request["targets"] = ["Synthetic.Output"]
        return PreparedCalculation("Synthetic", "1", kwargs["resolvers"].environment, ("Synthetic.Output",),
                                   compiled, request)

    def run(sql, params=None):
        with lock:
            state.sql.append(sql)
            parts = re.findall(r"`([^`]+)`", sql)
            if "system.information_schema.catalog_tags" in sql:
                return ENVIRONMENT_TAGS
            if "system.tags.governed_tags" in sql:
                # DEPLOY-ENVIRONMENT-TAG-POLICIES — as the system table answers once a deploy governs both tags.
                return [{"tag_key": tag} for tag in environment.GOVERNED_TAGS]
            if sql == "SELECT current_user() AS principal":
                return [{"principal": owner}]
            if sql.startswith("SHOW TABLES"):
                return [dict(tableName=t[2], isTemporary=False) for t in state.tables if t[:2] == tuple(parts)]
            if sql.startswith(("SELECT 'own' AS layer", "SELECT 'official' AS layer")):
                # CLIENT-RESULT-RESOLVER: one layer's lookup, the caller's own tables in draft_results or any in
                # results.
                rows = []
                for branch in sql.split(" UNION ALL "):
                    layer, index = re.search(r":(own|official)_(\d+)", branch).groups()
                    schemas = json.loads(params[f"{layer}_{index}"])
                    for t, tags in state.tables.items():
                        if t[1] not in schemas:
                            continue
                        if layer == "own" and t[2] not in json.loads(params["names"]):
                            continue
                        if layer == "official" and t[2][-25:-9] not in json.loads(params["prefixes"]):
                            continue
                        rows += [dict(layer=layer, catalog_name=t[0], schema_name=t[1], table_name=t[2],
                                      table_owner=owner, tag_name=k, tag_value=v)
                                 for k, v in (tags.items() or [(None, None)])]
                return rows
            if sql.startswith("SELECT CAST(unix_micros(max(changed_at))"):
                # APP-CHANGE-LOG-CUTOFF — the latest change naming the period, in microseconds, or none.
                return [{"changed": state.changed}]
            if sql.startswith("SELECT t.table_catalog AS catalog_name"):
                # APP-RESULT-RECORD — a record's tables, their owner and their completion tags.
                return [dict(catalog_name=t[0], schema_name=t[1], table_name=t[2], table_owner=owner, tag_name=k,
                             tag_value=v)
                        for t, tags in state.tables.items()
                        if t[0] == parts[0] and t[1] == params["schema"] and t[2] in json.loads(params["names"])
                        for k, v in (tags.items() or [(None, None)])]
            if sql.startswith("SELECT table_name, column_name"):
                return [dict(table_name=t[2], column_name=k, full_data_type=v)
                        for t in state.tables if t[0] == parts[0] and t[1] == params["schema"]
                        and t[2] in json.loads(params["tables"])
                        for k, v in [("__subject_id", "string"), ("__val", "boolean")]]
            if sql.startswith("CREATE OR REPLACE"):
                state.writes.append(sql)
                if state.failed:
                    raise RuntimeError("synthetic output failed")
                state.tables.setdefault(tuple(parts[:3]), {})
                return []
            if sql.startswith("ALTER TABLE"):
                state.tables[tuple(parts[:3])].update(dict(re.findall(r"'([^']+)' = '([^']+)'", sql)))
                return []
            pytest.fail(sql)

    def reader(sql):
        state.sql.append(sql)
        assert "information_schema" not in sql and "VERSION AS OF" not in sql
        return [(label, 0, None, 0) for label in re.findall(r"'([^']+)' AS d", sql)]

    def compute(*args, **kwargs):
        state.compute_options = kwargs
        state.results = durable.materialize(*args, **kwargs)
        return state.results

    class Runner:
        """A runner over the held session, with its ``Execute`` (``rows``)."""

        def __init__(self, session, send):
            self.session, self.send = session, send

        def __call__(self, sql, params=None):
            assert not self.session.closed, "statement after the session closed"
            return self.send(sql, params)

        def rows(self, sql):
            return reader(sql)

        @property
        def execute(self):
            """As ``SessionRunner.execute``: one statement's rows, or several statements' together."""
            return Execute(self)

    class Execute:
        def __init__(self, runner):
            self.runner = runner

        def __call__(self, sql):
            return self.runner.rows(sql)

        def together(self, statements):
            return [self.runner.rows(sql) for sql in statements]

    class Session:
        """RUN-CLIENT-SESSION-REUSE — as the user's held warehouse session: one per warehouse, never closed by a route."""

        def __init__(self, warehouse):
            self.warehouse, self.closed, self.runs, self.reads = warehouse, False, 0, 0

        def observed(self, observer):
            self.runs += 1
            if self.warehouse in state.unusable:
                def refuse(sql, params=None):
                    raise RuntimeError(f"PERMISSION_DENIED: no CAN_USE on warehouse {self.warehouse}")
                return Runner(self, refuse)
            if observer is None:
                return Runner(self, run)

            def observed(sql, params=None):
                # APP-RUN-LOG — as WarehouseSession does: every statement is observed, failed ones included.
                started = datetime.now(timezone.utc)
                try:
                    return run(sql, params)
                finally:
                    observer(ExecutedStatement(statement=sql, statement_id=f"stmt-{len(state.sql)}",
                                               state="SUCCEEDED", started_at=started,
                                               ended_at=datetime.now(timezone.utc)))
            return Runner(self, observed)

        @property
        def background(self):
            """RUN-CLIENT-SESSION-REUSE — the session's side connections, which a read runs on."""
            self.reads += 1
            if self.warehouse in state.unusable:
                def refuse(sql, params=None):
                    raise RuntimeError(f"PERMISSION_DENIED: no CAN_USE on warehouse {self.warehouse}")
                return Runner(self, refuse)
            return Runner(self, run)

        def close(self):
            self.closed = True

    def user_session(warehouse=None):
        if state.denied:
            raise PermissionError("SEC-OBO: signed-in caller required")
        state.warehouses.append(warehouse)
        return state.sessions.setdefault(warehouse, Session(warehouse))

    def run_log(entry):
        if state.log_fails:
            raise RuntimeError("synthetic run log failure")
        state.logged.append(entry)

    monkeypatch.setattr(runs, "prepare_calculation", prepare)
    monkeypatch.setattr(selection_reading, "prepare_calculation", prepare)
    monkeypatch.setattr(runs, "materialize", compute)
    state.listing = {"default": "wh-default", "warehouses": [{"id": "wh-default", "name": "Shared", "state": "RUNNING"}]}
    env = runs.CalculationEnv(user_session=user_session,
        settings=lambda: runs.CalculationSettings(),
        warehouses=lambda: state.listing, files=lambda: state.files,
        run_context=lambda warehouse: RunContext(user="synthetic-user", warehouse_id=warehouse or "wh-default",
                                                 app_version="synthetic-build"),
        run_log=run_log, content=lambda environment, environments: state.content(environment, environments))
    app = FastAPI()
    app.include_router(runs.router(compiler=SimpleNamespace(resource_types=lambda: ["Patient"]), env=env))
    state.run, state.prepare, state.env = run, prepare, env
    return TestClient(app), state


def result_request(result):
    return {**SCOPE, "draft": result["draft"], "resultSet": result["resultSet"]}


def test_stream_executes_as_caller_and_reports_completed_empty_result(setup):
    """RUN-CLIENT-CATALOG-CHECKPOINTS — checkpoint tags, not row counts, certify completed empty output."""
    client, state = setup
    response = client.post("/api/explorer/run-stream", json=BODY)
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    # SVC-RUN-STAGE — "counting" names the result counts read after the last definition finishes.
    assert [event["stage"] for event in events] == ["compiling", "executing", "executing", "executing", "executing",
                                                    "counting", "done"]
    done = events[-1]
    assert done["identity"]["draft"].startswith("durable.")
    assert done["resultSet"]["calculation"]["cql"] == BODY["cql"]
    assert "outcomes" not in done["resultSet"]
    assert done["results"]["defines"][0]["subjects"] == 0
    assert done["outcomes"][0]["decision"] == "computed"
    assert len(state.writes) == 1
    assert not any("DESCRIBE" in sql or "VERSION AS OF" in sql for sql in state.sql)


@pytest.mark.parametrize("route", ["/api/explorer/run-stream", "/api/explorer/run"])
@pytest.mark.parametrize("fails", [False, True])
def test_runs_and_reads_share_the_users_held_session_and_never_close_it(setup, route, fails):
    """RUN-CLIENT-SESSION-REUSE — every run and result read uses the user's one held session, however a run
    ends, so the runtime functions' sandbox starts once per user, not once per run. A run uses its main
    connection, and a read its side connections, so a page's reads never wait on a run or on each other."""
    client, state = setup
    state.failed = fails
    client.post(route, json=BODY, headers=TAB)
    client.post(route, json=BODY, headers=TAB)
    client.post("/api/explorer/reopen", json=REOPEN, headers=TAB)
    [session] = state.sessions.values()
    assert (session.runs, session.reads) == (2, 1) and not session.closed
    assert state.writes


def test_stream_reports_each_definition_as_it_finishes(setup):
    """RUN-PROGRESS-TASKS — the plan, then a frame when each definition starts and when it finishes, each carrying
    every definition's state (RUN-CLIENT-PARALLEL-DEFINES: a started one is running until it finishes)."""
    client, _ = setup
    response = client.post("/api/explorer/run-stream", json=BODY)
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    progress = [event["tasks"] for event in events if "tasks" in event]
    assert progress == [[{"taskKey": "output", "status": "pending"}],
                        [{"taskKey": "output", "status": "running"}],
                        [{"taskKey": "output", "status": "completed"}]]


def test_a_run_sent_with_a_stop_key_stops_when_its_page_stops_it_and_is_logged(setup, monkeypatch):
    """APP-RUN-STOP, RUN-CLIENT-STOP — the stop route stops the streaming run its key names: the compute raises
    RunStopped, the stream ends with it, and the run is logged with it. Once the run has ended, the key stops
    nothing."""
    client, state = setup
    stopped = []

    def compute(*args, **kwargs):
        stopped.append(client.post("/api/explorer/run-stop", json={"stop_key": "page-run-1"}).json())
        assert kwargs["stop"].is_set()
        return durable.materialize(*args, **kwargs)
    monkeypatch.setattr(runs, "materialize", compute)
    response = client.post("/api/explorer/run-stream", json={**BODY, "stop_key": "page-run-1"})
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert stopped == [{"stopped": True}]
    assert events[-1]["stage"] == "error" and events[-1]["error"].startswith("RunStopped:")
    [entry] = state.logged
    assert entry.run["status"] == "failed" and entry.run["error"].startswith("RunStopped:")
    assert client.post("/api/explorer/run-stop", json={"stop_key": "page-run-1"}).json() == {"stopped": False}


def test_a_failed_step_is_streamed_as_failed_before_the_error(setup):
    """RUN-PROGRESS-TASKS — a failed definition is terminal, so the gauge can reach the end of a stopped run."""
    client, state = setup
    state.failed = True
    response = client.post("/api/explorer/run-stream", json={**BODY, "recompute": True})
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert events[-2]["tasks"] == [{"taskKey": "output", "status": "failed"}]
    assert events[-1]["stage"] == "error" and "synthetic output failed" in events[-1]["error"]
    assert len(state.logged) == 1


def test_recompute_and_cutoff_reach_runtime_and_same_retry_reuses(setup):
    """RUN-CLIENT-REFRESH-RESUME — identical explicit cutoff does not rewrite completed work."""
    client, state = setup
    request = {**BODY, "recompute": True, "computed_since": "2026-01-01T00:00:00Z"}
    first = client.post("/api/explorer/run", json=request)
    second = client.post("/api/explorer/run", json=request)
    assert first.status_code == second.status_code == 200
    assert second.json()["outcomes"][0]["decision"] == "reused"
    assert len(state.writes) == 1


def test_failed_refresh_makes_current_selection_unavailable(setup):
    """RUN-CLIENT-CATALOG-CHECKPOINTS — no historical-version promise during a partial refresh."""
    client, state = setup
    first = client.post("/api/explorer/run", json=BODY).json()
    state.failed = True
    failure = client.post("/api/explorer/run", json={**BODY, "recompute": True})
    assert failure.status_code == 400 and "synthetic output failed" in failure.json()["error"]
    unavailable = client.post("/api/explorer/results", json=result_request(first))
    assert unavailable.status_code == 409 and unavailable.json()["stale"] is True


def test_refresh_refuses_the_old_selection_and_reopens_the_new_one(setup):
    """RUN-CLIENT-REQUEST-REOPEN — old selection digest cannot relabel a newer result."""
    client, _ = setup
    first = client.post("/api/explorer/run", json=BODY).json()
    second = client.post("/api/explorer/run", json={**BODY, "recompute": True}).json()
    old = client.post("/api/explorer/results", json=result_request(first))
    # The page reopens the calculation when the selection it holds is stale, instead of showing no figures.
    assert old.status_code == 409 and old.json()["stale"] is True
    assert client.post("/api/explorer/results", json=result_request(second)).status_code == 200


@pytest.mark.parametrize("scope", [{"library": "Other"}, {"version": "2"},
                                  {"environment": "other"}, {"periodStart": "2025-01-01"}])
def test_request_cannot_relabel_a_different_scope(setup, scope):
    """RUN-CLIENT-RESULT-SETS — displayed period, data source and library must match the selected request."""
    client, _ = setup
    first = client.post("/api/explorer/run", json=BODY).json()
    refused = client.post("/api/explorer/results", json=result_request(first) | scope)
    # A request for another scope is an error in the request, which reopening cannot mend.
    assert refused.status_code == 409 and "stale" not in refused.json()


@pytest.mark.parametrize("address", [{}, {"session_id": "old"}, {"destination": ["x", "y"]}])
def test_legacy_addresses_fail_without_storage_reads(setup, address):
    """RUN-CLIENT-MIGRATION — no SDP/session-index fallback."""
    client, state = setup
    refused = client.post("/api/explorer/results", json={**SCOPE, "resultSet": address})
    assert refused.status_code == 409 and "stale" not in refused.json()
    # Only the environment is looked up, with its governance check (CLIENT-ENVIRONMENT-RESOLVER); no result storage is
    # read.
    assert all("system.information_schema.catalog_tags" in sql or "system.tags.governed_tags" in sql
               for sql in state.sql)


def test_no_caller_is_refused_before_streaming(setup):
    """SEC-OBO — missing user identity never selects service credentials."""
    client, state = setup
    state.denied = True
    assert client.post("/api/explorer/run-stream", json=BODY).status_code == 503
    assert not state.writes


@pytest.mark.parametrize("unsupported", [{"mode": "changed"}, {"limit": 5},
                                         {"data_as_of": "2026-01-01"}, {"binding_revision": "old"}])
def test_unsupported_contracts_fail_without_writes(setup, unsupported):
    """RUN-CLIENT-MIGRATION — one explicit durable execution contract."""
    client, state = setup
    assert client.post("/api/explorer/run", json={**BODY, **unsupported}).status_code == 422
    assert not state.writes


def test_explorer_instance_header_supplies_the_logical_session(setup):
    """ACC-BRAND-NAMING, RUN-CLIENT-RESULT-SETS — browser and server agree on the renamed header."""
    client, state = setup
    request = {key: value for key, value in BODY.items() if key != "session_id"}
    response = client.post("/api/explorer/run", json=request, headers={"x-explorer-instance": "synthetic-tab"})
    assert response.status_code == 200
    assert state.results.selection.session_id == runs._session(
        "synthetic-tab", "Synthetic", "1", "synthetic", ("2026-01-01", "2026-12-31"))


def test_all_derivation_routes_receive_one_current_closure(setup, monkeypatch):
    """PIPE-RESULT-DERIVATIONS — profile, metrics and flow share the same request."""
    client, state = setup
    result = client.post("/api/explorer/run", json=BODY).json()
    request = result_request(result)
    captured = []
    def derive(**kwargs):
        captured.append(kwargs)
        assert kwargs["closure"].results.selection.selection_id == result["resultSet"]["selection_id"]
        return SimpleNamespace(to_dict=lambda: {"ok": True})
    monkeypatch.setattr(runs, "build_measure_metrics", derive)
    monkeypatch.setattr(runs, "build_cohort_flow", derive)
    monkeypatch.setattr(runs, "build_define_profile", derive)
    for suffix in ("metrics", "flow", "defines/Output/profile"):
        assert client.post(f"/api/explorer/libraries/Synthetic/1/{suffix}", json=request).status_code == 200
    assert len(captured) == 3 and len(state.writes) == 1


def test_runs_and_reopens_read_the_users_held_content(setup):
    """KNOWLEDGE-LAKE-DIRECT — every request resolves its libraries over the one content the App holds for the user
    and environment, so a page's requests load the corpus once, not once each."""
    client, state = setup
    held = object()
    asked = []
    state.content = lambda environment, environments: asked.append(environment.name) or held
    client.post("/api/explorer/run", json=BODY, headers=TAB)
    assert state.preparation["content"] is held
    state.preparation = None
    client.post("/api/explorer/reopen", json=REOPEN, headers=TAB)
    assert state.preparation["content"] is held
    assert asked == ["synthetic", "synthetic"]


def test_figure_reads_that_arrive_together_share_one_reopen_of_their_selection(setup, monkeypatch):
    """RUN-CLIENT-REQUEST-REOPEN — a page's metrics, flow and profile reads of one selection reach a process that holds
    no record of it together: one reopen serves all three, and a read after it reopens again."""
    import threading

    from cql_databricks.resolvers import in_flight

    client, state = setup
    request = result_request(client.post("/api/explorer/run", json=BODY).json())
    # A fresh router, as a restarted App: it holds no record of the run, so each read reopens the selection.
    app = FastAPI()
    app.include_router(runs.router(compiler=SimpleNamespace(resource_types=lambda: ["Patient"]), env=state.env))
    fresh = TestClient(app)
    for builder in ("build_measure_metrics", "build_cohort_flow", "build_define_profile"):
        monkeypatch.setattr(runs, builder, lambda **kwargs: SimpleNamespace(to_dict=lambda: {"ok": True}))
    started, release, waiting = threading.Event(), threading.Event(), threading.Semaphore(0)
    real, opened = runs.open_selection, []

    def slow(*args, **kwargs):
        opened.append(1)
        if not started.is_set():
            started.set()
            release.wait(5)
        else:
            waiting.release()
        return real(*args, **kwargs)

    class _Shared(in_flight.Future):
        def result(self, timeout=None):
            waiting.release()
            return super().result(timeout)

    monkeypatch.setattr(runs, "open_selection", slow)
    statuses: list = []
    post = lambda suffix: statuses.append(
        fresh.post(f"/api/explorer/libraries/Synthetic/1/{suffix}", json=request).status_code)
    first = threading.Thread(target=post, args=("metrics",))
    with mock.patch.object(in_flight, "Future", _Shared):
        first.start()
        assert started.wait(5)
        others = [threading.Thread(target=post, args=(suffix,)) for suffix in ("flow", "defines/Output/profile")]
        for thread in others:
            thread.start()
        for _ in others:
            assert waiting.acquire(timeout=5)
    release.set()
    for thread in (first, *others):
        thread.join(5)
    assert statuses == [200, 200, 200] and len(opened) == 1
    assert fresh.post("/api/explorer/libraries/Synthetic/1/metrics", json=request).status_code == 200
    assert len(opened) == 2


def test_the_apps_runs_read_the_content_its_knowledge_routes_hold(monkeypatch):
    """KNOWLEDGE-LAKE-DIRECT — the App's runs take the user's content from the store its knowledge routes read."""
    from cql_databricks_explorer.specification import calculation_env
    held = {"synthetic": object()}
    contents = SimpleNamespace(get=lambda name: held[name])
    env = calculation_env.calculation_env(contents)
    assert env.content(SimpleNamespace(name="synthetic"), None) is held["synthetic"]


def test_analytics_routes_read_one_current_closure_and_pass_the_question_through(setup, monkeypatch):
    """APP-RATE-BY-STRATUM, APP-COMPARE-DEFINES, APP-MEMBER-LIST, APP-MEMBER-DETAIL — each Analytics read takes the
    selection the run returned, and the patient's id travels in the body."""
    client, state = setup
    result = client.post("/api/explorer/run", json=BODY).json()
    request = result_request(result)
    captured = {}

    def derive(name):
        def build(**kwargs):
            assert kwargs["closure"].results.selection.selection_id == result["resultSet"]["selection_id"]
            captured[name] = kwargs
            return [] if name in ("strata", "detail") else SimpleNamespace(to_dict=lambda: {"ok": True})
        return build
    for name, attr in (("strata", "selection_strata"), ("compare", "compare_defines"), ("members", "member_list"),
                       ("detail", "member_detail")):
        monkeypatch.setattr(runs, attr, derive(name))
    ref = {"library": "Synthetic", "name": "Output"}
    assert client.post("/api/explorer/libraries/Synthetic/1/strata",
                       json={**request, "scoring": "proportion"}).json() == {"cuts": []}
    assert client.post("/api/explorer/libraries/Synthetic/1/compare",
                       json={**request, "a": ref, "b": ref}).json() == {"ok": True}
    assert client.post("/api/explorer/libraries/Synthetic/1/members",
                       json={**request, "scoring": "proportion", "criteria": [ref], "landing": "not-met",
                             "limit": 50}).json() == {"ok": True}
    detail = client.post("/api/explorer/libraries/Synthetic/1/members/detail",
                         json={**request, "subject": "pt-1", "defines": [ref]}).json()
    assert detail == {"subject": "pt-1", "values": []}
    assert captured["strata"]["declared"] == ["Output"] and captured["strata"]["patient_relation"]
    assert (captured["compare"]["a"], captured["compare"]["within"]) == (("Synthetic", "Output"), None)
    assert (captured["members"]["criteria"], captured["members"]["landing"], captured["members"]["limit"]) == (
        [("Synthetic", "Output")], "not-met", 50)
    assert captured["detail"]["subject"] == "pt-1"


def test_valueset_hits_read_the_environments_data_and_value_sets(setup, monkeypatch):
    """APP-VALUESET-HITS — the reads go to the environment's data tables and its knowledge valueset table."""
    client, _ = setup
    captured = {}

    def hits(**kwargs):
        captured.update(kwargs)
        return []
    monkeypatch.setattr(runs, "value_set_hits", hits)
    body = {"environment": "synthetic", "reads": [
        {"type": "Condition", "path": "code", "name": "Example", "id": "http://example.org/vs/x"}]}
    response = client.post("/api/explorer/valueset-hits", json=body)
    assert response.status_code == 200, response.text
    assert response.json() == {"elements": []}
    assert captured["reads"][0].id == "http://example.org/vs/x"
    assert captured["valueset_table"].endswith("valueset")


def test_a_sweep_runs_each_window_and_scores_it_from_its_own_results(setup, monkeypatch):
    """APP-ROLLING-WINDOWS — one run per window, oldest first, each with its own address, and the windows' score,
    read from the results the window's run returned, never by reopening its selection."""
    client, _ = setup
    scored = []

    def score(**kwargs):
        scored.append((kwargs["period_start"], kwargs["period_end"], kwargs["eval_id"]))
        return SimpleNamespace(to_dict=lambda: {"kind": "rate", "value": 0.5})
    monkeypatch.setattr(runs, "selection_score", score)
    monkeypatch.setattr(runs, "open_selection", lambda *a, **kw: pytest.fail("a sweep window reopened its selection"))
    body = {k: v for k, v in BODY.items() if k != "trigger"}
    response = client.post("/api/explorer/sweep-stream", json={**body, "windows": 2, "scoring": "proportion"})
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert events[0] == {"stage": "planned", "windows": [{"periodStart": "2025-12-01", "periodEnd": "2026-11-30"},
                                                         {"periodStart": "2026-01-01", "periodEnd": "2026-12-31"}]}
    windows = [e for e in events if e["stage"] == "window"]
    assert [(w["window"], w["periodStart"], w["score"]) for w in windows] == [
        (0, "2025-12-01", {"kind": "rate", "value": 0.5}), (1, "2026-01-01", {"kind": "rate", "value": 0.5})]
    assert all(w["resultSet"] and w["draft"] for w in windows)
    assert [s[:2] for s in scored] == [("2025-12-01", "2026-11-30"), ("2026-01-01", "2026-12-31")]
    assert [s[2] for s in scored] == [w["resultSet"]["selection_id"] for w in windows]
    assert events[-1] == {"stage": "done", "status": "completed"}


def test_a_sweep_needs_a_period_of_whole_months(setup):
    """APP-ROLLING-WINDOWS — a period with no month step fails the sweep, saying why."""
    client, _ = setup
    body = {k: v for k, v in BODY.items() if k != "trigger"}
    response = client.post("/api/explorer/sweep-stream", json={
        **body, "overrides": {"periodStart": "2026-01-15", "periodEnd": "2026-12-31"}})
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert events[-1]["stage"] == "error" and "whole months" in events[-1]["error"]


def test_movement_timeline_standing_and_fitness_routes_pass_the_question_through(setup, monkeypatch):
    """APP-RATE-MOVEMENT, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING, APP-DATA-FITNESS — each takes the selection or
    environment it names, and the patient id travels in the body."""
    client, _ = setup
    result = client.post("/api/explorer/run", json=BODY).json()
    request = result_request(result)
    captured = {}

    def keep(name, answer):
        def build(**kwargs):
            captured[name] = kwargs
            return answer
        return build
    monkeypatch.setattr(runs, "movement", keep("movement", []))
    monkeypatch.setattr(runs, "member_timeline", keep("timeline", []))
    monkeypatch.setattr(runs, "member_standing", keep("standing", []))
    monkeypatch.setattr(runs, "data_fitness", keep("fitness", ([], None)))
    window = {"periodStart": "2026-01-01", "periodEnd": "2026-12-31", "draft": result["draft"],
              "resultSet": result["resultSet"]}
    moved = client.post("/api/explorer/libraries/Synthetic/1/movement", json={
        "environment": "synthetic", "scoring": "proportion", "earlier": window, "later": window})
    assert moved.json() == {"transitions": []}, moved.text
    assert captured["movement"]["earlier"]["eval_id"] == result["resultSet"]["selection_id"]
    timeline = client.post("/api/explorer/libraries/Synthetic/1/members/timeline", json={
        **request, "subject": "pt-1", "defines": [{"library": "Synthetic", "name": "Output"}],
        "reads": [{"type": "Observation", "codePath": "code", "dates": [{"path": "effective", "types": ["dateTime"]}],
                   "valueSets": [{"type": "Observation", "path": "code", "name": "V", "id": "http://example.org/v"}]}]})
    assert timeline.json() == {"subject": "pt-1", "types": []}, timeline.text
    (read,) = captured["timeline"]["reads"]
    assert (read.type, read.dates[0].types, read.value_sets[0].id) == ("Observation", ("dateTime",),
                                                                        "http://example.org/v")
    assert captured["timeline"]["valueset_table"].endswith("valueset")
    standing = client.post("/api/explorer/libraries/Synthetic/1/members/standing", json={
        **request, "subject": "pt-1", "defines": [{"library": "Synthetic", "name": "Output", "kind": "number"}]})
    assert standing.json() == {"subject": "pt-1", "standings": []}, standing.text
    assert captured["standing"]["defines"][0].kind == "number"
    fit = client.post("/api/explorer/fitness", json={
        "environment": "synthetic", "periodEnd": "2026-12-31", "months": 12, "reaches": "2017-01-01",
        "reads": [{"type": "Observation", "elements": ["code"], "dates": [{"path": "effective", "types": ["Period"]}]}]})
    assert fit.json() == {"types": []}, fit.text
    assert (captured["fitness"]["months"], captured["fitness"]["reaches"]) == (12, "2017-01-01")


def test_at_risk_combinations_and_window_landing_routes_pass_the_question_through(setup, monkeypatch):
    """APP-RATE-AT-RISK, APP-FAILURE-COMBINATIONS-BY-STRATUM, APP-PATIENT-WINDOWS — each takes the selection or
    windows it names, and the patient id travels in the body."""
    client, _ = setup
    result = client.post("/api/explorer/run", json=BODY).json()
    request = result_request(result)
    captured = {}

    def keep(name, answer):
        def build(**kwargs):
            captured[name] = kwargs
            return answer
        return build
    monkeypatch.setattr(runs, "rate_at_risk", keep("risk", SimpleNamespace(to_dict=lambda: {"atRisk": 3})))
    monkeypatch.setattr(runs, "combinations_by_stratum", keep("combos", []))
    monkeypatch.setattr(runs, "window_landings", keep("windows", ["absent", "numerator"]))
    ref = {"library": "Synthetic", "name": "Output"}
    risk = client.post("/api/explorer/libraries/Synthetic/1/at-risk", json={
        **request, "scoring": "proportion", "criteria": [ref, ref], "polarity": "all-of", "risky": [1]})
    assert risk.json() == {"atRisk": 3}, risk.text
    assert (captured["risk"]["criteria"], captured["risk"]["risky"]) == ([("Synthetic", "Output")] * 2, [1])
    gate = {"stage": "Output", "stageLibrary": "Synthetic", "polarity": "all-of", "criteria": [ref]}
    combos = client.post("/api/explorer/libraries/Synthetic/1/strata/combinations", json={**request, "gate": gate})
    assert combos.json() == {"cuts": []}, combos.text
    assert captured["combos"]["gate"].criteria == [("Synthetic", "Output")] and captured["combos"]["patient_relation"]
    window = {"periodStart": "2026-01-01", "periodEnd": "2026-12-31", "draft": result["draft"],
              "resultSet": result["resultSet"]}
    landings = client.post("/api/explorer/libraries/Synthetic/1/members/windows", json={
        "environment": "synthetic", "scoring": "proportion", "subject": "pt-1", "windows": [window, window]})
    assert landings.json() == {"subject": "pt-1", "landings": ["absent", "numerator"]}, landings.text
    assert captured["windows"]["subject"] == "pt-1" and len(captured["windows"]["windows"]) == 2


def test_a_yearly_sweep_steps_back_a_year_at_a_time(setup, monkeypatch):
    """APP-ROLLING-WINDOWS — the year step plans the same season in each earlier year."""
    client, _ = setup
    monkeypatch.setattr(runs, "selection_score", lambda **_: SimpleNamespace(to_dict=lambda: {}))
    body = {k: v for k, v in BODY.items() if k != "trigger"}
    response = client.post("/api/explorer/sweep-stream", json={
        **body, "windows": 2, "step": "year", "overrides": {"periodStart": "2026-10-01", "periodEnd": "2027-03-31"}})
    events = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert events[0] == {"stage": "planned", "windows": [{"periodStart": "2025-10-01", "periodEnd": "2026-03-31"},
                                                         {"periodStart": "2026-10-01", "periodEnd": "2027-03-31"}]}


REOPEN = {"cql": BODY["cql"], "environment": "synthetic", "periodStart": "2026-01-01", "periodEnd": "2026-12-31"}
TAB = {"x-explorer-instance": "tab"}


def test_reopen_shows_own_results_without_computing(setup, monkeypatch):
    """RUN-CLIENT-REQUEST-REOPEN — opening a measure reads the caller's exact results; it never computes."""
    client, state = setup
    first = client.post("/api/explorer/run", json=BODY, headers=TAB).json()
    monkeypatch.setattr(runs, "materialize", lambda *a, **kw: pytest.fail("computed on read"))
    state.writes.clear()
    response = client.post("/api/explorer/reopen", json=REOPEN, headers=TAB)
    assert response.status_code == 200
    body = response.json()
    assert body["found"] is True
    assert body["identity"]["draft"] == first["draft"]
    assert body["outcomes"][0]["decision"] == "reused"
    assert body["results"]["versionKind"] == "private"
    assert client.post("/api/explorer/results", json=result_request({"draft": body["identity"]["draft"],
                                                             "resultSet": body["resultSet"]})).status_code == 200
    assert not state.writes


def test_reopen_miss_is_an_answer_and_creates_nothing(setup):
    """RUN-CLIENT-REQUEST-REOPEN — nothing computed, or edited CQL, is `found: false`, never a run."""
    client, state = setup
    never = client.post("/api/explorer/reopen", json=REOPEN, headers=TAB)
    assert never.status_code == 200 and never.json()["found"] is False
    assert not any(sql.startswith("CREATE") for sql in state.sql)
    client.post("/api/explorer/run", json=BODY, headers=TAB)
    state.writes.clear()
    edited = client.post("/api/explorer/reopen", json={**REOPEN, "cql": BODY["cql"] + "\ndefine Other: 2"}, headers=TAB)
    assert edited.status_code == 200 and edited.json()["found"] is False
    assert not state.writes


def test_explorer_has_no_published_results_route(setup):
    """RUN-CLIENT-PUBLISHED — the Explorer never reads Job-published results."""
    client, _ = setup
    assert client.post("/api/explorer/published-selection", json={}).status_code == 404


def test_chosen_warehouse_reaches_every_transport(setup):
    """APP-COMPUTE-TARGET — runs, the reopen lookup and every result read use the named warehouse."""
    client, state = setup
    result = client.post("/api/explorer/run", json={**BODY, "warehouse_id": "wh-chosen"}, headers=TAB).json()
    client.post("/api/explorer/reopen", json={**REOPEN, "warehouseId": "wh-chosen"}, headers=TAB)
    client.post("/api/explorer/results", json={**result_request(result), "warehouseId": "wh-chosen"})
    assert state.warehouses == ["wh-chosen"] * 3
    state.warehouses.clear()
    client.post("/api/explorer/run", json=BODY, headers=TAB)
    assert state.warehouses == [None]


def test_unusable_warehouse_fails_and_never_falls_back(setup):
    """APP-COMPUTE-TARGET — no CAN_USE on the chosen warehouse is a visible error, not the default."""
    client, state = setup
    state.unusable.add("wh-denied")
    # The environment is found on the request thread, as the user, so the first refused statement refuses the run
    # before it streams (DOC-ENVIRONMENT-PICKER).
    stream = client.post("/api/explorer/run-stream", json={**BODY, "warehouse_id": "wh-denied"}, headers=TAB)
    assert stream.status_code == 503 and "no CAN_USE on warehouse wh-denied" in stream.json()["error"]
    reopened = client.post("/api/explorer/reopen", json={**REOPEN, "warehouseId": "wh-denied"}, headers=TAB)
    assert reopened.status_code == 502 and "wh-denied" in reopened.json()["error"]
    assert None not in state.warehouses and not state.writes


def test_warehouse_list_is_the_callers(setup):
    """APP-COMPUTE-TARGET — the listing route returns the env's caller-scoped list and default."""
    client, state = setup
    assert client.get("/api/explorer/warehouses").json() == state.listing

    def refuse():
        raise RuntimeError("SEC-OBO: signed-in caller required")
    app = FastAPI()
    app.include_router(runs.router(compiler=SimpleNamespace(), env=runs.CalculationEnv(
        user_session=lambda w=None: None, settings=lambda: None, files=lambda: None,
        warehouses=refuse, run_context=lambda w: None, run_log=lambda entry: None)))
    failed = TestClient(app).get("/api/explorer/warehouses")
    assert failed.status_code == 502 and "signed-in caller" in failed.json()["error"]


def test_warehouses_list_the_users_warehouses_a_run_can_use_sorted_by_name(monkeypatch):
    """APP-COMPUTE-TARGET — the listing is the user's warehouses as the workspace returns them, except the REALTIME
    ones: they run read queries only, and every run writes tables."""
    from cql_databricks_explorer.specification import calculation_env
    listed = [{"id": "wh-rt", "name": "rt", "state": "STOPPED", "warehouse_type": "REALTIME"},
              {"id": "wh-pro", "name": "Default", "state": "RUNNING", "warehouse_type": "PRO"},
              {"id": "wh-classic", "name": "Classic", "state": "STOPPED", "warehouse_type": "CLASSIC"}]
    client = SimpleNamespace(api_client=SimpleNamespace(do=lambda method, path: {"warehouses": listed}))
    monkeypatch.setattr(calculation_env, "user_client", lambda: client)
    monkeypatch.setattr(calculation_env.config, "warehouse_id", lambda: "wh-pro")
    assert calculation_env._warehouses() == {"default": "wh-pro", "warehouses": [
        {"id": "wh-classic", "name": "Classic", "state": "STOPPED"}, {"id": "wh-pro", "name": "Default", "state": "RUNNING"}]}


def test_warehouse_choice_defaults_only_when_none_is_named(monkeypatch):
    """APP-COMPUTE-TARGET — None means the deployment default; an empty name is refused."""
    from cql_databricks_explorer.specification import calculation_env
    monkeypatch.setattr(calculation_env.config, "warehouse_id", lambda: "wh-default")
    assert calculation_env._chosen(None) == "wh-default"
    assert calculation_env._chosen("wh-chosen") == "wh-chosen"
    with pytest.raises(ValueError):
        calculation_env._chosen(" ")


def test_private_retirement_is_not_an_interactive_user_operation(setup):
    """RUN-CLIENT-MAINTENANCE — shared maintenance replaces per-user lifecycle routes."""
    client, state = setup
    request = {**SCOPE, "instance": "tab"}
    assert client.post("/api/explorer/calculation-session/archive", json=request).status_code == 404
    assert client.get("/api/explorer/calculation-storage/cleanup-preview").status_code == 404
    assert not any(sql.startswith(("DROP", "DELETE", "MERGE")) for sql in state.sql)


# --- APP-RUN-LOG ----------------------------------------------------------------------------------

def test_a_completed_run_is_logged_with_its_steps_and_their_statement_ids(setup):
    """APP-RUN-LOG — one run row and one step row; the step joins to the statement that computed it."""
    client, state = setup
    response = client.post("/api/explorer/run-stream", json={**BODY, "warehouse_id": "wh-chosen"})
    done = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")][-1]
    [entry] = state.logged
    assert done["runId"] == entry.run_id
    run = entry.run
    assert (run["user"], run["library"], run["version"], run["environment"], run["warehouse_id"]) == (
        "synthetic-user", "Synthetic", "1", "synthetic", "wh-chosen")
    assert (run["period_start"], run["period_end"], run["trigger"], run["mode"]) == (
        "2026-01-01", "2026-12-31", "automatic", "skip_if_computed")
    assert (run["status"], run["error"], run["defines_computed"], run["defines_reused"]) == ("completed", None, 1, 0)
    assert run["duration_ms"] >= run["compile_ms"] >= 0 and run["app_version"] == "synthetic-build"
    [step] = entry.steps
    ctas = next(i for i, sql in enumerate(state.sql) if sql.startswith("CREATE OR REPLACE")) + 1
    assert (step["define"], step["decision"], step["statement_id"]) == ("Output", "computed", f"stmt-{ctas}")
    assert step["result_table"] == ".".join(re.findall(r"`([^`]+)`", state.sql[ctas - 1])[:3])
    assert not any("explorer" in sql for sql in state.sql), "the log is never written on the user's runner"


def test_a_reused_step_has_no_statement(setup):
    """APP-RUN-LOG — reuse sends no CTAS, so there is no statement ID or timing to record."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    client.post("/api/explorer/run", json=BODY)
    second = state.logged[-1]
    assert (second.run["defines_computed"], second.run["defines_reused"]) == (0, 1)
    assert [(s["decision"], s["statement_id"], s["started_at"]) for s in second.steps] == [("reused", None, None)]


def test_a_failed_run_is_logged_with_the_failing_step(setup):
    """APP-RUN-LOG — the run row says failed and why; the failed step keeps its statement ID."""
    client, state = setup
    state.failed = True
    response = client.post("/api/explorer/run", json={**BODY, "recompute": True, "trigger": "refresh"})
    assert response.status_code == 400
    [entry] = state.logged
    assert (entry.run["status"], entry.run["trigger"], entry.run["mode"]) == ("failed", "refresh", "recompute")
    assert "synthetic output failed" in entry.run["error"]
    [step] = entry.steps
    assert "synthetic output failed" in step["error"] and step["statement_id"].startswith("stmt-")


def test_a_run_that_fails_before_compiling_still_leaves_its_run_row(setup, monkeypatch):
    """APP-RUN-LOG, DEC-RUN-LOG-SHAPE — a compile error has no step, but the run is still logged."""
    client, state = setup

    def broken(**kwargs):
        raise ValueError("synthetic compile error")
    monkeypatch.setattr(runs, "prepare_calculation", broken)
    events = client.post("/api/explorer/run-stream", json=BODY).text
    [entry] = state.logged
    assert entry.run_id in events
    assert (entry.run["status"], entry.run["library"], entry.run["compile_ms"], entry.steps) == (
        "failed", None, None, [])


def test_a_log_failure_never_changes_the_run(setup, caplog):
    """DEC-RUN-LOG-FAILURE — the run completes; the failure is logged at ERROR with the run ID."""
    client, state = setup
    state.log_fails = True
    response = client.post("/api/explorer/run", json=BODY)
    assert response.status_code == 200 and response.json()["ok"]
    assert any(r.levelname == "ERROR" and "was not logged" in r.getMessage() for r in caplog.records)


def test_reopen_is_not_logged(setup):
    """DEC-RUN-LOG-SCOPE — reopening runs no define and is not a logged run."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    state.logged.clear()
    reopened = client.post("/api/explorer/reopen", json=REOPEN, headers=TAB)
    assert reopened.status_code == 200 and reopened.json()["found"]
    assert not state.logged


def test_a_run_must_say_what_started_it(setup):
    """APP-RUN-LOG — trigger is required: the log records it and nothing guesses it."""
    client, state = setup
    body = {k: v for k, v in BODY.items() if k != "trigger"}
    assert client.post("/api/explorer/run", json=body).status_code == 422
    assert client.post("/api/explorer/run", json={**BODY, "trigger": "reopen"}).status_code == 422
    assert not state.logged and not state.writes


def test_metrics_counts_each_define_in_the_cohort_the_client_names(setup, monkeypatch):
    """SPEC-POPULATION-CASCADE — the cohort travels with each define; a define without one is refused."""
    client, _ = setup
    request = result_request(client.post("/api/explorer/run", json=BODY).json())
    captured = []
    monkeypatch.setattr(runs, "build_measure_metrics",
                        lambda **kw: captured.append(kw) or SimpleNamespace(to_dict=lambda: {"ok": True}))
    ref = lambda name: {"name": name, "library": "Synthetic"}
    define = {"name": "Numerator", "library": "Synthetic", "resultType": "Boolean",
              "cohort": {"allOf": [ref("Initial Population"), ref("Denominator")],
                         "noneOf": [ref("Denominator Exclusions")]}}
    assert client.post("/api/explorer/libraries/Synthetic/1/metrics",
                       json={**request, "defines": [define]}).status_code == 200
    assert captured[0]["cohorts"] == {("Synthetic", "Numerator"): runs.Cohort(
        all_of=(("Synthetic", "Initial Population"), ("Synthetic", "Denominator")),
        none_of=(("Synthetic", "Denominator Exclusions"),))}
    no_cohort = {k: v for k, v in define.items() if k != "cohort"}
    assert client.post("/api/explorer/libraries/Synthetic/1/metrics",
                       json={**request, "defines": [no_cohort]}).status_code == 422


def test_metrics_carries_the_clients_score_under_the_declared_scoring(setup, monkeypatch):
    """RUN-CLIENT-MEASURE-SCORE — the score is the client's, over the root library's populations, and only
    when the request declares a scoring."""
    client, _ = setup
    request = result_request(client.post("/api/explorer/run", json=BODY).json())
    monkeypatch.setattr(runs, "build_measure_metrics", lambda **kw: SimpleNamespace(to_dict=lambda: {"ok": True}))
    scored = []

    def score(**kw):
        scored.append(kw)
        return SimpleNamespace(to_dict=lambda: {"scoring": kw["scoring"], "kind": "rate"})

    monkeypatch.setattr(runs, "selection_score", score)
    body = {**request, "defines": []}
    unscored = client.post("/api/explorer/libraries/Synthetic/1/metrics", json=body).json()
    assert unscored == {"ok": True, "score": None} and not scored
    answer = client.post("/api/explorer/libraries/Synthetic/1/metrics", json={**body, "scoring": "proportion"}).json()
    assert answer["score"] == {"scoring": "proportion", "kind": "rate"}
    assert scored[0]["closure"].results.selection.selection_id == request["resultSet"]["selection_id"]
    assert scored[0]["declared"] == list(scored[0]["closure"].libraries["Synthetic"].relations)


def test_progress_shows_every_running_definition_and_a_cancelled_one_as_skipped():
    """RUN-PROGRESS-TASKS, RUN-CLIENT-PARALLEL-DEFINES — defines running side by side are all ``running``; after a
    failure, the ones cancelled because of it are ``skipped`` and the ones never started stay ``pending``."""
    from cql_databricks.result import StepRecord

    frames = []
    progress = runs.TaskProgress(frames.append)
    progress.planned(("base", "a", "b", "out"))
    progress.started("a")
    progress.started("b")
    assert [t["status"] for t in frames[-1]["tasks"]] == ["pending", "running", "running", "pending"]
    def step(key, decision, error):
        return StepRecord(definition=key, library="L", define=key, decision=decision, reason="r",
                          table=("c", "s", key), error=error)
    progress.step(step("a", "computed", "RuntimeError: boom"))
    progress.step(step("b", "cancelled", "cancelled: a failed"))
    assert [t["status"] for t in frames[-1]["tasks"]] == ["pending", "failed", "skipped", "pending"]


def test_a_run_resolves_at_its_location_through_the_users_files(setup):
    """RUN-ADDRESS-LOCATION — the location reaches preparation, with the caller's file source to read it through."""
    client, state = setup
    client.post("/api/explorer/run-stream", json={**BODY, "location": "folder:/Workspace/Users/a@example.org/m"})
    assert state.preparation["location"] == "folder:/Workspace/Users/a@example.org/m"
    assert state.preparation["files"] is state.files


def test_the_location_scopes_the_run_session():
    """RUN-ADDRESS-LOCATION — a folder's copy and a store's copy of one library keep separate selections."""
    period = ("2026-01-01", "2026-12-31")
    plain = runs._session("tab", "M", "1", "pop", period)
    assert runs._session("tab", "M", "1", "pop", period, None) == plain
    assert runs._session("tab", "M", "1", "pop", period, "folder:/W/m") != plain
    assert runs._session("tab", "M", "1", "pop", period, "store:k.s") != runs._session(
        "tab", "M", "1", "pop", period, "folder:/W/m")


def lookups(state, since=0):
    """The result-finding statements a run sent after ``since``: tag lookups, column reads and counts."""
    return [sql for sql in state.sql[since:]
            if sql.startswith(("SELECT 'own' AS layer", "SELECT 'official' AS layer", "SELECT table_name, column_name"))
            or " AS d" in sql]


def test_a_repeated_run_returns_its_record_without_finding_or_counting(setup):
    """APP-RESULT-RECORD — the second identical run checks the recorded tables in one read and returns the record's
    results and counts: every define reused, logged as reused, no lookup, column read or count."""
    client, state = setup
    first = client.post("/api/explorer/run", json=BODY).json()
    since = len(state.sql)
    second = client.post("/api/explorer/run", json=BODY).json()
    assert lookups(state, since) == []
    assert [sql for sql in state.sql[since:] if sql.startswith("SELECT t.table_catalog")]
    assert second["resultSet"] == first["resultSet"] and second["results"] == first["results"]
    assert [(o["decision"], o["reason"]) for o in second["outcomes"]] == [("reused", runs.RECORDED)]
    steps = state.logged[-1].steps
    assert [(s["decision"], s["reason"]) for s in steps] == [("reused", "recorded complete result (APP-RESULT-RECORD)")]
    assert len(state.writes) == 1


def test_the_record_key_is_the_selections_request_identity(setup):
    """APP-RESULT-RECORD, RUN-CLIENT-RESULT-SETS — the key computed before a run is the request hash its
    completed selection carries."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    prepared = state.prepare(**state.preparation)
    selection = state.results.selection
    assert runs.request_key(prepared, *prepared.targets, destination=selection.destination) == selection.request_hash


@pytest.mark.parametrize("change", ["dropped", "pending"])
def test_a_record_whose_table_moved_is_looked_up_again_and_logged(setup, caplog, change):
    """APP-RESULT-RECORD — a recorded table that is gone, or no longer holds the recorded result, sends the run down
    the full lookup, and the App logs why."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    [table] = state.tables
    if change == "dropped":
        del state.tables[table]
    else:
        state.tables[table]["cql_result_state"] = "pending"
    since = len(state.sql)
    again = client.post("/api/explorer/run", json=BODY).json()
    assert lookups(state, since)
    assert again["outcomes"][0]["decision"] == "computed" and len(state.writes) == 2
    assert any(r.levelname == "WARNING" and "APP-RESULT-RECORD" in r.getMessage() for r in caplog.records)


def test_a_refresh_never_uses_the_record(setup):
    """APP-RESULT-RECORD — Refresh recomputes, and its run becomes the record."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    client.post("/api/explorer/run", json={**BODY, "recompute": True})
    assert len(state.writes) == 2
    since = len(state.sql)
    client.post("/api/explorer/run", json=BODY)
    assert lookups(state, since) == [] and len(state.writes) == 2


def test_a_result_read_uses_the_record_without_recompiling(setup):
    """APP-RESULT-RECORD — a read of a recorded selection uses the record: no compile, no lookup."""
    client, state = setup
    first = client.post("/api/explorer/run", json=BODY).json()
    state.preparation = None
    since = len(state.sql)
    assert client.post("/api/explorer/results", json=result_request(first)).status_code == 200
    assert state.preparation is None
    assert not [sql for sql in state.sql[since:] if sql.startswith(("SELECT 'own' AS layer", "SELECT table_name"))]


def micros(when: datetime) -> int:
    return int(when.timestamp() * 1_000_000)


def test_a_change_after_the_results_recomputes_them(setup):
    """APP-CHANGE-LOG-CUTOFF — a change the log records after the results were computed moves the cutoff: the next
    run reuses nothing computed before it, so it computes again."""
    client, state = setup
    client.post("/api/explorer/run", json=BODY)
    state.changed = micros(datetime.now(timezone.utc))
    again = client.post("/api/explorer/run", json=BODY).json()
    assert again["outcomes"][0]["decision"] == "computed" and len(state.writes) == 2
    assert state.compute_options["computed_since"] == datetime.fromtimestamp(state.changed / 1e6, tz=timezone.utc)
    client.post("/api/explorer/run", json=BODY)
    assert len(state.writes) == 2


def test_a_change_before_the_results_leaves_them_reused(setup):
    """APP-CHANGE-LOG-CUTOFF — results computed after the latest change are reused."""
    client, state = setup
    state.changed = micros(datetime(2026, 1, 1, tzinfo=timezone.utc))
    client.post("/api/explorer/run", json=BODY)
    again = client.post("/api/explorer/run", json=BODY).json()
    assert len(state.writes) == 1 and again["resultSet"]["computed_since"].startswith("2026-01-01")


def test_a_repeated_sweep_scores_every_window_from_its_record(setup, monkeypatch):
    """APP-RESULT-RECORD, APP-ROLLING-WINDOWS — a second sweep over the same windows finds and counts nothing: each
    window returns its record and is scored from the record's results."""
    client, state = setup
    monkeypatch.setattr(runs, "selection_score", lambda **_: SimpleNamespace(to_dict=lambda: {"kind": "rate"}))
    body = {**{k: v for k, v in BODY.items() if k != "trigger"}, "windows": 2, "scoring": "proportion"}
    client.post("/api/explorer/sweep-stream", json=body)
    since = len(state.sql)
    response = client.post("/api/explorer/sweep-stream", json=body)
    windows = [json.loads(line[6:]) for line in response.text.split("\n\n") if line.startswith("data: ")]
    assert [w["score"] for w in windows if w["stage"] == "window"] == [{"kind": "rate"}, {"kind": "rate"}]
    assert lookups(state, since) == []
