"""SEC-OBO, APP-PER-FEATURE — what each App may do as the reader, and how the deploy hands it its settings.

The Explorer reaches Genie One as the signed-in user (`APP-GENIE-PANEL`), so it declares the `ai-gateway`
scope and holds no grant of its own. Whether the panel is set up is a stage-time placeholder like every other env
var the deploy bakes in, and it is off unless the implementer turns it on (`DEPLOY-WITHOUT-ADMIN`).
"""
from __future__ import annotations

from pathlib import Path

import yaml

from cql_databricks_common import config, local_env

# agent/server/tests/<this file> -> repo root is three levels up. Anchored on a marker (settings.gradle)
# rather than a fixed count to remain stable as the structure changes.
def _repo_root() -> Path:
    for candidate in Path(__file__).resolve().parents:
        if (candidate / "settings.gradle").is_file():
            return candidate
    raise RuntimeError("repository root not found (no settings.gradle above this test)")


_REPO_ROOT = _repo_root()
_BUNDLE = yaml.safe_load((_REPO_ROOT / "databricks.yml").read_text())
_APP_YAML = yaml.safe_load((_REPO_ROOT / "explorer" / "server" / "deploy" / "app.yaml").read_text())

#: The Apps user-authorization scope the Genie panel's calls to the Genie One MCP server need.
_GENIE_SCOPE = "ai-gateway"

#: Substituted by scripts/deploy/stage-app.sh from BUNDLE_VAR_genie_panel.
_PLACEHOLDER = "__CQL_GENIE_PANEL__"


def _app_resources(app: str) -> dict[str, dict]:
    return {r["name"]: r for r in _BUNDLE["resources"]["apps"][app].get("resources", [])}


def _env(name: str) -> dict | None:
    return next((e for e in _APP_YAML["env"] if e["name"] == name), None)


def test_genie_one_is_reached_as_the_reader():
    """APP-GENIE-PANEL, SEC-OBO — the panel's calls carry the reader's token, so the scope is the Explorer App's, which
    hosts the Explorer (`APP-EXPLORER-SCOPES`)."""
    scopes = _BUNDLE["resources"]["apps"]["cql_databricks_explorer"]["user_api_scopes"]
    assert _GENIE_SCOPE in scopes, (
        "the Explorer App must declare `ai-gateway`: the Genie One MCP server takes the forwarded user token "
        "only with it, and every question 403s in the deployed App while local dev keeps working")
    assert "serving.serving-endpoints" not in scopes, "no Model Serving call runs in the Explorer"


