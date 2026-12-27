"""APP-GENIE-PANEL, DEPLOY-WITHOUT-ADMIN — the deploy's check that the deployer can reach Genie One's View."""
from __future__ import annotations

import importlib.util
from pathlib import Path

import pytest

from cql_databricks_explorer.specification.genie_one import GenieOneError

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("check_genie_one", _ROOT / "scripts/deploy/check_genie_one.py")
check_genie_one = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_genie_one)


class _Genie:
    def __init__(self, tools=None, error=None):
        self.tools, self.error = tools or [], error

    def request(self, client, method, params=None):
        assert method == "tools/list"
        if self.error:
            raise self.error
        return {"tools": [{"name": n} for n in self.tools]}


def test_a_session_that_offers_view_ask_passes():
    assert "view_ask" in check_genie_one.check(object(), _Genie(["genie_ask", "view_ask"]))


def test_a_session_without_view_ask_stops_the_deploy():
    with pytest.raises(GenieOneError, match="no view_ask"):
        check_genie_one.check(object(), _Genie(["genie_ask"]))


def test_genies_refusal_stops_the_deploy_with_its_message(monkeypatch, capsys):
    monkeypatch.setattr(check_genie_one, "WorkspaceClient", lambda: object())
    monkeypatch.setattr(check_genie_one, "GenieOneClient",
                        lambda: _Genie(error=GenieOneError("refused tools/list (403): no EXECUTE")))
    assert check_genie_one.main() == 1
    err = capsys.readouterr().err
    assert "no EXECUTE" in err and "genie_panel to false" in err


def test_the_deploy_runs_the_check_only_when_the_panel_is_on():
    deploy = (_ROOT / "scripts/deploy/deploy.sh").read_text()
    assert "check_genie_one.py" in deploy
    assert 'export BUNDLE_VAR_genie_panel="${_genie_panel}"' in deploy
