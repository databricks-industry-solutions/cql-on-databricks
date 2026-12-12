"""DEPLOY-DEFAULT-ENVIRONMENT, CONTENT-EXAMPLE-PRELOAD — fill the default environment in ``uc_catalog``, as the
deployer.

Run by ``scripts/deploy/deploy.sh`` after the Apps start. The bundle has made the environment's schemas and their
grants (``databricks.yml``). This fills them (``shipped_sources.environment.fill``): the example measures and their
value sets in ``knowledge`` through the import (``CONTENT-IMPORT-MEASURES``) and the
synthetic small population in ``data`` (``DATA-SYNTH-SMALL``), from ``examples/`` (``shipped_sources.examples``,
``DEPLOY-SHIPPED-SOURCES``); the same content as files in each schema's ``files`` volume, first; and each schema's name
and role tags, default only if no other environment the deployer can see is the default already. Then the two grants a
bundle cannot make: ``USE CATALOG`` for the App users' group, on a catalog the bundle does not hold, and ``MANAGE`` on
the draft schema for the maintenance principal, which ``deploy.sh`` creates.

It runs as the deployer: ``DATABRICKS_CONFIG_PROFILE`` names the profile (``deploy.sh`` sets it from
``databricks.local.yml``). Idempotent. Any failure exits non-zero, which fails the deploy.

    python scripts/deploy/provision-examples.py --catalog <c> --users-group <g> --maintenance-principal <id>
    python scripts/deploy/provision-examples.py --catalog <c> --audience sandbox --sandbox-name <name>

A sandbox (``DEPLOY-SANDBOX``) makes neither grant: only the deployer reads the environment, and it has no maintenance
principal. Its schemas start with ``<sandbox-name>_``, and its environment is ``<sandbox-name>-synthetic-population-small``.
"""
from __future__ import annotations

import argparse
import logging
import os
import sys
from pathlib import Path

#: The period the example patients' data covers (`DATA-CONTRACT` validity tags on each data table).
EXAMPLE_VALID_FROM, EXAMPLE_VALID_TO = "2025-01-01", "2027-12-31"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--catalog", required=True, help="the default environment's catalog (uc_catalog)")
    parser.add_argument("--users-group", default="", help="app_users_group: USE CATALOG, to read the environment")
    parser.add_argument("--maintenance-principal", default="",
                        help="the maintenance Job's principal: MANAGE on the draft schema (RUN-CLIENT-MAINTENANCE)")
    parser.add_argument("--audience", choices=("sandbox", "shared"), default="shared", help="DEPLOY-SANDBOX")
    parser.add_argument("--sandbox-name", default="", help="a sandbox's name (DEPLOY-SANDBOX)")
    parser.add_argument("--examples", type=Path, default=Path(__file__).resolve().parents[2] / "examples")
    args = parser.parse_args(argv)
    grantees = (args.users_group, args.maintenance_principal)
    if args.audience == "shared" and not all(grantees):
        parser.error("a shared deploy needs --users-group and --maintenance-principal")
    if args.audience == "sandbox" and any(grantees):
        parser.error("a sandbox grants nobody: pass neither --users-group nor --maintenance-principal")
    if (args.audience == "sandbox") != bool(args.sandbox_name):
        parser.error("a sandbox needs --sandbox-name, and a shared deploy takes none")
    prefix = f"{args.sandbox_name}_" if args.sandbox_name else ""
    logging.basicConfig(level=logging.INFO, format="    %(message)s")

    from cql_databricks.data_bindings.runner import spark_runner
    from databricks.connect import DatabricksSession
    from shipped_sources.environment import catalog_grant, fill, maintenance_grant
    from databricks.sdk import WorkspaceClient
    from shipped_sources.examples import load_examples, publish_example_files
    from shipped_sources.sources import small_environment

    profile = os.environ.get("DATABRICKS_CONFIG_PROFILE")
    builder = DatabricksSession.builder.profile(profile) if profile else DatabricksSession.builder
    spark = builder.serverless(True).getOrCreate()
    name = small_environment(args.sandbox_name)
    # DEPLOY-DEFAULT-ENVIRONMENT — the files before the tables, so the tags are still written last.
    files = publish_example_files(WorkspaceClient(profile=profile).files, catalog=args.catalog, examples=args.examples,
                                  prefix=prefix)
    counts = fill(spark.sql, spark_runner(spark), catalog=args.catalog, name=name, default=True, prefix=prefix,
                  load=lambda: load_examples(spark, catalog=args.catalog, examples=args.examples,
                                             valid_from=EXAMPLE_VALID_FROM, valid_to=EXAMPLE_VALID_TO, prefix=prefix))
    if args.audience == "shared":
        spark.sql(catalog_grant(args.catalog, args.users_group))
        spark.sql(maintenance_grant(args.catalog, args.maintenance_principal))
    counts.update(files)
    print(f"==> DEPLOY-DEFAULT-ENVIRONMENT: {name} in {args.catalog} (schemas {prefix}*): "
          f"{', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
