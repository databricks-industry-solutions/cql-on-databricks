"""DEPLOY-APP-GRANTS / SVC-PACKAGING — the deployed App's requirements.txt must cover pyproject.toml.

`pyproject.toml` and `deploy/requirements.txt` are TWO declarations of ONE dependency set: the first is
what local dev installs, the second is what the Databricks App container installs. Nothing makes them
agree, and drift between them is invisible locally (a developer's venv already has the package) and fatal
in the deployed App: a missing `cql_databricks` (`SVC-PACKAGING`), for example, crashes the first measure run
from the deployed Explorer.

It compares NAMES only, not version specifiers: the deploy file legitimately pins tighter floors than
pyproject (`databricks-sdk>=0.122`) and names one dependency as a UC-volume wheel path rather than a PyPI
requirement, and neither of those is drift.
"""
from __future__ import annotations

import re
import tomllib
from pathlib import Path

import pytest

def _repo_root() -> Path:
    """Anchored on a marker, not a parent count. These paths moved twice in the restructure."""
    for candidate in Path(__file__).resolve().parents:
        if (candidate / "settings.gradle").is_file():
            return candidate
    raise RuntimeError("repository root not found")


# This guard deliberately spans several directories, and that is the point of it: the dependency
# DECLARATIONS live with the distributions each App runs, and the deployed install list lives with the
# App that ships it. They are statements of one dependency set, in different layers, and drift between them
# is a ModuleNotFoundError in the deployed App that local dev never sees. One App per feature since
# APP-PER-FEATURE, so one requirements file per App, each checked against what that App runs.
_ROOT = _repo_root()
_EXPLORER_ROOT = _ROOT / "explorer" / "server"
_COMMON = _ROOT / "common" / "pyproject.toml"
#: BUILD-TAXONOMY — the agent's components; stage-app.sh installs all three into each App that serves the agent.
_AGENT = ("service", "server", "skills")

#: App -> (its requirements.txt, the pyprojects of the distributions it runs).
APPS = {
    # APP-EXPLORER-HOST — the Explorer App runs the Explorer's server, every module's routes included.
    "explorer": (_EXPLORER_ROOT / "deploy" / "requirements.txt", (_EXPLORER_ROOT / "pyproject.toml", _COMMON)),
    "agent": (_ROOT / "agent" / "server" / "deploy" / "requirements.txt",
              tuple(_ROOT / "agent" / c / "pyproject.toml" for c in _AGENT) + (_COMMON,)),
}

# Base dependencies an App deliberately does NOT pip install. `local_env.load_local_env()` imports
# dotenv only when a local `.env` exists (SVC-LOCAL-CONFIG-BUNDLE); a deployed App has no checkout and gets
# its env injected by the platform, so the import is never reached there.
_NOT_DEPLOYED = {"python-dotenv",
                 # COMMON-LIBRARY. stage-app.sh copies its package into each App as SOURCE, so pip
                 # never installs it.
                 "cql-databricks-common",
                 # APP-EXPLORER-HOST — the Explorer's server, staged into the Explorer App as SOURCE as common is.
                 "cql-databricks-explorer",
                 # The agent, staged into the payload: its server declares cql-databricks-common, which pip
                 # in an App cannot resolve (not on PyPI).
                 "cql-databricks-agent-service", "cql-databricks-agent-server", "cql-databricks-agent-skills"}


def _normalize(name: str) -> str:
    """PEP 503 name normalization — `cql_databricks` and `cql_databricks` are the same project."""
    return re.sub(r"[-_.]+", "-", name).lower()


def _pyproject_base_dependencies(pyprojects) -> set[str]:
    specs = [spec for pyproject in pyprojects
             for spec in tomllib.loads(pyproject.read_text())["project"]["dependencies"]]
    names = set()
    for spec in specs:
        # Strip extras and any version specifier: `uvicorn[standard]>=0.30` -> `uvicorn`.
        names.add(_normalize(re.split(r"[\[<>=!~;]", spec, maxsplit=1)[0].strip()))
    return names


