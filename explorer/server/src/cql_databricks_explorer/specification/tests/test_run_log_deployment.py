"""APP-RUN-LOG, DEPLOY-SANDBOX — a sandbox's runs are never logged."""
from __future__ import annotations

import pytest

from cql_databricks_explorer.specification import calculation_env
from cql_databricks_explorer.specification.data_bindings import app_contents


@pytest.mark.parametrize("kind, writer", [("sandbox", False), ("shared", True)])
def test_only_a_shared_deploy_writes_the_run_log(monkeypatch, kind, writer):
    """APP-RUN-LOG: a sandbox's explorer schema stays empty, so its runs hand nothing to the run log's writer."""
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", kind)
    env = calculation_env.calculation_env(app_contents())
    assert (env.run_log is not calculation_env._no_run_log) is writer