def test_the_panel_switch_is_baked_in_at_stage_time():
    entry = _env("CQL_GENIE_PANEL")
    assert entry is not None and entry.get("value") == _PLACEHOLDER and "valueFrom" not in entry
    stage = (_REPO_ROOT / "scripts" / "deploy" / "stage-app.sh").read_text()
    assert _PLACEHOLDER in stage and "BUNDLE_VAR_genie_panel" in stage, (
        f"stage-app.sh must substitute {_PLACEHOLDER} from BUNDLE_VAR_genie_panel (PIPE-DEPLOY-NO-PLACEHOLDER-ENV)")
    assert "BUNDLE_VAR_genie_panel" in (_REPO_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()


def test_the_panel_is_off_unless_the_implementer_turns_it_on(monkeypatch):
    """DEPLOY-WITHOUT-ADMIN — off by default in the bundle, locally and in the code."""
    assert _BUNDLE["variables"]["genie_panel"]["default"] is False
    assert local_env.BUNDLE_OWNED["CQL_GENIE_PANEL"] == ("variables", "genie_panel", "value")
    monkeypatch.delenv("CQL_GENIE_PANEL", raising=False)
    assert config.genie_panel() is False
    monkeypatch.setenv("CQL_GENIE_PANEL", "True")
    assert config.genie_panel() is True


def test_every_app_payload_is_actually_uploaded():
    """SVC-MCP-TOOLS — a declared `source_code_path` reaches the workspace only if `sync.include` says so.

    **This one shipped and cost a whole deploy to find.** `cql_databricks_mcp` declared
    `./app/build/mcp`, `stage-app.sh` assembled it, and `sync.include` listed only the other two
    Apps' payloads — `build/` is gitignored, so nothing uploaded it. `bundle validate` passed and
    `bundle deploy` reported success, because the path either one checks is the LOCAL one; the App was
    created, started, and only then failed on the deploy of its own source:

        Invalid source code path: .../files/app/build/mcp. Path does not exist.

    It hid for as long as it did because `mcp-cql-databricks` had never been deployed — the two Apps that had
    were the two that were listed. So the check is written over EVERY app rather than over the one that
    broke: the next App added is the next one to inherit this, and the failure surfaces at the end of a
    seven-step deploy rather than at validation.
    """
    includes = _BUNDLE["sync"]["include"]
    for name, app in _BUNDLE["resources"]["apps"].items():
        path = app["source_code_path"].removeprefix("./")
        assert f"{path}/**" in includes, (
            f"app `{name}` deploys from {path}, which `sync.include` does not upload. `build/` is "
            "gitignored, so the workspace copy would not exist and the App fails on its own source "
            "deploy — after `bundle deploy` has already reported success.")


def test_the_mcp_app_reads_with_sql_and_writes_only_workspace_files():
    """SEC-OBO, AGENT-SAVE-DRAFT-LIBRARY — the agent App calls nothing on a reader's behalf but SQL, and the
    Workspace API for the drafts save_library writes."""
    assert _BUNDLE["resources"]["apps"]["cql_databricks_agent"]["user_api_scopes"] == ["sql", "workspace.workspace"]


def test_the_agent_finds_the_explorer_by_the_explorer_apps_name():
    """AGENT-EXPLORER-LINK, DEPLOY-APP-GRANTS — the agent declares the Explorer App as a resource and reads its URL by
    name, and that reference is the one ordering edge between the two Apps: the Explorer App names no other App."""
    agent_yaml = yaml.safe_load((_REPO_ROOT / "agent" / "server" / "deploy" / "app.yaml").read_text())
    entry = next(e for e in agent_yaml["env"] if e["name"] == "CQL_EXPLORER_APP")
    assert entry == {"name": "CQL_EXPLORER_APP", "valueFrom": "explorer"}
    explorer = _app_resources("cql_databricks_agent")["explorer"]
    assert explorer["app"]["name"] == "${resources.apps.cql_databricks_explorer.name}"
    assert "resources.apps" not in yaml.safe_dump(
        {k: v for k, v in _BUNDLE["resources"]["apps"]["cql_databricks_explorer"].items() if k != "resources"})


def test_the_explorer_url_is_the_apps_or_the_local_one(monkeypatch):
    """AGENT-EXPLORER-LINK — deployed, the Explorer App's URL from its name; locally, the Explorer App on :3000."""
    monkeypatch.delenv("CQL_EXPLORER_APP", raising=False)
    monkeypatch.delenv("CQL_EXPLORER_ENDPOINT", raising=False)
    assert config.explorer_endpoint() == "http://localhost:3000"
    monkeypatch.setenv("CQL_EXPLORER_APP", "cql-databricks-explorer")
    monkeypatch.setattr(config, "_APP_URLS", {"cql-databricks-explorer": "https://explorer.example.org"})
    assert config.explorer_endpoint() == "https://explorer.example.org"


def test_the_compiler_app_takes_no_user_scope():
    """APP-PER-FEATURE — the compiler App acts as no reader."""
    assert "user_api_scopes" not in _BUNDLE["resources"]["apps"]["cql_databricks_compiler"]
    # EVALUATOR-RETIRE — no evaluator or point App.
    assert not {"cql_databricks_evaluator", "cql_databricks_point"} & set(_BUNDLE["resources"]["apps"])


def test_each_feature_app_grants_its_users_can_use():
    """APP-PER-FEATURE, APP-TO-APP-OBO — a user reached through another App is reached as themselves."""
    for key in ("cql_databricks_explorer", "cql_databricks_agent"):
        perms = _BUNDLE["resources"]["apps"][key].get("permissions", [])
        assert {"level": "CAN_USE", "group_name": "${var.app_users_group}"} in perms, key
    assert "app_users_group" in (_REPO_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()


def test_feature_apps_find_each_other_by_name():
    """APP-PER-FEATURE — `valueFrom` an `app` resource is that App's NAME; config.py reads its URL."""
    explorer_env = {e["name"]: e for e in _APP_YAML["env"]}
    # EVALUATOR-REMOVE — no evaluator App to find: the Explorer serves its routes itself, in the Explorer App.
    assert "CQL_EVALUATOR_APP" not in explorer_env
    assert "evaluator" not in _app_resources("cql_databricks_explorer")
    for key, path in (("cql_databricks_explorer", "explorer/server/deploy/app.yaml"),
                      ("cql_databricks_agent", "agent/server/deploy/app.yaml")):
        env = {e["name"]: e for e in yaml.safe_load((_REPO_ROOT / path).read_text())["env"]}
        assert env["CQL_COMPILER_APP"].get("valueFrom") == "compiler", path
        assert "compiler" in _app_resources(key), key
        assert "CQL_COMPILER_ENDPOINT" not in env, f"{path}: a literal compiler URL nothing fills in"
