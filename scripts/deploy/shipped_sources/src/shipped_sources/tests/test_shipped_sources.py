"""CLIENT-ENVIRONMENT, DATA-SYNTH-EXAMPLE, DEPLOY-NORMALIZED-ENVIRONMENT, DEPLOY-SANDBOX — the environments this
repository ships, by name, and their schemas' prefixes."""
from __future__ import annotations

from shipped_sources.sources import (NESTED_ENVIRONMENT, NESTED_PREFIX, NORMALIZED_ENVIRONMENT, NORMALIZED_PREFIX,
                                     nested_environment, normalized_environment)


def test_the_shipped_environments_have_distinct_names_and_prefixes():
    """One name tagged on two sets of schemas makes one environment, whose doubled tables fail every lookup
    (CLIENT-ENVIRONMENT-RESOLVER), and one prefix would put both environments in the same schemas."""
    assert NESTED_ENVIRONMENT != NORMALIZED_ENVIRONMENT
    assert (NESTED_PREFIX, NORMALIZED_PREFIX) == ("nested_", "normalized_")


def test_a_sandbox_names_its_environments_after_itself():
    """DEPLOY-SANDBOX: two sandboxes whose schemas share a catalog never share an environment name."""
    assert nested_environment() == "synthetic-population-nested"
    assert nested_environment("pat_lee") == "pat_lee-synthetic-population-nested"
    assert normalized_environment() == "synthetic-population-normalized"
    assert normalized_environment("pat_lee") == "pat_lee-synthetic-population-normalized"
