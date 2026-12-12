"""DEPLOY-SANDBOX, APP-RUN-LOG, CLIENT-ENVIRONMENT — what an App knows about the deploy it belongs to."""
from __future__ import annotations

import pytest

from cql_databricks_common import config, environments


@pytest.mark.parametrize("value, kind, logged", [("sandbox", "sandbox", False), ("shared", "shared", True),
                                                 ("SHARED ", "shared", True), ("", "sandbox", False)])
def test_the_deploy_kind_and_the_run_log(monkeypatch, value, kind, logged):
    """DEPLOY-SANDBOX: the bundle's audience reaches the App; a sandbox keeps no run log (APP-RUN-LOG)."""
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", value)
    assert (config.deployment(), config.run_log_on()) == (kind, logged)


def test_any_other_kind_fails_naming_the_setting(monkeypatch):
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", "personal")
    with pytest.raises(RuntimeError, match="audience to sandbox or shared"):
        config.deployment()


@pytest.mark.parametrize("value, required", [("shared", True), ("sandbox", False)])
def test_a_shared_deploy_requires_governed_environment_tags(monkeypatch, value, required):
    """CLIENT-ENVIRONMENT, DEPLOY-SANDBOX: the process's environment cache refuses ungoverned tags in a shared deploy."""
    monkeypatch.setenv("CQL_DATABRICKS_DEPLOYMENT", value)
    environments.reset_environments()
    try:
        assert environments.process_environments()._require is required
    finally:
        monkeypatch.delenv("CQL_DATABRICKS_DEPLOYMENT")
        environments.reset_environments()
