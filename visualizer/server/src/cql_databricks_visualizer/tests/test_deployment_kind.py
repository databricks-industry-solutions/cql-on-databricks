"""DEPLOY-SANDBOX, APP-RUN-LOG — ``/api/health`` says what kind of deploy this is and whether it keeps the run log,
and a sandbox's runs are never logged."""
from __future__ import annotations

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks_visualizer import calculation_env
from cql_databricks_visualizer.routes import deployment


class _Compiler:
    def capabilities(self):
        return {"version": "synthetic"}


def _health():
    app = FastAPI()
    app.include_router(deployment.router(compiler=_Compiler()))
    return TestClient(app).get("/api/health").json()


def test_a_sandbox_says_its_run_log_is_off(monkeypatch):
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", "sandbox")
    health = _health()
    assert health["deployment"] == "sandbox"
    assert health["runLog"] == {"on": False, "reason": "a sandbox deploy keeps no run log (APP-RUN-LOG, DEPLOY-SANDBOX)"}


def test_a_shared_deploy_keeps_the_run_log(monkeypatch):
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", "shared")
    assert _health()["runLog"] == {"on": True}


@pytest.mark.parametrize("kind, writer", [("sandbox", False), ("shared", True)])
def test_only_a_shared_deploy_writes_the_run_log(monkeypatch, kind, writer):
    """APP-RUN-LOG: a sandbox's visualizer schema stays empty, so its runs hand nothing to the run log's writer."""
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", kind)
    env = calculation_env.calculation_env()
    assert (env.run_log is not calculation_env._no_run_log) is writer
