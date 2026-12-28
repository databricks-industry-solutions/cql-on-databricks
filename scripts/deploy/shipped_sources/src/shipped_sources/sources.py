"""CLIENT-ENVIRONMENT — the environments this repository ships, by name.

Three, all fabricated: **Synthetic Population Small** (``DATA-SYNTH-SMALL``), the default environment, which the
deploy builds in ``uc_catalog`` with the patients in ``examples/data`` and the example measures; **Synthetic
Population Small Relational** (``DEPLOY-RELATIONAL-ENVIRONMENT``), the same patients and measures stored as a
relational model, which the deploy builds beside it; and **Synthetic Population Large** (``DATA-SYNTH-LARGE``), an
environment of its own, in schemas of its own, landed by hand. An
environment's name is the value of its schemas' ``cql_databricks_environment`` tag (`CLIENT-ENVIRONMENT`). A sandbox
names its default environment after itself (:func:`small_environment`, `DEPLOY-SANDBOX`).
"""
from __future__ import annotations

SYNTHETIC_SMALL_ENVIRONMENT = "synthetic-population-small"

#: DEPLOY-RELATIONAL-ENVIRONMENT — the small population, stored as a relational model.
SYNTHETIC_SMALL_RELATIONAL_ENVIRONMENT = "synthetic-population-small-relational"

# "Large", not a count: the population grows with each measure's cohort, so a count in the name goes stale.
SYNTHETIC_LARGE_ENVIRONMENT = "synthetic-population-large"


def small_environment(sandbox_name: str = "") -> str:
    """DEPLOY-SANDBOX — the default environment's name: ``synthetic-population-small`` in a shared deploy, and
    ``<sandbox_name>-synthetic-population-small`` in a sandbox, so two sandboxes' environments never share a name."""
    return f"{sandbox_name}-{SYNTHETIC_SMALL_ENVIRONMENT}" if sandbox_name else SYNTHETIC_SMALL_ENVIRONMENT


def small_relational_environment(sandbox_name: str = "") -> str:
    """DEPLOY-RELATIONAL-ENVIRONMENT, DEPLOY-SANDBOX — the relational environment's name, after the sandbox's name as
    :func:`small_environment` puts it."""
    return (f"{sandbox_name}-{SYNTHETIC_SMALL_RELATIONAL_ENVIRONMENT}" if sandbox_name
            else SYNTHETIC_SMALL_RELATIONAL_ENVIRONMENT)
