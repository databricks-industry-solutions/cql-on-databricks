"""DEPLOY-WORKSPACE-INSTALLER, SVC-DEPLOY-BUNDLE — the bundle's resources, read from the one ``databricks.yml`` the release
carries, and made through the Databricks SDK as the notebook's user.

A notebook cannot run ``databricks bundle deploy``: the CLI signs in only with a profile or a token, and a notebook has
neither. So the installer reads the same resource definitions the bundle deploys and makes each one by name: the
schemas and Volumes with their grants, the three Apps with their resources and user scopes, and the maintenance Job.
It fills in ``${var.*}`` from the sandbox's answers over the bundle's defaults, and ``${resources.*}`` from the objects it
made. A key, a resource kind or a reference it does not know stops it, naming it, so a change to ``databricks.yml`` the
installer cannot follow fails its tests instead of deploying something else.
"""
from __future__ import annotations

import json
import re
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable

#: The keys each resource kind may carry. Anything else stops the install (see the module's docstring).
KEYS = {
    "schemas": {"catalog_name", "name", "comment", "grants"},
    "volumes": {"catalog_name", "schema_name", "name", "volume_type", "comment", "grants"},
    "apps": {"name", "description", "source_code_path", "user_api_scopes", "permissions", "resources"},
    "jobs": {"name", "description", "run_as", "max_concurrent_runs", "queue", "performance_target", "schedule",
             "environments", "tasks"},
}
_REF = re.compile(r"\$\{([^}]+)\}")


class BundleError(Exception):
    """``databricks.yml`` holds something the installer does not make; the message names it."""


def load(root: Path) -> dict:
    import yaml
    return yaml.safe_load((root / "databricks.yml").read_text())


def sandbox_variables(bundle: dict, *, user: str, catalog: str, sandbox_name: str, warehouse: str,
                      version: str) -> dict[str, Any]:
    """DEPLOY-SANDBOX — every variable: the bundle's defaults, with a sandbox's answers over them, as
    ``scripts/deploy/install.py`` writes them into ``databricks.local.yml``. Then every ``${var.*}`` is filled in."""
    values = {k: (v or {}).get("default") for k, v in (bundle.get("variables") or {}).items()}
    values.update(audience="sandbox", sandbox_name=sandbox_name,
                  schema_prefix=f"{sandbox_name}_" if sandbox_name else "", uc_catalog=catalog,
                  warehouse_id=warehouse, environment_readers=user, run_log_readers=user,
                  maintenance_run_as={"user_name": user}, client_wheel_version=version)
    for _ in range(len(values) + 1):
        changed = False
        for k, v in values.items():
            filled = fill(v, lambda ref: _var(values, ref))
            changed |= filled != v
            values[k] = filled
        if not changed:
            return values
    raise BundleError("the bundle's variables refer to each other in a cycle")


def _var(values: dict, ref: str):
    if not ref.startswith("var."):
        raise BundleError(f"a variable's default refers to ${{{ref}}}; only ${{var.*}} is filled in a default")
    name = ref[4:]
    if name not in values:
        raise BundleError(f"${{{ref}}} names no variable of the bundle")
    return values[name]


def fill(value, lookup: Callable[[str], Any]):
    """``value`` with every ``${...}`` replaced by ``lookup``. A string that is one reference takes its value's type."""
    if isinstance(value, dict):
        return {k: fill(v, lookup) for k, v in value.items()}
    if isinstance(value, list):
        return [fill(v, lookup) for v in value]
    if not isinstance(value, str) or "${" not in value:
        return value
    whole = _REF.fullmatch(value)
    if whole:
        return lookup(whole[1])
    return _REF.sub(lambda m: str(lookup(m[1])), value)


