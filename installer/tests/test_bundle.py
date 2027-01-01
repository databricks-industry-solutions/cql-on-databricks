"""DEPLOY-WORKSPACE-INSTALLER, SVC-DEPLOY-BUNDLE, DEPLOY-SANDBOX — the installer makes the resources the bundle declares,
read from the repository's own databricks.yml, with the variables a sandbox's databricks.local.yml holds. Synthetic
SDK boundary: no live workspace."""
from __future__ import annotations

import importlib.util
import json
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "installer/src"))
from cql_databricks_installer import bundle  # noqa: E402

USER = "deployer@synthetic.example"


def _variables(**kw):
    answers = dict(user=USER, catalog="synthetic_catalog", sandbox_name="pat_lee", warehouse="0123456789abcdef",
                   version="0.1.1")
    answers.update(kw)
    return bundle.sandbox_variables(bundle.load(ROOT), **answers)


def _cli_install():
    spec = importlib.util.spec_from_file_location("cli_install", ROOT / "scripts/deploy/install.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules["cli_install"] = module  # dataclasses look their module up here
    spec.loader.exec_module(module)
    return module


def test_the_installer_makes_every_resource_kind_and_key_the_bundle_declares():
    """A resource kind or key databricks.yml gains that the installer does not make fails here, not in an install."""
    plan = bundle.plan(bundle.load(ROOT), _variables())
    assert set(plan.resources) == {"apps", "volumes", "schemas", "jobs"}


def test_a_key_the_installer_does_not_make_stops_it():
    declared = bundle.load(ROOT)
    declared["resources"]["schemas"]["environment_data"]["properties"] = {"x": "y"}
    with pytest.raises(bundle.BundleError, match="environment_data has keys the installer does not make: properties"):
        bundle.plan(declared, _variables())
    declared["resources"]["pipelines"] = {"p": {}}
    with pytest.raises(bundle.BundleError, match="resources the installer does not make: pipelines"):
        bundle.plan(declared, _variables())


def test_a_sandboxs_variables_are_the_ones_its_databricks_local_yml_holds():
    """DEPLOY-SANDBOX — the same answers scripts/install.sh writes, over the bundle's defaults."""
    cli = _cli_install()
    written = yaml.safe_load(cli.sandbox_config(cli.Answers(profile="p", catalog="synthetic_catalog",
                                                            warehouse="0123456789abcdef", host="https://h",
                                                            sandbox_name="pat_lee"), USER))
    variables = _variables()
    for name, value in written["targets"]["default"]["variables"].items():
        assert variables[name] == value, name
    assert variables["uc_schema"] == "pat_lee_runtime" and variables["explorer_catalog"] == "synthetic_catalog"
    assert "${" not in json.dumps(variables)


def test_every_reference_is_filled_once_the_apps_are_made():
    plan = bundle.plan(bundle.load(ROOT), _variables())
    pending = json.dumps(plan.resolved("schemas", "cql_databricks_explorer_shared"))
    assert "${resources.apps.cql_databricks_explorer.service_principal_client_id}" in pending
    plan.principals.update({k: f"sp-{k}" for k in plan.resources["apps"]})
    for kind, items in plan.resources.items():
        for key in items:
            assert "${" not in json.dumps(plan.resolved(kind, key)), (kind, key)
    assert plan.resolved("schemas", "environment_data")["name"] == "pat_lee_data"
    explorer = plan.resolved("apps", "cql_databricks_explorer")
    assert {r["name"]: r for r in explorer["resources"]}["runtime_artifacts"]["uc_securable"]["securable_full_name"] == \
        "synthetic_catalog.pat_lee_runtime.artifacts"


def test_an_app_grants_nobody_in_a_sandbox():
    """DEPLOY-SANDBOX — the bundle drops a permission with no group; one with a group stops the install."""
    plan = bundle.plan(bundle.load(ROOT), _variables())
    body = bundle.app_body(plan.resolved("apps", "cql_databricks_explorer"))
    assert "permissions" not in body and body["user_api_scopes"] == ["sql", "ai-gateway", "workspace.workspace", "files"]
    with pytest.raises(bundle.BundleError, match="a sandbox grants nobody"):
        bundle.app_body({"name": "a", "permissions": [{"level": "CAN_USE", "group_name": "users"}]})


class _Grants:
    def __init__(self, held):
        from databricks.sdk.service.catalog import Privilege
        self.held, self.updates = held, []
        self.get = lambda securable, full: SimpleNamespace(privilege_assignments=[
            SimpleNamespace(principal=p, privileges=[Privilege(x) for x in privs]) for p, privs in held.items()])
        self.update = lambda securable, full, changes: self.updates.append(
            [(c.principal, sorted(v.value for v in c.add or []), sorted(v.value for v in c.remove or [])) for c in changes])


def test_the_declared_grants_are_the_whole_grant_list_as_a_bundle_makes_them():
    workspace = SimpleNamespace(grants=_Grants({USER: ["USE_SCHEMA"], "someone@synthetic.example": ["SELECT"]}))
    bundle._grants(workspace, "schema", "c.s", [{"principal": USER, "privileges": ["USE_SCHEMA", "SELECT"]}],
                   skip=lambda g: False)
    assert workspace.grants.updates == [[(USER, ["SELECT"], []), ("someone@synthetic.example", [], ["SELECT"])]]


def test_while_a_grant_waits_for_its_principal_nothing_is_removed():
    workspace = SimpleNamespace(grants=_Grants({"someone@synthetic.example": ["SELECT"]}))
    grants = [{"principal": "${resources.apps.x.service_principal_client_id}", "privileges": ["MODIFY"]},
              {"principal": USER, "privileges": ["USE_SCHEMA"]}]
    bundle._grants(workspace, "schema", "c.s", grants, skip=lambda g: "${" in g["principal"])
    assert workspace.grants.updates == [[(USER, ["USE_SCHEMA"], [])]]


def test_the_jobs_script_is_the_copy_in_the_users_folder():
    calls = []
    api = SimpleNamespace(do=lambda method, path, **kw: calls.append((method, path, kw)) or (
        {"jobs": []} if path.endswith("/list") else {"job_id": 7}))
    plan = bundle.plan(bundle.load(ROOT), _variables())
    job_id = bundle.ensure_job(SimpleNamespace(api_client=api), plan.resolved("jobs", "cql_databricks_maintenance"),
                               files_root="/Workspace/Users/u/.cql_databricks/pat_lee/files", log=lambda _: None)
    created = calls[-1][2]["body"]
    assert job_id == 7 and calls[-1][1] == "/api/2.1/jobs/create"
    assert created["tasks"][0]["spark_python_task"]["python_file"] == \
        "/Workspace/Users/u/.cql_databricks/pat_lee/files/scripts/jobs/maintenance.py"
    assert created["run_as"] == {"user_name": USER}


class _Apps:
    """An Apps API whose first App fails on a conflict, as two Apps granted the same App at once can."""

    def __init__(self, states):
        self.states, self.calls, self.app = list(states), [], None

    def do(self, method, path, body=None, **_):
        from databricks.sdk.errors import NotFound
        self.calls.append((method, path))
        if method == "POST":
            self.app = {"name": body["name"], "service_principal_client_id": "sp-1"}
            return self.app
        if method == "DELETE":
            self.app = None
            return {}
        if method == "GET":
            if self.app is None:
                raise NotFound(path)
            state = self.states.pop(0) if self.states else "ACTIVE"
            message = "Failed to grant permission: RESOURCE_CONFLICT" if state == "ERROR" else ""
            return {**self.app, "compute_status": {"state": state, "message": message}}
        return {}


def test_an_app_whose_compute_fails_on_a_conflict_is_made_again(monkeypatch):
    """DEPLOY-WORKSPACE-INSTALLER — the platform says to delete such an App and make it again; once, then it stops."""
    monkeypatch.setattr(bundle.time, "sleep", lambda _: None)
    api = _Apps(["ERROR"])
    sp = bundle.ensure_app(SimpleNamespace(api_client=api), {"name": "mcp-cql-databricks"}, log=lambda _: None)
    assert sp == "sp-1"
    assert [m for m, _ in api.calls].count("POST") == 2 and ("DELETE", "/api/2.0/apps/mcp-cql-databricks") in api.calls
    with pytest.raises(RuntimeError, match="compute failed"):
        bundle.ensure_app(SimpleNamespace(api_client=_Apps(["ERROR", "ERROR"])), {"name": "a"}, log=lambda _: None)


def test_a_schema_that_declares_no_grants_keeps_the_ones_it_has():
    """SVC-DEPLOY-BUNDLE — as a bundle leaves it: the Apps platform grants an App's principal USE SCHEMA on the schema of
    the Volume the App declares, and taking that away fails the App's install ("Error installing packages")."""
    calls = []
    workspace = SimpleNamespace(schemas=SimpleNamespace(get=lambda full: None),
                                grants=SimpleNamespace(get=lambda *a: calls.append(a), update=lambda *a, **k: calls.append(a)))
    bundle.ensure_schema(workspace, {"catalog_name": "c", "name": "pat_lee_runtime", "comment": "x"}, later=False,
                         log=lambda _: None)
    assert calls == []


class _AppsUnderWay:
    """An Apps API where making an App takes a few polls, recording when each App is made and when its compute is up.
    The compiler App's compute stays starting until the Explorer App exists, so only an install that makes them side
    by side finishes."""

    COMPILER, EXPLORER, AGENT = "cql-databricks-compiler", "cql-databricks-explorer", "mcp-cql-databricks"

    def __init__(self, refuse: str = ""):
        import threading
        self.lock, self.apps, self.events, self.refuse = threading.Lock(), {}, [], refuse
        self.api_client = self

    def do(self, method, path, body=None, **_):
        from databricks.sdk.errors import NotFound, PermissionDenied
        with self.lock:
            if method == "POST":
                if body["name"] == self.refuse:
                    raise PermissionDenied(f"no CAN CREATE APP for {body['name']}")
                self.apps[body["name"]] = 0
                self.events.append(("made", body["name"]))
                return {"name": body["name"]}
            name = path.rsplit("/", 1)[-1]
            if name not in self.apps:
                raise NotFound(path)
            self.apps[name] += 1
            waiting = name == self.COMPILER and self.EXPLORER not in self.apps
            state = "STARTING" if waiting or self.apps[name] < 3 else "ACTIVE"
            if state == "ACTIVE" and ("active", name) not in self.events:
                self.events.append(("active", name))
            return {"name": name, "service_principal_client_id": f"sp-{name}", "compute_status": {"state": state}}


def _app_specs() -> dict:
    declared = bundle.plan(bundle.load(ROOT), _variables(sandbox_name=""))
    return {key: declared.resolved("apps", key) for key in declared.resources["apps"]}


def _fast_polls(monkeypatch):
    import time as clock
    sleep = clock.sleep
    monkeypatch.setattr(bundle.time, "sleep", lambda _: sleep(0.001))


def test_the_compiler_app_is_made_beside_the_apps_that_name_it_and_those_one_after_the_other(monkeypatch):
    """DEPLOY-WORKSPACE-INSTALLER — the compiler App names no App, so it is made beside the Explorer App, which is made
    as soon as the compiler App exists. The agent App names the compiler App too, so it waits for the Explorer App."""
    _fast_polls(monkeypatch)
    api = _AppsUnderWay()
    principals = bundle.ensure_apps(api, _app_specs(), log=lambda _: None)
    assert principals == {"cql_databricks_compiler": f"sp-{api.COMPILER}", "cql_databricks_explorer": f"sp-{api.EXPLORER}",
                          "cql_databricks_agent": f"sp-{api.AGENT}"}
    order = api.events.index
    assert order(("made", api.COMPILER)) < order(("made", api.EXPLORER)) < order(("active", api.COMPILER))
    assert order(("active", api.EXPLORER)) < order(("made", api.AGENT))


def test_an_app_that_cannot_be_made_stops_the_apps_that_name_it(monkeypatch):
    """DEPLOY-WORKSPACE-INSTALLER — the failure of the App they wait for is raised, and no App that names it is made."""
    _fast_polls(monkeypatch)
    api = _AppsUnderWay(refuse=_AppsUnderWay.COMPILER)
    from databricks.sdk.errors import PermissionDenied
    with pytest.raises(PermissionDenied, match="no CAN CREATE APP"):
        bundle.ensure_apps(api, _app_specs(), log=lambda _: None)
    assert api.events == []