def _requirements_names(requirements: Path) -> set[str]:
    names = set()
    for raw in requirements.read_text().splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line.endswith(".whl"):
            # A wheel path (SVC-PACKAGING): the project name is the filename's first `-`-separated field.
            names.add(_normalize(Path(line).name.split("-")[0]))
            continue
        names.add(_normalize(re.split(r"[\[<>=!~;]", line, maxsplit=1)[0].strip()))
    return names


def _bundle_text() -> str:
    return (_ROOT / "databricks.yml").read_text()


@pytest.mark.parametrize("app", sorted(APPS))
def test_every_base_dependency_is_deployed(app):
    requirements, pyprojects = APPS[app]
    missing = _pyproject_base_dependencies(pyprojects) - _requirements_names(requirements) - {
        _normalize(n) for n in _NOT_DEPLOYED}
    assert not missing, (
        f"{requirements} is missing {sorted(missing)}, declared as base dependencies of what the {app} "
        "App runs. The App container installs ONLY requirements.txt, so this is a ModuleNotFoundError "
        "in the deployed App that local dev cannot see.")


def test_the_agent_app_stages_the_agent_not_its_wheel():
    """The agent server's `cql-databricks-common` dependency is not on PyPI, so pip in the App fails on it."""
    names = _requirements_names(APPS["agent"][0])
    assert not {n for n in names if n.startswith("cql-databricks-agent")}, names
    stage = (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    build = (_ROOT / "scripts" / "release" / "build.sh").read_text()
    assert 'stage_agent "$out_agent"' in stage
    # DEPLOY-RELEASE-ARTIFACTS — staging installs the release's wheel of each component, which the release build makes.
    assert '"$release"/wheels/cql_databricks_agent_*.whl' in stage
    for component in _AGENT:
        assert f'"$here/agent/{component}"' in build, component


def test_the_explorer_app_runs_without_the_agent():
    """APP-GENIE-PANEL — the Explorer reaches Genie One, which reaches the agent's App; the Explorer App runs none of the agent."""
    stage = (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    assert 'stage_agent "$out_explorer"' not in stage
    names = _requirements_names(APPS["explorer"][0])
    assert not {n for n in names if n.startswith("cql-databricks-agent") or n in ("fastmcp", "openai")}, names
    source = _EXPLORER_ROOT / "src" / "cql_databricks_explorer"
    importers = [p for p in source.rglob("*.py")
                 if "tests" not in p.relative_to(source).parts and "cql_databricks.agent" in p.read_text()]
    assert importers == [], importers


def test_volume_wheel_placeholder_is_substituted_at_stage_time():
    """SVC-PACKAGING — the committed file carries the placeholder; stage-app.sh bakes the real path.

    A literal `/Volumes/...` here would hard-code one workspace's catalog into source. A placeholder that
    nothing substitutes would fail the App's pip install — hence the staging guard this asserts exists.
    """
    for requirements, _ in APPS.values():
        _assert_placeholder_relative(requirements.read_text())
    stage = (_repo_root() / "scripts" / "deploy" / "stage-app.sh").read_text()
    for token in ("CQL_DATABRICKS_ARTIFACT_VOLUME", "CQL_SPARK_CLIENT_VERSION"):
        assert token in stage, f"scripts/deploy/stage-app.sh must substitute __{token}__ into the staged requirements.txt"
    assert "requirements.txt" in stage


def _assert_placeholder_relative(text: str) -> None:
    assert ("__CQL_DATABRICKS_ARTIFACT_VOLUME__/wheels/"
            "cql_databricks-__CQL_SPARK_CLIENT_VERSION__-py3-none-any.whl") in text, (
        "the cql-databricks wheel line must stay placeholder-relative in source, in BOTH the volume "
        "path and the version (SVC-PACKAGING, SVC-WHEEL-VERSION)")


def test_no_wheel_version_is_hard_coded_in_this_repo():
    """SVC-WHEEL-VERSION — the wheel filenames' versions live in the pyprojects that build them.

    A literal `cql_databricks-0.0.0` / `cql_databricks-0.3.0` anywhere here is a second declaration
    of a number another package owns; that drift is what fails the deploy at the guard in
    `deploy-runtime-artifacts.sh` step [d]. Sources read the version or glob for it.
    """
    pattern = re.compile(r"(cql_databricks|cql_databricks)-\d+\.\d+\.\d+")
    offenders = []
    for path in (_repo_root() / "scripts").rglob("*.sh"):
        offenders += [f"{path.name}: {m.group(0)}" for m in pattern.finditer(path.read_text())]
    for path in (p for root in (_ROOT / "common" / "src", _EXPLORER_ROOT / "src") for p in root.rglob("*.py")):
        if path.name == "test_deploy_requirements.py":
            continue
        offenders += [f"{path.name}: {m.group(0)}" for m in pattern.finditer(path.read_text())]
    for requirements, _ in APPS.values():
        offenders += [f"{requirements}: {m.group(0)}" for m in pattern.finditer(requirements.read_text())]
    assert not offenders, (
        f"version-pinned wheel filenames found: {offenders} — read the version from the package's "
        "pyproject.toml or resolve the wheel by glob (SVC-WHEEL-VERSION)")


def test_the_bundle_makes_the_default_environments_schemas_and_their_grants():
    """DEPLOY-DEFAULT-ENVIRONMENT, DEPLOY-APP-GRANTS, DATA-ENVIRONMENT-LAYOUT, RUN-CLIENT-DRAFT-RESULTS, DEPLOY-SANDBOX —
    every schema of the layout is a bundle resource in uc_catalog, after schema_prefix, with its comment; the users
    read data, knowledge and results and create tables in draft_results; no App principal is granted, since the Apps
    read as the user; there is no store schema."""
    import yaml
    from shipped_sources.environment import SCHEMAS
    from shipped_sources.sources import NESTED_PREFIX

    schemas = yaml.safe_load((_ROOT / "databricks.yml").read_text())["resources"]["schemas"]
    env = {r["name"]: r for key, r in schemas.items() if key.startswith("nested_environment_")}
    assert {n: (r["catalog_name"], r["comment"]) for n, r in env.items()} == {
        "${var.schema_prefix}" + NESTED_PREFIX + n: ("${var.uc_catalog}", c) for n, c in SCHEMAS.items()}
    # DEPLOY-SANDBOX — the grants name environment_readers: app_users_group in a shared deploy, the deployer in a
    # sandbox. The runtime schema takes the prefix too.
    assert 'environment_readers:' in _bundle_text() and 'default: "${var.app_users_group}"' in _bundle_text()
    assert 'default: "${var.schema_prefix}runtime"' in _bundle_text()
    users = "${var.environment_readers}"
    grants = {n: {g["principal"]: g["privileges"] for g in r.get("grants", [])} for n, r in env.items()}
    p = "${var.schema_prefix}" + NESTED_PREFIX
    assert grants == {
        p + "data": {users: ["USE_SCHEMA", "SELECT"]},
        p + "knowledge": {users: ["USE_SCHEMA", "SELECT"]},
        p + "results": {users: ["USE_SCHEMA", "SELECT"]},
        p + "draft_results": {users: ["USE_SCHEMA", "CREATE_TABLE"]}}
    assert "service_principal_client_id" not in str(env)
    # DATA-ENVIRONMENT-LAYOUT — the content as files: one `files` volume in data and in knowledge, read by the users.
    volumes = yaml.safe_load((_ROOT / "databricks.yml").read_text())["resources"]["volumes"]
    files = {r["schema_name"]: r for key, r in volumes.items() if key.startswith("nested_environment_")}
    assert files == {f"${{resources.schemas.nested_environment_{schema}.name}}": dict(
        catalog_name="${var.uc_catalog}", schema_name=f"${{resources.schemas.nested_environment_{schema}.name}}",
        name="files", volume_type="MANAGED",
        comment=files[f"${{resources.schemas.nested_environment_{schema}.name}}"]["comment"],
        grants=[{"principal": users, "privileges": ["READ_VOLUME"]}]) for schema in ("data", "knowledge")}


def test_the_bundle_makes_the_normalized_environments_schemas_and_their_grants():
    """DEPLOY-NORMALIZED-ENVIRONMENT, DEPLOY-SANDBOX — the nested environment's four schemas again after `normalized_`,
    with the same comments (the data schema's says it holds views over the model schema's tables) and grants, and the
    model schema, which readers read. No App principal is granted, and provision-examples.py builds and tags them after
    the nested one."""
    import yaml
    from shipped_sources.environment import SCHEMAS
    from shipped_sources.normalized import MODEL_SCHEMA
    from shipped_sources.sources import NORMALIZED_PREFIX

    schemas = yaml.safe_load((_ROOT / "databricks.yml").read_text())["resources"]["schemas"]
    env = {r["name"]: r for key, r in schemas.items() if key.startswith("normalized_environment_")}
    p = "${var.schema_prefix}" + NORMALIZED_PREFIX
    assert set(env) == {p + n for n in (*SCHEMAS, MODEL_SCHEMA)}
    assert all(r["catalog_name"] == "${var.uc_catalog}" for r in env.values())
    assert all(env[p + n]["comment"] == c for n, c in SCHEMAS.items() if n != "data")
    assert "one view per FHIR type" in env[p + "data"]["comment"] and NORMALIZED_PREFIX + MODEL_SCHEMA in env[p + "data"]["comment"]
    users = "${var.environment_readers}"
    grants = {n: {g["principal"]: g["privileges"] for g in r.get("grants", [])} for n, r in env.items()}
    assert grants == {
        p + "data": {users: ["USE_SCHEMA", "SELECT"]},
        p + MODEL_SCHEMA: {users: ["USE_SCHEMA", "SELECT"]},
        p + "knowledge": {users: ["USE_SCHEMA", "SELECT"]},
        p + "results": {users: ["USE_SCHEMA", "SELECT"]},
        p + "draft_results": {users: ["USE_SCHEMA", "CREATE_TABLE"]}}
    assert "service_principal_client_id" not in str(env)
    provision = (_ROOT / "scripts" / "deploy" / "provision-examples.py").read_text()
    assert "default=False," in provision and "prefix=prefix + NORMALIZED_PREFIX" in provision
    assert "for environment_prefix in (nested, prefix + NORMALIZED_PREFIX):" in provision
    assert provision.index("default=True") < provision.index("default=False")


def test_the_default_environment_and_its_maintenance_grant_ship_together():
    """DEPLOY-DEFAULT-ENVIRONMENT, RUN-CLIENT-MAINTENANCE, RUN-CLIENT-DRAFT-RESULTS — the deploy builds the default
    environment in uc_catalog and grants it; there is no results catalog and no per-user schema."""
    bundle = (_ROOT / "databricks.yml").read_text()
    deploy = (_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()
    stage = (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    descriptor = (_EXPLORER_ROOT / "deploy" / "app.yaml").read_text()
    for text in (bundle, deploy, stage, descriptor, (_ROOT / "databricks.local.yml.example").read_text()):
        assert "results_catalog" not in text.lower()
    assert "content: bash ./scripts/deploy/grant-maintenance-access.sh" in bundle
    assert 'bash "$here/scripts/deploy/grant-maintenance-access.sh"' in deploy
    grants = (_ROOT / "scripts" / "deploy" / "grant-maintenance-access.sh").read_text()
    assert 'scripts/deploy/maintenance_principal.py" "$cfg" "$profile"' in grants
    principal = (_ROOT / "scripts" / "deploy" / "maintenance_principal.py").read_text()
    assert "provision_maintenance_principal(WorkspaceClient(profile=profile)" in principal
    assert 'catalog = required("uc_catalog")' in principal
    for text in (grants, principal):
        assert "CREATE CATALOG" not in text and "app_users_group" not in text
    # The Job's run-as is set by the deploy, never by hand: nothing in the local config names it.
    assert 'export BUNDLE_VAR_maintenance_principal="$_maintenance_principal"' in deploy
    assert "maintenance_principal" not in (_ROOT / "databricks.local.yml.example").read_text()
    # DEPLOY-DEFAULT-ENVIRONMENT — step [8] fills the environment the bundle made, and makes the two grants a bundle
    # cannot: the users' USE CATALOG and the maintenance principal's MANAGE on draft_results.
    assert ('"$here/scripts/deploy/provision-examples.py" --catalog "$_uc_catalog" --users-group "$users_group"'
            in deploy)
    assert '--maintenance-principal "$_maintenance_principal"\n  else' in deploy
    # DEPLOY-SANDBOX — a sandbox fills its own prefixed environment and makes neither grant.
    assert ('"$here/scripts/deploy/provision-examples.py" --catalog "$_uc_catalog" --audience sandbox \\\n'
            '      --sandbox-name "$_sandbox_name"') in deploy
    provision = (_ROOT / "scripts" / "deploy" / "provision-examples.py").read_text()
    assert "import catalog_grant, fill, maintenance_grant" in provision and "default=True" in provision
    assert "build(" not in provision
    # DEPLOY-APP-GRANTS, RUN-CLIENT-DRAFT-RESULTS — App identities never hold a catalog-wide data privilege, which the
    # draft schema would inherit. Each Python App's principal gets USE CATALOG on uc_catalog in both kinds of deploy,
    # since the Apps platform installs the client wheel from the runtime volume as it; the Explorer App's gets it on
    # explorer_catalog too in a shared deploy, for the run log. An earlier deploy's catalog-wide grants are revoked.
    import importlib.util
    spec = importlib.util.spec_from_file_location("app_grants", _ROOT / "scripts" / "deploy" / "app_grants.py")
    grants_module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(grants_module)
    sp = {"explorer": "sp-explorer", "agent": "sp-agent"}.get
    names = dict(explorer_app="explorer", agent_app="agent", principal_of=sp)
    sandbox = grants_module.changes(catalog="c", explorer_catalog="c", audience="sandbox", **names)
    assert sandbox == [("c", "sp-explorer", ["USE_CATALOG"], []), ("c", "sp-explorer", [], ["USE_SCHEMA", "SELECT"]),
                       ("c", "sp-agent", ["USE_CATALOG"], []), ("c", "sp-agent", [], ["USE_SCHEMA", "SELECT"])]
    shared = grants_module.changes(catalog="c", explorer_catalog="v", audience="shared", **names)
    assert ("v", "sp-explorer", ["USE_CATALOG"], []) in shared and not any(c[0] == "v" and c[1] == "sp-agent" for c in shared)
    assert not any("USE_CATALOG" in remove for *_, remove in shared + sandbox)
    assert '"$here/scripts/deploy/app_grants.py"' in (_ROOT / "scripts" / "deploy" / "grant-app-access.sh").read_text()
    assert "\n  catalogs:" not in bundle.split("\nresources:", 1)[1]


def _provision_run_log():
    import importlib.util
    spec = importlib.util.spec_from_file_location("provision_run_log", _ROOT / "scripts" / "deploy" / "provision-run-log.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_run_log_ddl_and_grants_ship_together():
    """APP-RUN-LOG, DEC-RUN-LOG-LOCATION, DEPLOY-SANDBOX — the run log's schema is a bundle resource in both kinds of
    deploy, after schema_prefix, with its whole grant list; one deploy step, in a shared deploy only, creates its
    tables as the deployer and grants the readers USE CATALOG. A sandbox's schema stays empty."""
    import yaml
    from cql_databricks_explorer.specification import run_log
    calls = []

    def run(sql, params=None):
        calls.append(sql)
        if "information_schema.columns" in sql:
            return [{"table_name": table, "column_name": name, "full_data_type": kind.lower()}
                    for table, columns in ((run_log.RUNS, run_log.RUN_COLUMNS), (run_log.STEPS, run_log.STEP_COLUMNS))
                    for name, kind in columns]
        return []
    _provision_run_log().provision(run, "synthetic_cat", "synthetic-readers")
    assert calls[:2] == list(run_log.create_statements("synthetic_cat"))
    assert [sql for sql in calls if sql.startswith(("GRANT", "REVOKE", "CREATE SCHEMA"))] == [
        "GRANT USE CATALOG ON CATALOG `synthetic_cat` TO `synthetic-readers`"]

    schema = yaml.safe_load((_ROOT / "databricks.yml").read_text())["resources"]["schemas"][
        "cql_databricks_explorer_shared"]
    assert (schema["catalog_name"], schema["name"]) == ("${var.explorer_catalog}", "${var.schema_prefix}explorer")
    assert {g["principal"]: g["privileges"] for g in schema["grants"]} == {
        "${resources.apps.cql_databricks_explorer.service_principal_client_id}": ["USE_SCHEMA", "MODIFY"],
        "${var.run_log_readers}": ["USE_SCHEMA", "SELECT"]}
    bundle = (_ROOT / "databricks.yml").read_text()
    deploy = (_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()
    assert 'default: "${var.run_log_readers_group}"' in bundle and 'default: "${var.uc_catalog}"' in bundle
    assert "provision-run-log.py" in deploy and "run_log_readers_group is empty" in deploy
    assert "for _v in environment_readers run_log_readers; do" in deploy
    assert deploy.index("bundle deploy -t") < deploy.index('"$here/scripts/deploy/provision-run-log.py"')
    step = deploy.split('echo "==> [5.5]', 1)[1].split('echo "==> [6/7]', 1)[0]
    assert 'if [ "$_audience" = "shared" ]; then' in step and "sandbox: no run log" in step
    descriptor = (_EXPLORER_ROOT / "deploy" / "app.yaml").read_text()
    stage = (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    for placeholder in ("__CQL_EXPLORER_CATALOG__", "__CQL_APP_VERSION__"):
        assert placeholder in descriptor and placeholder in stage
    # DEPLOY-SANDBOX — both Python Apps learn the deploy kind.
    agent = (_ROOT / "agent" / "server" / "deploy" / "app.yaml").read_text()
    for name, placeholder, source in (("CQL_DATABRICKS_DEPLOYMENT", "__CQL_DATABRICKS_DEPLOYMENT__", "BUNDLE_VAR_audience"),):
        for app in (descriptor, agent):
            assert f'name: "{name}"\n    value: "{placeholder}"' in app
        assert f'"{placeholder}": os.environ.get("{source}", "")' in stage
        assert f"export {source}=" in deploy
    # The App never creates its own tables (DEC-RUN-LOG-LOCATION): no DDL runs outside the deploy step.
    assert "create_statements" not in (_EXPLORER_ROOT / "src" / "cql_databricks_explorer" / "specification" / "routes" / "runs.py").read_text()
    assert "create_statements" not in (_EXPLORER_ROOT / "src" / "cql_databricks_explorer" / "specification" / "calculation_env.py").read_text()


def test_a_run_log_table_that_drifted_from_its_definition_fails_the_deploy():
    """APP-RUN-LOG — IF NOT EXISTS leaves an old table alone, so a mismatch must stop the deploy, not pass."""
    def run(sql, params=None):
        if "information_schema.columns" in sql:
            return [{"table_name": "runs", "column_name": "run_id", "full_data_type": "string"}]
        return []
    with pytest.raises(RuntimeError, match="do not match their definition"):
        _provision_run_log().provision(run, "synthetic_cat", "synthetic-readers")


def _run_log_tables(runs_columns):
    """A warehouse whose ``runs`` table has ``runs_columns``, recording every statement."""
    from cql_databricks_explorer.specification import run_log
    calls = []

    def run(sql, params=None):
        calls.append(sql)
        if "information_schema.columns" in sql:
            steps = [(run_log.STEPS, name, kind) for name, kind in run_log.STEP_COLUMNS]
            runs = [(run_log.RUNS, name, kind) for name, kind in runs_columns]
            return [{"table_name": t, "column_name": n, "full_data_type": k.lower()} for t, n, k in runs + steps]
        return []
    return run, calls


def test_an_earlier_run_log_is_migrated_once():
    """APP-RUN-LOG — a runs table with the old data_source column gets column mapping and the rename, once."""
    from cql_databricks_explorer.specification import run_log
    old = [("data_source", kind) if name == "environment" else (name, kind) for name, kind in run_log.RUN_COLUMNS]
    run, calls = _run_log_tables(old)
    assert _provision_run_log().migrate(run, "synthetic_cat") == [
        "ALTER TABLE `synthetic_cat`.`explorer`.`runs` SET TBLPROPERTIES ('delta.columnMapping.mode' = 'name', "
        "'delta.minReaderVersion' = '2', 'delta.minWriterVersion' = '5')",
        "ALTER TABLE `synthetic_cat`.`explorer`.`runs` RENAME COLUMN `data_source` TO `environment`"]
    run, calls = _run_log_tables(run_log.RUN_COLUMNS)
    assert _provision_run_log().migrate(run, "synthetic_cat") == []
    run, calls = _run_log_tables([*run_log.RUN_COLUMNS, ("data_source", "STRING")])
    assert _provision_run_log().migrate(run, "synthetic_cat") == []
    assert not any(sql.startswith("ALTER") for sql in calls)


def test_no_app_we_deploy_discovers_by_catalog_scope():
    """CLIENT-ENVIRONMENT — nothing is discovered in catalog scopes: the Apps find environments by catalog tag, so no
    deploy step, App descriptor or local setting carries catalog_scopes."""
    from cql_databricks_common.local_env import BUNDLE_OWNED
    texts = [(_ROOT / "databricks.yml").read_text(), (_ROOT / "scripts" / "deploy" / "deploy.sh").read_text(),
             (_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text(),
             (_ROOT / "scripts" / "deploy" / "provision-examples.py").read_text(),
             (_EXPLORER_ROOT / "deploy" / "app.yaml").read_text(),
             (_ROOT / "agent" / "server" / "deploy" / "app.yaml").read_text(),
             (_ROOT / "databricks.local.yml.example").read_text()]
    for text in texts:
        assert "catalog_scopes" not in text and "CATALOG_SCOPES" not in text
    assert "CQL_DATABRICKS_CATALOG_SCOPES" not in BUNDLE_OWNED


def test_the_client_wheel_is_checked_under_python_311():
    """SVC-PY311-SYNTAX, DEPLOY-RELEASE-ARTIFACTS — the Apps import the client wheel at startup, so the release build
    parses its source under 3.11 too, with the Apps' own sources, before it writes the manifest."""
    build = (_ROOT / "scripts" / "release" / "build.sh").read_text()
    assert 'PYTHONPYCACHEPREFIX="$(mktemp -d)" python3.11 -m compileall -q "$here/compiler/client/src/cql_databricks"' in build
    assert '"$here/explorer/server/src" "$here/common/src"' in build
    assert build.index("compiler/client/src/cql_databricks") < build.index("manifest.py\" write")


def test_the_apps_that_use_the_compiler_are_created_one_after_the_other():
    """DEPLOY-APP-GRANTS — each App's compiler resource writes the compiler App's permissions; two at once conflict, so
    the agent App declares the Explorer App (`AGENT-EXPLORER-LINK`), the bundle's only ordering edge between resources."""
    import yaml
    apps = yaml.safe_load((_ROOT / "databricks.yml").read_text())["resources"]["apps"]
    users = [k for k, a in apps.items() if any("app" in r for r in a.get("resources") or [])]
    assert sorted(users) == ["cql_databricks_agent", "cql_databricks_explorer"]
    agent_apps = [r["app"]["name"] for r in apps["cql_databricks_agent"]["resources"] if "app" in r]
    assert "${resources.apps.cql_databricks_explorer.name}" in agent_apps


def test_the_deploy_deletes_undeclared_schemas_only_when_asked():
    """DEPLOY-NORMALIZED-ENVIRONMENT — the bundle deploy approves deleting what it no longer declares, such as an
    earlier release's unprefixed environment schemas and the results in them, only with --auto-approve."""
    deploy = (_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()
    assert 'force_lock=""; auto_approve=""' in deploy
    assert '--auto-approve) auto_approve="--auto-approve"; shift;;' in deploy
    assert "databricks bundle deploy -t \"$target\" ${profile_args[@]+\"${profile_args[@]}\"} ${force_lock} ${auto_approve} )" \
        in deploy
    assert deploy.count("--auto-approve") == 3  # the case, its value, and the usage line
