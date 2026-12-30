"""DEPLOY-DEFAULT-ENVIRONMENT, CONTENT-EXAMPLE-PRELOAD, DEPLOY-NORMALIZED-ENVIRONMENT — fill the nested environment, the
default, in ``uc_catalog``, and the normalized environment beside it, as the deployer.

Run by ``scripts/deploy/deploy.sh`` after the Apps start. The bundle has made both environments' schemas and their
grants (``databricks.yml``). This fills the nested environment's (``shipped_sources.environment.fill``): the example
measures and their value sets in ``nested_knowledge`` through the import (``CONTENT-IMPORT-MEASURES``) and the example
patients in ``nested_data`` (``DATA-SYNTH-EXAMPLE``), from ``examples/`` (``shipped_sources.examples``,
``DEPLOY-SHIPPED-SOURCES``); the same content as files in each schema's ``files`` volume, first; and each schema's name
and role tags, default only if no other environment the deployer can see is the default already.

Then the normalized environment (``shipped_sources.normalized``): the nested environment's data stored as tables in
``normalized_data_model``, the views in ``normalized_data`` that rebuild it, checked row for row against the nested data
tables, the same example measures in ``normalized_knowledge``, and its tags, never the default. Then the grants a
bundle cannot make: ``USE CATALOG`` for the App users' group, on a catalog the bundle does not hold, and ``MANAGE`` on
each draft schema for the maintenance principal, which ``deploy.sh`` creates.

It runs as the deployer: ``DATABRICKS_CONFIG_PROFILE`` names the profile (``deploy.sh`` sets it from
``databricks.local.yml``). Idempotent. Any failure exits non-zero, which fails the deploy.

    python scripts/deploy/provision-examples.py --catalog <c> --users-group <g> --maintenance-principal <id>
    python scripts/deploy/provision-examples.py --catalog <c> --audience sandbox --sandbox-name <name>

A sandbox (``DEPLOY-SANDBOX``) makes none of those grants: only the deployer reads the environments, and it has no
maintenance principal. Its schemas start with ``<sandbox-name>_``, and its environments are
``<sandbox-name>-synthetic-population-nested`` and ``<sandbox-name>-synthetic-population-normalized``.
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
    """DEPLOY-DEFAULT-ENVIRONMENT, DEPLOY-NORMALIZED-ENVIRONMENT — fill the nested environment on ``spark``, as its
    caller, then the normalized environment from it, and make a shared deploy's grants. ``files`` is the Files API of
    the deployer's workspace client. Returns the nested environment's name and its counts. The laptop deploy
    (``main``) and the workspace installer (`DEPLOY-WORKSPACE-INSTALLER`) run this one step."""
    from cql_databricks.data_bindings.runner import spark_runner
    from shipped_sources import normalized
    from shipped_sources.environment import catalog_grant, fill, maintenance_grant
    from shipped_sources.examples import import_example_measures, load_examples, publish_example_files
    from shipped_sources.sources import NESTED_PREFIX, NORMALIZED_PREFIX, nested_environment, normalized_environment

    shared = not sandbox_name
    if shared != bool(users_group and maintenance_principal):
        raise ValueError("a shared deploy needs users_group and maintenance_principal, and a sandbox grants nobody")
    prefix = f"{sandbox_name}_" if sandbox_name else ""
    nested = prefix + NESTED_PREFIX
    name = nested_environment(sandbox_name)
    # DEPLOY-DEFAULT-ENVIRONMENT — the files before the tables, so the tags are still written last.
    counts = publish_example_files(files, catalog=catalog, examples=examples, prefix=nested)
    counts.update(fill(spark.sql, spark_runner(spark), catalog=catalog, name=name, default=True, prefix=nested,
                       load=lambda: load_examples(spark, catalog=catalog, examples=examples,
                                                  valid_from=EXAMPLE_VALID_FROM, valid_to=EXAMPLE_VALID_TO,
                                                  prefix=nested)))
    # DEPLOY-NORMALIZED-ENVIRONMENT — after the nested environment, whose data tables it is built from.
    norm_name = normalized_environment(sandbox_name)
    norm_counts = fill(spark.sql, spark_runner(spark), catalog=catalog, name=norm_name, default=False,
                       prefix=prefix + NORMALIZED_PREFIX,
                       load=lambda: normalized.load(spark, catalog=catalog, prefix=prefix, knowledge=lambda p: (
                           import_example_measures(spark, catalog=catalog, examples=examples, prefix=p))))
    log.info("%s: %s", norm_name, ", ".join(f"{k}={v}" for k, v in sorted(norm_counts.items())))
    if shared:
        spark.sql(catalog_grant(catalog, users_group))
        for environment_prefix in (nested, prefix + NORMALIZED_PREFIX):
            spark.sql(maintenance_grant(catalog, maintenance_principal, environment_prefix))
    return name, counts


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
    print(f"==> DEPLOY-DEFAULT-ENVIRONMENT: {name} in {args.catalog} (schemas {prefix}nested_*): "
          f"{', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
