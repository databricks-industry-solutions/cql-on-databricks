"""DEPLOY-WORKSPACE-INSTALLER — install a CQL on Databricks sandbox from a Databricks notebook, as its user.

``install(catalog=, sandbox_name=, warehouse=)`` takes the answers a sandbox needs (`DEPLOY-SANDBOX`), each optional.
``sandbox_name`` is None until it is answered, and ``""`` is a sandbox with no name, which keeps the plain schema
names.
It runs the preflight (`DEPLOY-PREFLIGHT`) first. A missing answer comes back as data with its choices, as
``scripts/install.sh --json`` prints it, and nothing is changed: whoever runs it asks the user to pick one, and runs it
again. A failed check comes back the same way. Otherwise it runs the deploy's steps, each the same code the laptop
deploy runs except where a notebook cannot (the bundle, `bundle.py`), in ``deploy.sh``'s order but for two overlaps that
save minutes of waiting on App compute: the example data loads beside the Apps' steps, and an App that names no other
App is made beside those that do (``bundle.ensure_apps``). It ends on the example measure's counts and the welcome
tour's link (`DEPLOY-FIRST-RUN`). Any other failure raises, naming the step.
Running it again with the same answers updates the install in place.

``uninstall(yes=)`` removes what ``install`` made (`DEPLOY-UNINSTALL`): without ``yes`` it only says what that is.
"""
from __future__ import annotations

import os
import random
import shutil
import subprocess
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from . import bundle as bundle_mod
from . import payload as payload_mod

#: DEPLOY-SANDBOX — the arguments ``install`` takes for a sandbox's answers, in the order it asks.
ANSWERS = ("catalog", "sandbox_name", "warehouse")


class InstallError(RuntimeError):
    """A step failed; the message names it and what to do."""


def _require_notebook() -> None:
    if not os.environ.get("DATABRICKS_RUNTIME_VERSION"):
        raise InstallError("run this in a Databricks notebook on serverless compute; on a laptop, run "
                           "scripts/install.sh from a checkout (INSTALL.md)")


def _context(payload: Path | None):
    """The workspace client, the payload copy on local disk, its version, and the bundle, with the deploy's modules
    importable."""
    _require_notebook()
    root = payload_mod.root(payload)
    release_version = payload_mod.version(root)
    work = payload_mod.workdir(root, release_version)
    payload_mod.prepare_imports(work, release_version)
    from databricks.sdk import WorkspaceClient
    return WorkspaceClient(), work, release_version, bundle_mod.load(work)


def answers_missing(report, *, catalog: str, sandbox_name: str | None, warehouse: str,
                    suggested: str) -> list[dict]:
    """Each answer not given, with the choices the workspace offers. Never one picked: the user picks."""
    missing = []
    if not catalog:
        missing.append({"answer": "catalog", "choices": report.catalogs,
                        "question": "Which catalog? You own or manage these."})
    if sandbox_name is None:
        missing.append({"answer": "sandbox_name", "choices": [suggested, ""],
                        "question": f"Optional: a name for your sandbox. It keeps the sandbox apart from any other "
                                    f"install in the catalog: every schema it makes starts with it, as "
                                    f"{suggested}_data. Confirm {suggested}, give another (lower-case letters, digits "
                                    f"and underscores, starting with a letter), or give \"\" for no name, which uses "
                                    f"the plain schema names (data, knowledge, ...) and works only where they are free "
                                    f"or yours."})
    if not warehouse:
        missing.append({"answer": "warehouse", "choices": [w["id"] for w in report.warehouses],
                        "names": {w["id"]: w["name"] for w in report.warehouses},
                        "question": "Which serverless SQL warehouse?"})
    return missing


def install_folder(sandbox_name: str) -> str:
    """The folder under ``~/.cql_databricks`` that holds an install's files: its sandbox's name, or ``_unnamed`` for a
    sandbox with no name, which no name can collide with because a name starts with a letter."""
    return sandbox_name or "_unnamed"


