"""DEPLOY-UNINSTALL, DEPLOY-SANDBOX — an uninstall says what it removes, changes nothing without --yes, and removes it in
order."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest

from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("uninstall", _ROOT / "scripts/deploy/uninstall.py")
uninstall = importlib.util.module_from_spec(_spec)
sys.modules["uninstall"] = uninstall  # dataclasses look their module up by name
_spec.loader.exec_module(uninstall)

ME = "dev@example.com"
OLD_TAGS = [{"tag_name": "cql_databricks_environment", "tag_value": EARLIER_DEFAULT_ENVIRONMENT},
            {"tag_name": "cql_databricks_environment_version", "tag_value": "3"}]


class _Sql:
    """Records each statement; answers the catalog's own tags with ``tags``."""

    def __init__(self, tags=()):
        self.tags, self.statements = list(tags), []

    def __call__(self, statement, params=None):
        if "information_schema.catalog_tags" in statement:
            return self.tags
        self.statements.append(statement)
        return []


class _Workspace:
    def __init__(self, *, default_env="", gone=()):
        from databricks.sdk.errors import NotFound
        self.calls = []

        def _delete(path, recursive=False):
            self.calls.append(("delete", path))
            if path in gone:
                raise NotFound(path)

        def _delete_env(name):
            self.calls.append(("delete-env", name))

        self.current_user = NS(me=lambda: NS(user_name=ME))
        self.workspace = NS(delete=_delete)
        self.environments = NS(
            get_default_workspace_base_environment=lambda name: NS(cpu_workspace_base_environment=default_env),
            delete_workspace_base_environment=_delete_env)


def test_a_sandbox_plan_removes_the_deployers_own_skills_and_keeps_the_catalog():
    p = uninstall.plan(_Workspace(), audience="sandbox", catalog="mine")
    assert any(f"/Users/{ME}/.assistant/skills" in r for r in p.removes)
    assert p.keeps == ["the catalog mine itself, which the deploy did not create"]
    assert "results people kept" in uninstall.render(p)


def test_a_shared_plan_names_what_it_leaves_for_an_admin():
    p = uninstall.plan(_Workspace(), audience="shared", catalog="prod", skills_schema="prod.agent")
    assert any("/Workspace/.assistant/skills" in r for r in p.removes)
    # APP-RUN-LOG: the run log's schema is a bundle resource, so the bundle's destroy removes it.
    assert any("bundle resource" in r and "explorer schema" in r for r in p.removes)
    assert any("prod.agent" in k for k in p.keeps) and any("account OAuth integration" in k for k in p.keeps)
    assert any("cql_databricks_environment_version" in k for k in p.keeps)


def test_the_uninstall_removes_in_the_planned_order_and_the_bundle_last():
    ws, sql, destroyed = _Workspace(gone={"/Shared/cql_databricks"}), _Sql(OLD_TAGS), []
    done = uninstall.uninstall(ws, sql, lambda: destroyed.append(ws.calls[:]), audience="sandbox",
                               catalog="mine")
    assert sql.statements == ["ALTER CATALOG `mine` UNSET TAGS ('cql_databricks_environment', "
                              "'cql_databricks_environment_version', 'cql_databricks_environment_default')"]
    deleted = [c[1] for c in ws.calls if c[0] == "delete"]
    assert deleted[:-1] == [f"/Users/{ME}/.assistant/skills/{n}" for n in uninstall.PUBLISHED_SKILLS]
    assert deleted[-1] == "/Shared/cql_databricks" and "/Shared/cql_databricks: already gone" in done
    assert destroyed and ("delete-env", uninstall.BASE_ENVIRONMENT) in destroyed[0]
    assert done[-1] == "bundle resources: destroyed"


def test_it_stops_before_removing_the_workspace_default_base_environment():
    ws, destroyed = _Workspace(default_env=uninstall.BASE_ENVIRONMENT), []
    with pytest.raises(RuntimeError, match="workspace default"):
        uninstall.uninstall(ws, _Sql(), lambda: destroyed.append(1), audience="sandbox", catalog="mine")
    assert destroyed == [] and ("delete-env", uninstall.BASE_ENVIRONMENT) not in ws.calls


def test_the_entry_script_changes_nothing_without_yes():
    script = (_ROOT / "scripts/deploy/uninstall.sh").read_text()
    assert 'yes=()' in script and "--yes) yes=(--yes)" in script


def test_a_catalog_with_no_earlier_releases_tags_is_left_as_it_is():
    """DEPLOY-UNINSTALL: the schemas' tags go with the schemas; a catalog's own name tag is not the deploy's."""
    sql = _Sql([{"tag_name": "cql_databricks_environment", "tag_value": "someone-else"}])
    done = uninstall.uninstall(_Workspace(), sql, lambda: None, audience="sandbox", catalog="mine")
    assert sql.statements == [] and "environment tags on mine: none" in done


def test_a_shared_uninstall_leaves_the_run_log_to_the_bundle():
    """APP-RUN-LOG: the run log's schema is a bundle resource, so nothing drops it before the bundle's destroy."""
    ws, sql, destroyed = _Workspace(), _Sql(), []
    uninstall.uninstall(ws, sql, lambda: destroyed.append(list(sql.statements)), audience="shared", catalog="prod")
    assert destroyed == [[]]
