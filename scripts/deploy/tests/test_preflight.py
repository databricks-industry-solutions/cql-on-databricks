"""DEPLOY-PREFLIGHT, DEPLOY-SANDBOX — the read-only checks a deploy runs before it builds anything."""
from __future__ import annotations

import importlib.util
import json
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("preflight", _ROOT / "scripts/deploy/preflight.py")
preflight = importlib.util.module_from_spec(_spec)
sys.modules["preflight"] = preflight  # dataclasses look their module up by name
_spec.loader.exec_module(preflight)

ME = "dev@example.com"
WAREHOUSES = [
    {"id": "w-pro", "name": "Starter", "enable_serverless_compute": True, "warehouse_type": "PRO"},
    {"id": "w-rt", "name": "rt", "enable_serverless_compute": True, "warehouse_type": "REALTIME"},
    {"id": "w-classic", "name": "Classic", "enable_serverless_compute": False, "warehouse_type": "CLASSIC"},
]


class _Workspace:
    """A workspace as the deployer sees it. Each argument is what one API answers, or the error it raises."""

    def __init__(self, *, apps_error=None, existing_apps=None, user_auth=True, user_auth_error=None, catalogs=(), privileges=(),
                 grants_error=None, groups=("users",), catalog_tags=None, policies=None, assigners=None,
                 rules_error=None, schemas=None):
        """``catalog_tags`` are the chosen catalog's tags, ``policies`` the governed keys, ``assigners`` the
        principals each policy's assigner role holds, and ``schemas`` each existing schema's full name with its owner
        and tags."""
        def _tags(entity_type, name):
            held = (catalog_tags or {}) if entity_type == "catalogs" else (schemas or {})[name][1]
            return [NS(tag_key=k, tag_value=v) for k, v in held.items()]

        def _schema(full_name):
            from databricks.sdk.errors import NotFound
            if full_name not in (schemas or {}):
                raise NotFound(full_name)
            return NS(owner=schemas[full_name][0])

        def _policy(key):
            from databricks.sdk.errors import NotFound
            if key not in (policies or ()):
                raise NotFound(key)
            return NS(id=f"id-{key}")

        def _rules(name, etag):
            if rules_error:
                raise rules_error
            key = name.split("/tagPolicies/id-", 1)[1].split("/", 1)[0]
            return NS(grant_rules=[NS(role=preflight.ASSIGNER, principals=list((assigners or {}).get(key, [])))])

        self.config = NS(account_id="synthetic-account")
        self.entity_tag_assignments = NS(list=_tags)
        self.tag_policies = NS(get_tag_policy=_policy)
        self.account_access_control_proxy = NS(get_rule_set=_rules)
        def _apps_list(page_size=None):
            if apps_error:
                raise apps_error
            return iter([])

        def _setting(name):
            assert name == preflight.USER_AUTHORIZATION_SETTING
            if user_auth_error:
                raise user_auth_error
            return NS(effective_boolean_val=NS(value=user_auth))

        def _effective(securable_type, full_name, principal=None):
            assert (securable_type, principal) == ("catalog", ME)
            if grants_error:
                raise grants_error
            return NS(privilege_assignments=[NS(privileges=[NS(privilege=NS(value=p)) for p in privileges])])

        self.current_user = NS(me=lambda: NS(user_name=ME, groups=[NS(display=g) for g in groups]))
        def _apps_get(name):
            from databricks.sdk.errors import NotFound
            if name not in (existing_apps or {}):
                raise NotFound(f"App {name} does not exist")
            return NS(creator=existing_apps[name])

        self.apps = NS(list=_apps_list, get=_apps_get)
        self.workspace_settings_v2 = NS(get_public_workspace_setting=_setting)
        self.api_client = NS(do=lambda method, path: {"warehouses": WAREHOUSES})
        self.catalogs = NS(list=lambda: [NS(name=n, owner=o, catalog_type=NS(value="MANAGED_CATALOG"))
                                         for n, o in catalogs])
        self.grants = NS(get_effective=_effective)
        self.schemas = NS(get=_schema)


def _check(report, name):
    return next(c for c in report.checks if c.name == name)


