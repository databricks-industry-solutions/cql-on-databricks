"""CLIENT-ENVIRONMENT — the environments this repository ships, by name.

Two, both fabricated: **Synthetic Population Small** (``DATA-SYNTH-SMALL``), the default environment, which the
deploy builds in ``uc_catalog`` with the patients in ``examples/data`` and the example measures; and **Synthetic
Population Large** (``DATA-SYNTH-LARGE``), an environment of its own, in schemas of its own, landed by hand. An
environment's name is the value of its schemas' ``cql_databricks_environment`` tag (`CLIENT-ENVIRONMENT`). A sandbox
names its default environment after itself (:func:`small_environment`, `DEPLOY-SANDBOX`).
"""
from __future__ import annotations

SYNTHETIC_SMALL_ENVIRONMENT = "synthetic-population-small"

# "Large", not a count: the population grows with each measure's cohort, so a count in the name goes stale.
SYNTHETIC_LARGE_ENVIRONMENT = "synthetic-population-large"


def small_environment(sandbox_name: str = "") -> str:
    """DEPLOY-SANDBOX — the default environment's name: ``synthetic-population-small`` in a shared deploy, and
    ``<sandbox_name>-synthetic-population-small`` in a sandbox, so two sandboxes' environments never share a name."""
    return f"{sandbox_name}-{SYNTHETIC_SMALL_ENVIRONMENT}" if sandbox_name else SYNTHETIC_SMALL_ENVIRONMENT
