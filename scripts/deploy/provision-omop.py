"""BIND-VIEWDEF-OMOP — load the example OMOP CDM tables from the default environment's FHIR, as the deployer.

Run by ``scripts/deploy/deploy.sh`` after the default environment is filled (``provision-examples.py``). The bundle
has made the ``omop`` schema, its ``files`` volume and their grants (``databricks.yml``). This runs each
ViewDefinition in ``examples/omop/view-definitions/`` forward over the environment's FHIR tables, writes the OMOP tables
the mapping ``examples/omop/omop-mapping.json`` declares (``cql_databricks.data_bindings.view_definitions.load_omop``),
and copies ``examples/omop/`` into the volume, for notebook 10 to read. The schema has no environment tags: it is not
an environment, and the engine reads it only through the rebuild.

It runs as the deployer: ``DATABRICKS_CONFIG_PROFILE`` names the profile (``deploy.sh`` sets it from
``databricks.local.yml``). Idempotent: every table is replaced. Any failure exits non-zero, which fails the deploy.

    python scripts/deploy/provision-omop.py --catalog <c> [--sandbox-name <name>]
"""
from __future__ import annotations

import argparse
import logging
import os
import sys
from pathlib import Path

#: DATA-ENVIRONMENT-LAYOUT — the schema the OMOP tables live in, after the sandbox prefix, and its volume.
OMOP_SCHEMA, FILES_VOLUME = "omop", "files"


def omop_files(examples: Path) -> dict[str, bytes]:
    """What the OMOP ``files`` volume holds: ``examples/omop/`` as it is, by path in the volume."""
    root = examples / "omop"
    return {str(p.relative_to(root)): p.read_bytes() for p in sorted(root.rglob("*.json"))}


def provision(spark, files, *, catalog: str, examples: Path, prefix: str = "") -> dict[str, int]:
    """BIND-VIEWDEF-OMOP — load the OMOP tables in ``catalog`` from the environment's FHIR, and write the volume's
    files. Returns the counts."""
    from cql_databricks.data_bindings.view_definitions import (load_omop, read_omop_mapping, read_view_definitions,
                                                               run_forward)
    from shipped_sources.environment import data_table
    from shipped_sources.examples import sync_volume

    root = examples / "omop"
    views = read_view_definitions([root / "view-definitions"])
    mapping = read_omop_mapping(root / "omop-mapping.json")
    frames = {v.name: run_forward(spark, v, fhir=data_table(catalog, v.resource, prefix).replace("`", ""))
              for v in views}
    counts = load_omop(spark, f"{catalog}.{prefix}{OMOP_SCHEMA}", mapping=mapping, view_definitions=views,
                       tables=frames)
    done = sync_volume(files, f"/Volumes/{catalog}/{prefix}{OMOP_SCHEMA}/{FILES_VOLUME}", omop_files(examples))
    counts["files"] = done["written"]
    return counts


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--catalog", required=True, help="the default environment's catalog (uc_catalog)")
    parser.add_argument("--sandbox-name", default="", help="a sandbox's name (DEPLOY-SANDBOX)")
    parser.add_argument("--examples", type=Path, default=Path(__file__).resolve().parents[2] / "examples")
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="    %(message)s")

    from databricks.connect import DatabricksSession
    from databricks.sdk import WorkspaceClient

    profile = os.environ.get("DATABRICKS_CONFIG_PROFILE")
    builder = DatabricksSession.builder.profile(profile) if profile else DatabricksSession.builder
    spark = builder.serverless(True).getOrCreate()
    prefix = f"{args.sandbox_name}_" if args.sandbox_name else ""
    counts = provision(spark, WorkspaceClient(profile=profile).files, catalog=args.catalog, examples=args.examples,
                       prefix=prefix)
    print(f"==> BIND-VIEWDEF-OMOP: {args.catalog}.{prefix}{OMOP_SCHEMA}: "
          f"{', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