def test_only_serverless_warehouses_a_run_can_use_are_offered():
    """APP-COMPUTE-TARGET — a REALTIME warehouse runs read queries only and every run writes tables, so it is not offered."""
    assert preflight.serverless_warehouses(WAREHOUSES) == [{"id": "w-pro", "name": "Starter"}]


def test_a_sandbox_with_everything_in_place_passes():
    ws = _Workspace(catalogs=[("mine", ME), ("theirs", "other@example.com")])
    report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro")
    assert report.ok
    assert report.catalogs == ["mine"]
    assert [c.name for c in report.checks] == ["apps", "apps_user_authorization", "warehouse", "catalog",
                                               "catalog_tags", "environment_tags"]


def test_apps_off_fails_with_a_note_for_the_admin():
    report = preflight.preflight(_Workspace(apps_error=RuntimeError("Apps is not enabled"), catalogs=[("mine", ME)]),
                                 audience="sandbox", catalog="mine", warehouse="w-pro")
    assert not report.ok
    assert "Turn on Databricks Apps" in _check(report, "apps").admin_note
    assert "Ask your workspace admin" in preflight.render(report)


def test_user_authorization_off_fails():
    report = preflight.preflight(_Workspace(user_auth=False, catalogs=[("mine", ME)]),
                                 audience="sandbox", catalog="mine", warehouse="w-pro")
    assert _check(report, "apps_user_authorization").ok is False
    assert not report.ok


def test_an_unreadable_user_authorization_setting_is_unknown_not_a_failure():
    report = preflight.preflight(_Workspace(user_auth_error=PermissionError("not an admin"), catalogs=[("mine", ME)]),
                                 audience="sandbox", catalog="mine", warehouse="w-pro")
    assert _check(report, "apps_user_authorization").ok is None
    assert report.ok


def test_a_realtime_warehouse_is_refused_with_the_reason():
    report = preflight.preflight(_Workspace(catalogs=[("mine", ME)]), audience="sandbox", catalog="mine",
                                 warehouse="w-rt")
    check = _check(report, "warehouse")
    assert check.ok is False and not report.ok
    assert "read queries only" in check.detail and "Starter (w-pro)" in check.detail
    assert "not a REALTIME one" in check.admin_note


def test_a_classic_warehouse_is_refused_and_the_usable_ones_named():
    report = preflight.preflight(_Workspace(catalogs=[("mine", ME)]), audience="sandbox", catalog="mine",
                                 warehouse="w-classic")
    check = _check(report, "warehouse")
    assert check.ok is False and "Starter (w-pro)" in check.detail and "w-rt" not in check.detail


def test_no_answer_yet_lists_the_choices_without_failing():
    report = preflight.preflight(_Workspace(catalogs=[("mine", ME)]), audience="sandbox")
    assert report.ok
    assert "mine" in _check(report, "catalog").detail and "w-pro" in _check(report, "warehouse").detail


def test_a_catalog_held_with_manage_passes():
    report = preflight.preflight(_Workspace(privileges=["USE_CATALOG", "MANAGE"]), audience="sandbox",
                                 catalog="team", warehouse="w-pro")
    assert _check(report, "catalog").ok is True


def test_a_catalog_without_manage_fails_with_what_to_ask_for():
    report = preflight.preflight(_Workspace(privileges=["USE_CATALOG", "CREATE_SCHEMA"]), audience="sandbox",
                                 catalog="team", warehouse="w-pro")
    check = _check(report, "catalog")
    assert check.ok is False and "MANAGE on the catalog team" in check.admin_note


def test_a_managed_catalog_is_offered_beside_an_owned_one():
    ws = _Workspace(catalogs=[("mine", ME), ("team", "admin@example.com")], privileges=["MANAGE"])
    assert preflight.preflight(ws, audience="sandbox").catalogs == ["mine", "team"]


def test_owning_no_catalog_fails_when_none_is_chosen():
    report = preflight.preflight(_Workspace(), audience="sandbox", warehouse="w-pro")
    assert _check(report, "catalog").ok is False


