"""CLIENT-ENVIRONMENT — the environments this repository ships, by name, and the prefix of each one's schemas.

Two, both over the example patients and measures: **Synthetic Population Nested** (``DATA-SYNTH-EXAMPLE``), the default
environment, which stores each FHIR resource nested, as one row per resource in a table per type; and **Synthetic
Population Normalized** (``DEPLOY-NORMALIZED-ENVIRONMENT``), which stores the same patients as normalized tables in a
schema of its own and gives the engine views over them. The deploy builds both in ``uc_catalog``. An environment's name is the value of
its schemas' ``cql_databricks_environment`` tag (`CLIENT-ENVIRONMENT`), and each environment's schemas are its four
roles' schemas after its prefix (`DATA-ENVIRONMENT-LAYOUT`): ``nested_data``, ``normalized_data``, and so on. A sandbox
puts its own name before both (`DEPLOY-SANDBOX`).
"""
from __future__ import annotations

NESTED_ENVIRONMENT = "synthetic-population-nested"

#: DEPLOY-NORMALIZED-ENVIRONMENT — the example patients, stored as normalized tables.
NORMALIZED_ENVIRONMENT = "synthetic-population-normalized"

#: DATA-ENVIRONMENT-LAYOUT — what each environment's schemas start with, after a sandbox's own prefix.
NESTED_PREFIX = "nested_"
NORMALIZED_PREFIX = "normalized_"

#: DEPLOY-PREFLIGHT — the name an earlier release gave the default environment, so the deploy still recognizes the
#: catalog tags that release left.
EARLIER_DEFAULT_ENVIRONMENT = "synthetic-population-small"


def _named(sandbox_name: str, name: str) -> str:
    return f"{sandbox_name}-{name}" if sandbox_name else name


def nested_environment(sandbox_name: str = "") -> str:
    """DEPLOY-SANDBOX — the default environment's name: ``synthetic-population-nested`` in a shared deploy, and
    ``<sandbox_name>-synthetic-population-nested`` in a sandbox, so two sandboxes' environments never share a name."""
    return _named(sandbox_name, NESTED_ENVIRONMENT)


def normalized_environment(sandbox_name: str = "") -> str:
    """DEPLOY-NORMALIZED-ENVIRONMENT, DEPLOY-SANDBOX — the normalized environment's name, after the sandbox's name as
    :func:`nested_environment` puts it."""
    return _named(sandbox_name, NORMALIZED_ENVIRONMENT)