def _say_missing(missing: list[dict]) -> None:
    print("!!! Nothing was changed. Ask the user for each answer below, from its choices, then run install() again "
          "with every answer. Never pick one for the user.")
    for m in missing:
        names = m.get("names") or {}
        shown = ", ".join(f"{c} ({names[c]})" if c in names else (c or '"" (none)') for c in m["choices"]) \
            or "none found"
        print(f"    {m['answer']}: {m['question']} Choices: {shown}")


def _stage(work: Path, variables: dict, volume: str, release_version: str) -> None:
    """Stage the Apps' payloads, their descriptors, with the deploy's own staging script, as ``deploy.sh`` exports its
    inputs."""
    env = {**os.environ, "CQL_DATABRICKS_ARTIFACT_VOLUME": volume, "CQL_APP_VERSION": release_version,
           "PATH": f"{work / '.venv/bin'}{os.pathsep}{os.environ['PATH']}"}
    for name in ("uc_catalog", "explorer_catalog", "warehouse_id", "audience", "uc_schema"):
        env[f"BUNDLE_VAR_{name}"] = str(variables[name] or "")
    env["BUNDLE_VAR_genie_panel"] = str(variables["genie_panel"]).lower()
    done = subprocess.run(["bash", str(work / "scripts/deploy/stage-app.sh")], env=env, capture_output=True, text=True)
    if done.returncode:
        raise InstallError(f"scripts/deploy/stage-app.sh failed:\n{done.stdout[-2000:]}\n{done.stderr[-2000:]}")


def _upload_tree(workspace, local: Path, remote: str, *, sleep=time.sleep) -> int:
    """``local`` into the workspace folder ``remote``, replacing what an earlier install put there, file by file."""
    from databricks.sdk.errors import NotFound

    try:
        workspace.workspace.delete(remote, recursive=True)
    except NotFound:
        pass
    files = [p for p in local.rglob("*") if p.is_file()]
    for folder in sorted({str(Path(remote) / p.parent.relative_to(local)) for p in files}):
        workspace.workspace.mkdirs(folder)

    with ThreadPoolExecutor(4) as pool:
        list(pool.map(lambda p: _upload_file(workspace, f"{remote}/{p.relative_to(local)}", p.read_bytes(),
                                             sleep=sleep), files))
    return len(files)


#: The longest one file's upload waits out the workspace's rate limit before the install fails.
THROTTLE_WAIT_SECONDS = 300


def _upload_file(workspace, path: str, content: bytes, *, sleep) -> None:
    """One file, as a multipart upload like the CLI's, so a jar near the import API's 10 MB JSON limit fits.

    The SDK retries a rate-limited JSON call but not this one: it sends the upload's form fields as a dict, which it
    can't rewind, so it turns its retries off. A 429 is retried here instead, after the wait its ``Retry-After`` asks
    for, with up to a second of jitter so the parallel uploads don't come back together.
    """
    from databricks.sdk.errors import TooManyRequests
    from databricks.sdk.service.workspace import ImportFormat

    waited = 0.0
    while True:
        try:
            workspace.workspace.upload(path, content, format=ImportFormat.AUTO, overwrite=True)
            return
        except TooManyRequests as e:
            wait = (e.retry_after_secs or 1) + random.random()
            if waited + wait > THROTTLE_WAIT_SECONDS:
                raise InstallError(f"the workspace refused to take {path} for {waited:.0f} s because of too many "
                                   f"requests ({e}). Wait a few minutes, then install again.") from e
            sleep(wait)
            waited += wait


def _spark():
    from pyspark.sql import SparkSession
    spark = SparkSession.getActiveSession()
    if spark is None:
        raise InstallError("no Spark session: run this in a Databricks notebook")
    return spark