def test_a_shared_deploy_needs_a_workspace_admin_and_a_sandbox_does_not():
    ws = _Workspace(catalogs=[("mine", ME)])
    assert preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro").ok
    shared = preflight.preflight(ws, audience="shared", catalog="mine", warehouse="w-pro")
    assert _check(shared, "workspace_admin").ok is False and not shared.ok
    admin = preflight.preflight(_Workspace(catalogs=[("mine", ME)], groups=("users", "admins")),
                                audience="shared", catalog="mine", warehouse="w-pro")
    assert admin.ok


def test_an_unknown_audience_is_refused():
    with pytest.raises(ValueError, match="audience"):
        preflight.preflight(_Workspace(), audience="everyone")


def test_the_json_report_carries_the_choices_for_an_agent():
    report = preflight.preflight(_Workspace(catalogs=[("mine", ME)]), audience="sandbox")
    body = json.loads(json.dumps(report.to_dict()))
    assert body["ok"] is True and body["catalogs"] == ["mine"]
    assert body["warehouses"] == [{"id": "w-pro", "name": "Starter"}]
    assert all("admin_note" not in c for c in body["checks"] if c["ok"] is not False)


def test_a_sandbox_stops_where_the_workspace_already_has_the_apps():
    ws = _Workspace(catalogs=[("mine", ME)], existing_apps={"cql-databricks-compiler": "admin@example.com"})
    report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro",
                                 app_names=["cql-databricks-compiler", "mcp-cql-databricks"])
    check = _check(report, "app_names")
    assert check.ok is False and "admin@example.com" in check.detail and not report.ok


def test_the_deployers_own_apps_are_a_redeploy_not_a_collision():
    ws = _Workspace(catalogs=[("mine", ME)], existing_apps={"cql-databricks-compiler": ME})
    report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro",
                                 app_names=["cql-databricks-compiler"])
    assert _check(report, "app_names").ok is True


def test_a_catalog_named_for_another_environment_fails():
    """CLIENT-ENVIRONMENT: every schema in it would belong to that environment."""
    ws = _Workspace(catalogs=[("mine", ME)], catalog_tags={"cql_databricks_environment": "other"})
    check = _check(preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro",
                                       sandbox_name="dev"), "catalog_tags")
    assert check.ok is False and "Remove the tag cql_databricks_environment" in check.admin_note


def test_an_earlier_releases_catalog_tags_of_this_environment_pass():
    """DEPLOY-DEFAULT-ENVIRONMENT: the deploy moves them to the schemas."""
    from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT, earlier_environment_name, environment_name

    old = {"cql_databricks_environment": EARLIER_DEFAULT_ENVIRONMENT, "cql_databricks_environment_version": "3"}
    for name in (EARLIER_DEFAULT_ENVIRONMENT, earlier_environment_name("dev"), environment_name("dev")):
        tags = dict(old, cql_databricks_environment=name)
        ws = _Workspace(catalogs=[("mine", ME)], catalog_tags=tags)
        assert _check(preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro",
                                          sandbox_name="dev"), "catalog_tags").ok is True
    ws = _Workspace(catalogs=[("mine", ME)], catalog_tags=dict(old, cql_databricks_environment="someone-else"))
    assert _check(preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro",
                                      sandbox_name="dev"), "catalog_tags").ok is False


def test_a_sandbox_fails_on_a_governed_tag_it_may_not_assign():
    """DEPLOY-SANDBOX, DEPLOY-ENVIRONMENT-TAG-POLICIES: a shared deploy elsewhere in the account governs the keys."""
    ws = _Workspace(catalogs=[("mine", ME)], policies={"cql_databricks_role"},
                    assigners={"cql_databricks_role": ["users/admin@example.com"]})
    report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro", sandbox_name="dev")
    check = _check(report, "environment_tags")
    assert check.ok is False and not report.ok
    assert "cql_databricks_role" in check.detail and "assigner of the tag policies cql_databricks_role" in check.admin_note


