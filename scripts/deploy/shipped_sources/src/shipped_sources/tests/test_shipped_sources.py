"""CLIENT-ENVIRONMENT, DATA-SYNTH-SMALL, DATA-SYNTH-LARGE, DEPLOY-SANDBOX — the environments this repository ships, by
name."""
from __future__ import annotations

from shipped_sources.sources import SYNTHETIC_LARGE_ENVIRONMENT, SYNTHETIC_SMALL_ENVIRONMENT, small_environment


def test_the_shipped_environments_have_distinct_names():
    """One name tagged on two sets of schemas makes one environment, whose doubled tables fail every lookup
    (CLIENT-ENVIRONMENT-RESOLVER)."""
    assert SYNTHETIC_SMALL_ENVIRONMENT != SYNTHETIC_LARGE_ENVIRONMENT


def test_a_sandbox_names_its_environment_after_itself():
    """DEPLOY-SANDBOX: two sandboxes whose schemas share a catalog never share an environment name."""
    assert small_environment() == "synthetic-population-small"
    assert small_environment("pat_lee") == "pat_lee-synthetic-population-small"