@dataclass
class Plan:
    """The resolved resources, in the order the installer makes them, and what it learned making them."""

    variables: dict[str, Any]
    resources: dict[str, dict[str, dict]]
    principals: dict[str, str] = field(default_factory=dict)

    def lookup(self, ref: str):
        if ref.startswith("var."):
            return _var(self.variables, ref)
        parts = ref.split(".")
        if len(parts) != 4 or parts[0] != "resources":
            raise BundleError(f"${{{ref}}} is not a reference the installer fills in")
        _, kind, key, attr = parts
        spec = (self.resources.get(kind) or {}).get(key)
        if spec is None:
            raise BundleError(f"${{{ref}}} names no {kind} resource {key!r}")
        if kind == "schemas" and attr == "name":
            return fill(spec["name"], self.lookup)
        if kind == "apps" and attr == "name":
            return fill(spec["name"], self.lookup)
        if kind == "volumes" and attr == "id":
            v = fill({k: spec[k] for k in ("catalog_name", "schema_name", "name")}, self.lookup)
            return f"{v['catalog_name']}.{v['schema_name']}.{v['name']}"
        if kind == "apps" and attr == "service_principal_client_id":
            # Not known before the App is made: left as it is, so a grant to it waits (``ensure_schema``).
            return self.principals.get(key, "${" + ref + "}")
        raise BundleError(f"${{{ref}}} is not a reference the installer fills in")

    def resolved(self, kind: str, key: str) -> dict:
        return fill(self.resources[kind][key], self.lookup)


def plan(bundle: dict, variables: dict[str, Any]) -> Plan:
    """The bundle's resources, checked: only the kinds and keys the installer makes."""
    resources = bundle.get("resources") or {}
    unknown = sorted(set(resources) - set(KEYS))
    if unknown:
        raise BundleError(f"databricks.yml declares resources the installer does not make: {', '.join(unknown)}")
    for kind, items in resources.items():
        for key, spec in items.items():
            extra = sorted(set(spec) - KEYS[kind])
            if extra:
                raise BundleError(f"{kind}.{key} has keys the installer does not make: {', '.join(extra)}")
    return Plan(variables=variables, resources=resources)


# --------------------------------------------------------------------------------------------- making them


def _grants(workspace, securable: str, full_name: str, grants: list[dict], *, skip: Callable[[dict], bool]) -> None:
    """Make ``grants`` the whole grant list on the securable, as a bundle does for a resource that declares grants: add
    each declared privilege and remove any other a principal holds there. A resource that declares none is not touched,
    as a bundle leaves it: the Apps platform grants an App's principal what its declared resources need there. While a grant ``skip`` accepts waits (its principal is not known yet), nothing
    is removed; the later call that makes it removes the rest."""
    from databricks.sdk.service.catalog import PermissionsChange, Privilege

    pending = any(skip(g) for g in grants)
    declared: dict[str, set[str]] = {}
    for g in grants:
        if not skip(g):
            declared.setdefault(g["principal"], set()).update(g["privileges"])
    held = {a.principal: {getattr(p, "value", p) for p in (a.privileges or [])}
            for a in (workspace.grants.get(securable, full_name).privilege_assignments or [])}
    changes = []
    for principal, privileges in declared.items():
        add = sorted(privileges - held.get(principal, set()))
        if add:
            changes.append(PermissionsChange(principal=principal, add=[Privilege(a) for a in add]))
    for principal, privileges in ({} if pending else held).items():
        remove = sorted(privileges - declared.get(principal, set()))
        if remove:
            changes.append(PermissionsChange(principal=principal, remove=[Privilege(r) for r in remove]))
    if changes:
        workspace.grants.update(securable, full_name, changes=changes)


def ensure_schema(workspace, spec: dict, *, later: bool = True, log=print) -> str:
    """The schema, made when it is missing, and its grants. With ``later`` a grant to an App's principal waits."""
    from databricks.sdk.errors import NotFound

    full = f"{spec['catalog_name']}.{spec['name']}"
    try:
        workspace.schemas.get(full)
    except NotFound:
        workspace.schemas.create(name=spec["name"], catalog_name=spec["catalog_name"], comment=spec.get("comment"))
        log(f"    created schema {full}")
    if "grants" in spec:
        _grants(workspace, "schema", full, spec["grants"], skip=lambda g: later and "${" in str(g["principal"]))
    return full


def ensure_volume(workspace, spec: dict, log=print) -> str:
    from databricks.sdk.errors import NotFound
    from databricks.sdk.service.catalog import VolumeType

    full = f"{spec['catalog_name']}.{spec['schema_name']}.{spec['name']}"
    try:
        workspace.volumes.read(full)
    except NotFound:
        workspace.volumes.create(catalog_name=spec["catalog_name"], schema_name=spec["schema_name"], name=spec["name"],
                                 volume_type=VolumeType(spec.get("volume_type", "MANAGED")), comment=spec.get("comment"))
        log(f"    created volume {full}")
    if "grants" in spec:
        _grants(workspace, "volume", full, spec["grants"], skip=lambda g: False)
    return full