def test_a_sandbox_may_assign_a_governed_tag_as_an_assigner_or_through_a_group():
    for principals in (["users/" + ME], ["groups/cql-admins"]):
        ws = _Workspace(catalogs=[("mine", ME)], groups=("users", "cql-admins"), policies={"cql_databricks_role"},
                        assigners={"cql_databricks_role": principals})
        report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro", sandbox_name="dev")
        assert _check(report, "environment_tags").ok is True


def test_an_unreadable_tag_policy_is_unknown_not_a_failure():
    """DEPLOY-PREFLIGHT: a setting the deployer may not read fails nothing."""
    ws = _Workspace(catalogs=[("mine", ME)], policies={"cql_databricks_role"},
                    rules_error=PermissionError("not a manager"))
    report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro", sandbox_name="dev")
    assert _check(report, "environment_tags").ok is None and report.ok


def test_a_shared_deploy_does_not_check_tag_assignment():
    """DEPLOY-ENVIRONMENT-TAG-POLICIES: a shared deploy makes the policies and its deployer their assigner."""
    ws = _Workspace(catalogs=[("mine", ME)], groups=("users", "admins"), policies={"cql_databricks_role"})
    report = preflight.preflight(ws, audience="shared", catalog="mine", warehouse="w-pro")
    assert "environment_tags" not in [c.name for c in report.checks]


def _unnamed(schemas):
    ws = _Workspace(catalogs=[("mine", ME)], schemas=schemas)
    return preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro", sandbox_name="")


def test_the_plain_schema_names_are_checked_only_for_a_sandbox_with_no_name():
    """DEPLOY-SANDBOX — a named sandbox prefixes its schemas, and one whose name is not answered yet has no schema
    names to check."""
    for name in (None, "dev"):
        ws = _Workspace(catalogs=[("mine", ME)])
        report = preflight.preflight(ws, audience="sandbox", catalog="mine", warehouse="w-pro", sandbox_name=name)
        assert "schema_names" not in [c.name for c in report.checks]
    report = _unnamed({})
    assert report.ok and _check(report, "schema_names").ok is True


def test_a_sandbox_with_no_name_may_run_again_over_its_own_schemas():
    """DEPLOY-SANDBOX — schemas the deployer owns, tagged with this install's environment or with none, are its own."""
    from cql_databricks.resolvers.environment import NAME_TAG
    report = _unnamed({"mine.data": (ME, {NAME_TAG: "synthetic-population"}), "mine.runtime": (ME, {})})
    assert _check(report, "schema_names").ok is True


def test_a_sandbox_with_no_name_stops_on_a_schema_someone_else_owns():
    """DEPLOY-SANDBOX — the plain names are a shared deploy's, and a sandbox would write into its schemas."""
    report = _unnamed({"mine.results": ("admin@example.com", {})})
    check = _check(report, "schema_names")
    assert check.ok is False and not report.ok
    assert "mine.results (owned by admin@example.com)" in check.detail
    assert "give my sandbox a name" in check.admin_note


def test_a_sandbox_with_no_name_stops_on_another_environments_schema():
    """DEPLOY-SANDBOX — a schema the deployer owns that belongs to another environment is not this install's."""
    from cql_databricks.resolvers.environment import NAME_TAG
    report = _unnamed({"mine.knowledge": (ME, {NAME_TAG: "prod"})})
    assert _check(report, "schema_names").ok is False
    assert "environment 'prod'" in _check(report, "schema_names").detail


def test_the_plain_schema_names_are_the_bundles_with_no_prefix():
    """DEPLOY-SANDBOX — the preflight checks exactly the schemas the bundle makes when schema_prefix is empty."""
    import re
    import yaml
    bundle = yaml.safe_load((_ROOT / "databricks.yml").read_text())
    defaults = {k: str((v or {}).get("default") or "") for k, v in bundle["variables"].items()}
    defaults["schema_prefix"] = ""

    def fill(text):
        while "${var." in text:
            text = re.sub(r"\$\{var\.([a-z_]+)\}", lambda m: defaults[m.group(1)], text)
        return text
    made = sorted(fill(s["name"]) for s in bundle["resources"]["schemas"].values())
    assert made == sorted(preflight.unprefixed_schemas())
