"""DEPLOY-DEFAULT-ENVIRONMENT, CONTENT-EXAMPLE-PRELOAD, DEPLOY-DATA-MODEL — fill the default environment in
``uc_catalog``, as the deployer.

Run by ``scripts/deploy/deploy.sh`` after the Apps start. The bundle has made the environment's schemas and their
grants (``databricks.yml``). This fills them (``shipped_sources.environment.fill``): the example measures and their
value sets in ``knowledge`` through the import (``CONTENT-IMPORT-MEASURES``); the example patients
(``DATA-SYNTH-EXAMPLE``), from ``examples/`` (``shipped_sources.examples``, ``DEPLOY-SHIPPED-SOURCES``), stored as the
data model's tables in ``data_model`` with one materialized view per type in ``data`` that rebuilds them, checked row
for row against the pre-shredded FHIR (``shipped_sources.data_model``); the same content as files in each schema's
``files`` volume, first; and each schema's name and role tags, default only if no other environment the deployer can
see is the default already. Then the grants a bundle cannot make: ``USE CATALOG`` for the App users' group, on a
catalog the bundle does not hold, and ``MANAGE`` on the draft schema for the maintenance principal, which
``deploy.sh`` creates.

It runs as the deployer: ``DATABRICKS_CONFIG_PROFILE`` names the profile (``deploy.sh`` sets it from
``databricks.local.yml``). Idempotent. Any failure exits non-zero, which fails the deploy.

    python scripts/deploy/provision-examples.py --catalog <c> --users-group <g> --maintenance-principal <id>
    python scripts/deploy/provision-examples.py --catalog <c> --audience sandbox --sandbox-name <name>

A sandbox (``DEPLOY-SANDBOX``) makes none of those grants: only the deployer reads the environment, and it has no
maintenance principal. Its schemas start with ``<sandbox-name>_``, and its environment is
``<sandbox-name>-synthetic-population``.
"""
from __future__ import annotations

import argparse
import logging
import os
import sys
from pathlib import Path

log = logging.getLogger("provision_examples")

#: The period the example patients' data covers (`DATA-CONTRACT` validity tags on each data table).
EXAMPLE_VALID_FROM, EXAMPLE_VALID_TO = "2025-01-01", "2027-12-31"


def provision(spark, files, *, catalog: str, examples: Path, sandbox_name: str = "", users_group: str = "",
              maintenance_principal: str = "") -> tuple[str, dict]:
    """DEPLOY-DEFAULT-ENVIRONMENT, DEPLOY-DATA-MODEL — fill the default environment on ``spark``, as its caller, and
    make a shared deploy's grants. ``files`` is the Files API of the deployer's workspace client. Returns the
    environment's name and its counts. The laptop deploy (``main``) and the workspace installer
    (`DEPLOY-WORKSPACE-INSTALLER`) run this one step."""
    from cql_databricks.data_bindings.runner import spark_runner
    from shipped_sources.environment import catalog_grant, fill, maintenance_grant
    from shipped_sources.examples import load_examples, publish_example_files
    from shipped_sources.sources import earlier_environment_name, environment_name

    # DEPLOY-SANDBOX — a shared deploy is the one that grants: a sandbox, named or not, grants nobody.
    shared = bool(users_group or maintenance_principal)
    if shared and not (users_group and maintenance_principal):
        raise ValueError("a shared deploy needs users_group and maintenance_principal, and a sandbox grants nobody")
    if shared and sandbox_name:
        raise ValueError("a shared deploy keeps its schema names, so it takes no sandbox name")
    prefix = f"{sandbox_name}_" if sandbox_name else ""
    name = environment_name(sandbox_name)
    # DEPLOY-DEFAULT-ENVIRONMENT — the files before the tables, so the tags are still written last.
    counts = publish_example_files(files, catalog=catalog, examples=examples, prefix=prefix)
    counts.update(fill(spark.sql, spark_runner(spark), catalog=catalog, name=name, default=True, prefix=prefix,
                       earlier_name=earlier_environment_name(sandbox_name),
                       load=lambda: load_examples(spark, catalog=catalog, examples=examples,
                                                  valid_from=EXAMPLE_VALID_FROM, valid_to=EXAMPLE_VALID_TO,
                                                  prefix=prefix)))
    if shared:
        spark.sql(catalog_grant(catalog, users_group))
        spark.sql(maintenance_grant(catalog, maintenance_principal, prefix))
    return name, counts


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--catalog", required=True, help="the default environment's catalog (uc_catalog)")
    parser.add_argument("--users-group", default="", help="app_users_group: USE CATALOG, to read the environment")
    parser.add_argument("--maintenance-principal", default="",
                        help="the maintenance Job's principal: MANAGE on the draft schema (RUN-CLIENT-MAINTENANCE)")
    parser.add_argument("--audience", choices=("sandbox", "shared"), default="shared", help="DEPLOY-SANDBOX")
    parser.add_argument("--sandbox-name", default="",
                        help="a sandbox's name, which prefixes its schemas; none for a sandbox with no name "
                             "(DEPLOY-SANDBOX)")
    parser.add_argument("--examples", type=Path, default=Path(__file__).resolve().parents[2] / "examples")
    args = parser.parse_args(argv)
    grantees = (args.users_group, args.maintenance_principal)
    if args.audience == "shared" and not all(grantees):
        parser.error("a shared deploy needs --users-group and --maintenance-principal")
    if args.audience == "sandbox" and any(grantees):
        parser.error("a sandbox grants nobody: pass neither --users-group nor --maintenance-principal")
    if args.audience == "shared" and args.sandbox_name:
        parser.error("a shared deploy takes no --sandbox-name: it keeps its schema names")
    logging.basicConfig(level=logging.INFO, format="    %(message)s")

    from databricks.connect import DatabricksSession
    from databricks.sdk import WorkspaceClient

    profile = os.environ.get("DATABRICKS_CONFIG_PROFILE")
    builder = DatabricksSession.builder.profile(profile) if profile else DatabricksSession.builder
    spark = builder.serverless(True).getOrCreate()
    name, counts = provision(spark, WorkspaceClient(profile=profile).files, catalog=args.catalog,
                             examples=args.examples, sandbox_name=args.sandbox_name, users_group=args.users_group,
                             maintenance_principal=args.maintenance_principal)
    prefix = f"{args.sandbox_name}_" if args.sandbox_name else ""
    print(f"==> DEPLOY-DEFAULT-ENVIRONMENT: {name} in {args.catalog} (schemas {prefix}*): "
          f"{', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