def install(catalog: str = "", sandbox_name: str | None = None, warehouse: str = "", *, plan: bool = False,
            payload: Path | None = None) -> dict:
    """DEPLOY-WORKSPACE-INSTALLER — see the module's docstring. Returns ``{"missing": [...]}``, ``{"failed": report}``,
    ``{"plan": [...]}``, or the installed sandbox: its counts, the seconds the first run took and the welcome link."""
    workspace, work, release_version, bundle = _context(payload)
    import first_run
    import install as cli_install
    import preflight

    apps = (bundle.get("resources") or {}).get("apps") or {}
    report = preflight.preflight(workspace, audience="sandbox", catalog=catalog, warehouse=warehouse,
                                 app_names=[a["name"] for a in apps.values()], sandbox_name=sandbox_name)
    missing = answers_missing(report, catalog=catalog, sandbox_name=sandbox_name, warehouse=warehouse,
                              suggested=cli_install.suggested_name(report.user))
    if missing:
        _say_missing(missing)
        return {"missing": missing}
    if sandbox_name and not cli_install.SANDBOX_NAME.match(sandbox_name):
        raise InstallError(f"the sandbox name {sandbox_name!r} must be lower-case letters, digits and underscores, "
                           f"starting with a letter (DEPLOY-SANDBOX)")
    print(preflight.render(report))
    if not report.ok:
        print("!!! A check failed, and nothing was changed. Show the user each failed check and its note for the "
              "workspace admin.")
        return {"failed": report.to_dict()}
    if plan:
        print(f"==> plan: a sandbox of CQL on Databricks {release_version} in catalog {catalog}, sandbox "
              f"{sandbox_name or '(no name)'}, warehouse {warehouse}")
        for line in cli_install.PLAN["sandbox"]:
            print(f"    - {line}")
        print("    Nothing was changed. Run again without plan=True to install.")
        return {"plan": cli_install.PLAN["sandbox"]}
    return _deploy(workspace, work, release_version, bundle, user=report.user, catalog=catalog,
                   sandbox_name=sandbox_name, warehouse=warehouse, first_run=first_run)


