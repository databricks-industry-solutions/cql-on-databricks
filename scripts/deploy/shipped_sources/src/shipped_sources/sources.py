"""CLIENT-ENVIRONMENT — the environment this repository ships, by name.

One environment over the example patients and measures, **Synthetic Population** (``DATA-SYNTH-EXAMPLE``), the
default. Its data is stored as normalized tables in the data model schema, and its data schema holds one materialized
view per FHIR type that rebuilds the data contract from them (`DEPLOY-DATA-MODEL`). The deploy builds it in
``uc_catalog``. An environment's name is the value of its schemas' ``cql_databricks_environment`` tag
(`CLIENT-ENVIRONMENT`), and its schemas are its four roles' schemas, ``data``, ``knowledge``, ``results`` and
``draft_results`` (`DATA-ENVIRONMENT-LAYOUT`). A sandbox puts its own name before each (`DEPLOY-SANDBOX`).
"""
from __future__ import annotations

ENVIRONMENT = "synthetic-population"

#: DEPLOY-PREFLIGHT — the name an earlier release gave the same schemas, so the deploy still recognizes the tags that
#: release left and tags those schemas again.
EARLIER_DEFAULT_ENVIRONMENT = "synthetic-population-small"


def _named(sandbox_name: str, name: str) -> str:
    return f"{sandbox_name}-{name}" if sandbox_name else name


def environment_name(sandbox_name: str = "") -> str:
    """DEPLOY-SANDBOX — the default environment's name: ``synthetic-population`` in a shared deploy, and
    ``<sandbox_name>-synthetic-population`` in a sandbox, so two sandboxes' environments never share a name."""
    return _named(sandbox_name, ENVIRONMENT)


def earlier_environment_name(sandbox_name: str = "") -> str:
    """DEPLOY-PREFLIGHT — the name an earlier release gave the same schemas, after the sandbox's name as
    :func:`environment_name` puts it."""
    return _named(sandbox_name, EARLIER_DEFAULT_ENVIRONMENT)