def app_body(spec: dict) -> dict:
    """The Apps API body for an App resource. A sandbox has no group, so a permission without one is dropped, as the
    bundle drops it; one with a group stops the install (`DEPLOY-SANDBOX`)."""
    for p in spec.get("permissions") or []:
        if any(p.get(k) for k in ("group_name", "user_name", "service_principal_name")):
            raise BundleError(f"the App {spec['name']} grants {p}, and a sandbox grants nobody (DEPLOY-SANDBOX)")
    body = {"name": spec["name"], "description": spec.get("description", "")}
    if spec.get("resources"):
        body["resources"] = spec["resources"]
    if spec.get("user_api_scopes"):
        body["user_api_scopes"] = spec["user_api_scopes"]
    return body


def _compute(app: dict) -> str:
    return (app.get("compute_status") or {}).get("state") or ""


def _delete_app(workspace, name: str, log) -> None:
    """Delete the App and wait until its name is free."""
    from databricks.sdk.errors import NotFound

    workspace.api_client.do("DELETE", f"/api/2.0/apps/{name}")
    started = time.monotonic()
    while True:
        try:
            workspace.api_client.do("GET", f"/api/2.0/apps/{name}")
        except NotFound:
            log(f"    deleted App {name}")
            return
        if time.monotonic() - started > 600:
            raise TimeoutError(f"the App {name} is still being deleted after 600 s")
        time.sleep(10)


def ensure_app(workspace, spec: dict, log=print) -> str:
    """The App, made or updated in place, with its compute settled before the next App is made: two Apps that name the
    same App as a resource, made at once, can fail with ``RESOURCE_CONFLICT``, and an App whose compute failed must be
    deleted and made again, as the platform says. One that failed so, now or before, is replaced once. Returns its
    service principal's client ID."""
    from databricks.sdk.errors import NotFound

    api, body, name = workspace.api_client, app_body(spec), spec["name"]
    try:
        existing = api.do("GET", f"/api/2.0/apps/{name}")
    except NotFound:
        existing = None
    if existing:
        # An App is updated only while its compute is ACTIVE or STOPPED.
        existing = wait_for_app(workspace, name, lambda a: _compute(a) in ("ACTIVE", "STOPPED", "ERROR"), 900, log)
    if existing and _compute(existing) == "ERROR":
        log(f"    App {name}'s compute failed before: {(existing.get('compute_status') or {}).get('message')}")
        _delete_app(workspace, name, log)
        existing = None
    for attempt in (1, 2):
        if existing:
            api.do("PATCH", f"/api/2.0/apps/{name}", body=body)
            log(f"    updated App {name}")
        else:
            api.do("POST", "/api/2.0/apps", body=body)
            log(f"    created App {name}")
        app = wait_for_app(workspace, name, lambda a: _compute(a) in ("ACTIVE", "STOPPED", "ERROR"), 900, log)
        if _compute(app) != "ERROR":
            return app["service_principal_client_id"]
        message = (app.get("compute_status") or {}).get("message") or ""
        if attempt == 2 or "RESOURCE_CONFLICT" not in message:
            raise RuntimeError(f"the App {name}'s compute failed: {message}")
        log(f"    App {name}'s compute failed on a conflict, so it is made again: {message[:160]}")
        _delete_app(workspace, name, log)
        existing = None
    raise AssertionError("unreachable")


def named_apps(spec: dict) -> list[str]:
    """The Apps an App names as resources (``app`` resources), by name."""
    return [r["app"]["name"] for r in spec.get("resources") or [] if "app" in r]


def ensure_apps(workspace, specs: dict[str, dict], log=print) -> dict[str, str]:
    """Every App in ``specs``, made or updated by ``ensure_app``, and each one's service principal's client ID by key.

    Making an App waits minutes for its compute, so the Apps are made side by side where that is safe. The Apps that
    name another App as a resource are made one after the other, in order, because two that name the same App, made at
    once, conflict (``ensure_app``). An App that names none is made beside them, and an App is made only once each App
    it names exists.
    """
    from concurrent.futures import ThreadPoolExecutor

    alone = [key for key, spec in specs.items() if not named_apps(spec)]
    naming = [key for key, spec in specs.items() if named_apps(spec)]
    principals = {}
    with ThreadPoolExecutor(max(len(alone), 1), thread_name_prefix="cql-app") as pool:
        made = {specs[key]["name"]: pool.submit(ensure_app, workspace, specs[key], log) for key in alone}
        for key in naming:
            for name in named_apps(specs[key]):
                _wait_until_made(workspace, name, made.get(name))
            principals[key] = ensure_app(workspace, specs[key], log)
        for key in alone:
            principals[key] = made[specs[key]["name"]].result()
    return {key: principals[key] for key in specs}


