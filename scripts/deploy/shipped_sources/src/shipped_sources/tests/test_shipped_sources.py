"""CLIENT-ENVIRONMENT, DATA-SYNTH-EXAMPLE, DEPLOY-SANDBOX — the environment this repository ships, by name."""
from __future__ import annotations

from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT, earlier_environment_name, environment_name


def test_a_sandbox_names_its_environment_after_itself():
    """DEPLOY-SANDBOX: two sandboxes whose schemas share a catalog never share an environment name."""
    assert environment_name() == "synthetic-population"
    assert environment_name("pat_lee") == "pat_lee-synthetic-population"


def test_the_earlier_name_is_the_releases_own_under_the_sandboxs_name():
    """DEPLOY-PREFLIGHT: the name an earlier release tagged the same schemas with, which the deploy tags again."""
    assert earlier_environment_name() == EARLIER_DEFAULT_ENVIRONMENT == "synthetic-population-small"
    assert earlier_environment_name("pat_lee") == "pat_lee-synthetic-population-small"
    assert environment_name() != EARLIER_DEFAULT_ENVIRONMENT
