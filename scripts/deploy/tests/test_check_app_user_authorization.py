"""DEPLOY-APP-USER-AUTHORIZATION — after the Apps start, each one's declared user scopes are in effect."""
from __future__ import annotations

import importlib.util
from pathlib import Path
from types import SimpleNamespace as NS

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("check_app_user_authorization",
                                               _ROOT / "scripts/deploy/check_app_user_authorization.py")
check_auth = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_auth)


def _workspace(apps):
    return NS(apps=NS(get=lambda name: apps[name]))


def test_apps_whose_scopes_are_in_effect_pass():
    ws = _workspace({"viz": NS(user_api_scopes=["sql", "files"], effective_user_api_scopes=["files", "sql", "x"])})
    assert check_auth.check(ws, ["viz"]) == []


def test_user_authorization_off_leaves_the_scopes_out_and_fails():
    ws = _workspace({"viz": NS(user_api_scopes=["sql", "files"], effective_user_api_scopes=None),
                     "agent": NS(user_api_scopes=["sql"], effective_user_api_scopes=["sql"])})
    assert check_auth.check(ws, ["viz", "agent"]) == ["viz: user scopes not in effect: sql, files"]


def test_the_deploy_runs_the_check_after_the_apps_start():
    deploy = (_ROOT / "scripts/deploy/deploy.sh").read_text()
    assert deploy.index("check_app_user_authorization.py") > deploy.index("databricks bundle run \"$app\"")