def _wait_until_made(workspace, name: str, making, cap: int = 900, every: float = 2) -> None:
    """Return once the App ``name`` exists. ``making`` is the future of the call making it, when this install makes it:
    its failure is raised here rather than waited out."""
    from databricks.sdk.errors import NotFound

    started = time.monotonic()
    while True:
        try:
            workspace.api_client.do("GET", f"/api/2.0/apps/{name}")
            return
        except NotFound:
            pass
        if making is not None and making.done():
            making.result()
            raise RuntimeError(f"the App {name} was made, and then not found")
        if time.monotonic() - started > cap:
            raise TimeoutError(f"the App {name} does not exist after {cap} s")
        time.sleep(every)


def wait_for_app(workspace, name: str, done: Callable[[dict], Any], cap: int, log=print, every: int = 10) -> dict:
    started = time.monotonic()
    while True:
        app = workspace.api_client.do("GET", f"/api/2.0/apps/{name}")
        if done(app):
            return app
        if time.monotonic() - started > cap:
            raise TimeoutError(f"the App {name} is not ready after {cap} s: {json.dumps(app.get('compute_status'))}")
        time.sleep(every)


def start_and_deploy(workspace, name: str, source: str, log=print) -> None:
    """Start the App's compute when it is stopped, then deploy ``source`` (a workspace folder) to it and wait until it
    runs, as ``databricks bundle run`` does."""
    api = workspace.api_client
    state = lambda a: (a.get("compute_status") or {}).get("state")  # noqa: E731
    app = wait_for_app(workspace, name, lambda a: state(a) in ("ACTIVE", "STOPPED", "ERROR"), 900, log)
    if state(app) == "STOPPED":
        api.do("POST", f"/api/2.0/apps/{name}/start")
        app = wait_for_app(workspace, name, lambda a: state(a) in ("ACTIVE", "ERROR"), 900, log)
    if state(app) != "ACTIVE":
        raise RuntimeError(f"the App {name}'s compute is {state(app)}: {(app.get('compute_status') or {}).get('message')}")
    deployment = api.do("POST", f"/api/2.0/apps/{name}/deployments", body={"source_code_path": source, "mode": "SNAPSHOT"})
    started = time.monotonic()
    while True:
        d = api.do("GET", f"/api/2.0/apps/{name}/deployments/{deployment['deployment_id']}")
        status = (d.get("status") or {})
        if status.get("state") == "SUCCEEDED":
            log(f"    {name}: {status.get('message') or 'deployed'}")
            return
        if status.get("state") in ("FAILED", "CANCELLED"):
            raise RuntimeError(f"the App {name}'s deployment {status.get('state')}: {status.get('message')}")
        if time.monotonic() - started > 900:
            raise TimeoutError(f"the App {name}'s deployment has not finished after 900 s")
        time.sleep(10)


def ensure_job(workspace, spec: dict, *, files_root: str, log=print) -> int:
    """The Job, made or reset to ``spec`` by name. A task's relative ``python_file`` is the copy under ``files_root``,
    as a bundle's files are."""
    settings = json.loads(json.dumps(spec))
    for task in settings.get("tasks") or []:
        python = task.get("spark_python_task") or {}
        if str(python.get("python_file", "")).startswith("./"):
            python["python_file"] = f"{files_root}/{python['python_file'][2:]}"
    api = workspace.api_client
    found = [j for j in (api.do("GET", "/api/2.1/jobs/list", query={"name": spec["name"]}).get("jobs") or [])]
    if len(found) > 1:
        raise BundleError(f"{len(found)} Jobs are named {spec['name']}; remove all but one")
    if found:
        api.do("POST", "/api/2.1/jobs/reset", body={"job_id": found[0]["job_id"], "new_settings": settings})
        log(f"    updated Job {spec['name']}")
        return found[0]["job_id"]
    created = api.do("POST", "/api/2.1/jobs/create", body=settings)
    log(f"    created Job {spec['name']}")
    return created["job_id"]