def _deploy(workspace, work: Path, release_version: str, bundle: dict, *, user: str, catalog: str, sandbox_name: str,
            warehouse: str, first_run) -> dict:
    variables = bundle_mod.sandbox_variables(bundle, user=user, catalog=catalog, sandbox_name=sandbox_name,
                                             warehouse=warehouse, version=release_version)
    plan = bundle_mod.plan(bundle, variables)
    volume = f"/Volumes/{variables['uc_catalog']}/{variables['uc_schema']}/{variables['runtime_volume']}"
    files_root = f"/Workspace/Users/{user}/.cql_databricks/{install_folder(sandbox_name)}/files"
    release = work / "build/release"
    app_names = {key: plan.resolved("apps", key)["name"] for key in plan.resources["apps"]}
    started = time.monotonic()
    steps = [0]

    def step(title: str) -> None:
        steps[0] += 1
        print(f"==> [{steps[0]}/13] {title} ({time.monotonic() - started:.0f} s)", flush=True)

    step("stage each App's payload from the release (SVC-PACKAGING)")
    _stage(work, variables, volume, release_version)
    step("the schemas and Volumes, with their grants (SVC-CATALOG-LAYOUT, DEPLOY-DEFAULT-ENVIRONMENT)")
    for key in plan.resources["schemas"]:
        bundle_mod.ensure_schema(workspace, plan.resolved("schemas", key))
    for key in plan.resources["volumes"]:
        bundle_mod.ensure_volume(workspace, plan.resolved("volumes", key))
    # DEPLOY-WORKSPACE-INSTALLER — the example data needs only the schemas and Volumes above and Spark as the user, and
    # making the Apps waits minutes for their compute, so the data loads beside steps 3 to 11. Leaving the block waits
    # for the load even when a step fails, so a failed install never leaves it writing under a second attempt.
    provision = payload_mod.load_script(work, "scripts/deploy/provision-examples.py", "provision_examples")
    spark = _spark()
    with ThreadPoolExecutor(1, thread_name_prefix="cql-example-data") as background:
        print("==> the example data loads beside steps 3 to 11, as you (DEPLOY-DEFAULT-ENVIRONMENT)", flush=True)
        example_data = background.submit(provision.provision, spark, workspace.files, catalog=variables["uc_catalog"],
                                         examples=work / "examples", sandbox_name=sandbox_name)
        _deploy_apps(workspace, work, plan, variables, app_names, files_root, volume, release, release_version, step)
        step("the example data, loaded beside steps 3 to 11 (DEPLOY-DEFAULT-ENVIRONMENT)")
        name, counts = example_data.result()
    print(f"    {name}: {', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    step("run one example measure, as you (DEPLOY-FIRST-RUN)")
    measure, seconds = first_run.run_measure(workspace, catalog=variables["uc_catalog"],
                                             warehouse=warehouse,
                                             compiler_app=app_names["cql_databricks_compiler"], sign_in="notebook")
    for line in first_run.summary(measure, seconds):
        print(line)
    welcome = first_run.welcome_url(workspace.apps.get(app_names["cql_databricks_explorer"]).url or "")
    print(f"==> Open the welcome tour: {welcome}")
    shutil.rmtree(work, ignore_errors=True)
    return {"installed": release_version, "sandbox_name": sandbox_name, "catalog": catalog, "environment": name,
            "counts": measure, "seconds": round(seconds), "welcome": welcome}


def _deploy_apps(workspace, work: Path, plan, variables: dict, app_names: dict, files_root: str, volume: str,
                 release: Path, release_version: str, step) -> None:
    """Steps 3 to 11: the Apps and the Job, their files, the runtime Volume and base environment, the grants, the
    example notebooks, the Apps started, and the skills."""
    import app_grants
    import base_environment
    import check_app_user_authorization
    import publish_examples
    import publish_skills
    import runtime_artifacts

    step("the three Apps and the maintenance Job (APP-PER-FEATURE, RUN-CLIENT-MAINTENANCE)")
    specs = {key: plan.resolved("apps", key) for key in plan.resources["apps"]}
    plan.principals.update(bundle_mod.ensure_apps(workspace, specs))
    for key in plan.resources.get("jobs") or {}:
        bundle_mod.ensure_job(workspace, plan.resolved("jobs", key), files_root=files_root)
    step("upload the Apps' sources and the Job's script to your workspace folder")
    ws_root = files_root.removeprefix("/Workspace")
    for key in plan.resources["apps"]:
        rel = plan.resources["apps"][key]["source_code_path"].removeprefix("./")
        n = _upload_tree(workspace, work / rel, f"{ws_root}/{rel}")
        print(f"    {app_names[key]}: {n} files")
    _upload_tree(workspace, work / "scripts/jobs", f"{ws_root}/scripts/jobs")
    step("fill the runtime Volume from the release (SVC-PACKAGING)")
    runtime_artifacts.populate(workspace, release=release, volume=volume, version=release_version)
    step("publish the base environment that carries the client wheel (DEPLOY-BASE-ENVIRONMENT)")
    base_environment.publish(workspace, volume=volume, version=release_version,
                             default=str(variables["default_base_environment"]).lower() == "true")
    step("grant each App's service principal its access (DEPLOY-APP-GRANTS)")
    app_grants.run(workspace, catalog=variables["uc_catalog"], explorer_catalog=variables["explorer_catalog"],
                   audience="sandbox", explorer_app=app_names["cql_databricks_explorer"],
                   agent_app=app_names["cql_databricks_agent"])
    for key in plan.resources["schemas"]:
        bundle_mod.ensure_schema(workspace, plan.resolved("schemas", key), later=False)
    step("publish the example notebooks to /Shared (SVC-EXAMPLE-NOTEBOOKS)")
    publish_examples.publish(workspace, work / "examples")
    step("start every App on its payload (DEPLOY-APP-USER-AUTHORIZATION)")
    with ThreadPoolExecutor(len(app_names)) as pool:
        list(pool.map(lambda key: bundle_mod.start_and_deploy(
            workspace, app_names[key], f"{files_root}/{plan.resources['apps'][key]['source_code_path'][2:]}"),
            app_names))
    step("every App acts as the signed-in user (DEPLOY-APP-USER-AUTHORIZATION)")
    problems = check_app_user_authorization.check(
        workspace, [app_names["cql_databricks_explorer"], app_names["cql_databricks_agent"]])
    if problems:
        raise InstallError("; ".join(problems) + ". Ask your workspace admin to turn on user authorization for "
                           "Databricks Apps, then install again (SEC-OBO).")
    step("publish every skill to your own Genie Code skills folder (DEPLOY-AGENT-SKILLS, DEPLOY-SANDBOX)")
    publish_skills.publish_own(workspace)


def uninstall(sandbox_name: str | None = None, catalog: str = "", *, yes: bool = False,
              payload: Path | None = None) -> dict:
    """DEPLOY-UNINSTALL — what ``install`` made with these answers, removed with ``yes``; else only listed."""
    workspace, work, release_version, bundle = _context(payload)
    import uninstall as cli_uninstall

    if sandbox_name is None or not catalog:
        raise InstallError('uninstall needs the sandbox_name the install used ("" for none) and its catalog')
    user = workspace.current_user.me().user_name
    if not sandbox_name:
        # DEPLOY-SANDBOX — with no name the schemas below have the plain names a shared deploy uses, and this removes
        # them by name, so it first refuses any that are not this install's own, as the install's preflight did.
        import preflight
        owned = preflight.check_schema_names(workspace, user, catalog, preflight.own_environments(""))
        if owned.ok is not True:
            raise InstallError(f"nothing was removed: {owned.detail}")
    variables = bundle_mod.sandbox_variables(bundle, user=user, catalog=catalog, sandbox_name=sandbox_name,
                                             warehouse="", version=release_version)
    plan = bundle_mod.plan(bundle, variables)
    listed = cli_uninstall.plan(workspace, audience="sandbox", catalog=catalog)
    print(cli_uninstall.render(listed))
    if not yes:
        print("    Nothing was changed. Run uninstall(..., yes=True) to remove it.")
        return {"removes": listed.removes, "keeps": listed.keeps}

    def destroy() -> None:
        """What the bundle would destroy: the Apps, the Job, the schemas with their Volumes and tables, and the copy
        of the files in the user's workspace folder."""
        from databricks.sdk.errors import NotFound

        for key in plan.resources["apps"]:
            name = plan.resolved("apps", key)["name"]
            try:
                workspace.api_client.do("DELETE", f"/api/2.0/apps/{name}")
                print(f"    App {name}: removed")
            except NotFound:
                print(f"    App {name}: already gone")
        for key in plan.resources.get("jobs") or {}:
            name = plan.resolved("jobs", key)["name"]
            for job in workspace.api_client.do("GET", "/api/2.1/jobs/list", query={"name": name}).get("jobs") or []:
                workspace.api_client.do("POST", "/api/2.1/jobs/delete", body={"job_id": job["job_id"]})
                print(f"    Job {name}: removed")
        for key in plan.resources["schemas"]:
            spec = plan.resolved("schemas", key)
            full = f"{spec['catalog_name']}.{spec['name']}"
            try:
                workspace.schemas.delete(full, force=True)
                print(f"    schema {full}: removed")
            except NotFound:
                print(f"    schema {full}: already gone")
        root = f"/Users/{user}/.cql_databricks"
        try:
            workspace.workspace.delete(f"{root}/{install_folder(sandbox_name)}", recursive=True)
        except NotFound:
            pass
        try:  # the folder goes with its last sandbox
            if not list(workspace.workspace.list(root)):
                workspace.workspace.delete(root)
        except NotFound:
            pass

    from cql_databricks.data_bindings.runner import spark_runner

    done = cli_uninstall.uninstall(workspace, spark_runner(_spark()), destroy, audience="sandbox", catalog=catalog)
    for line in done:
        print(f"    {line}")
    shutil.rmtree(work, ignore_errors=True)
    return {"removed": done}
