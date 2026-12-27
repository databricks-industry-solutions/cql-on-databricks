"""DATA-CANONICAL-MODEL, DATA-CANONICAL-PROJECTION — build the example canonical model from the default environment's
FHIR, and publish its views, as the deployer.

Run by ``scripts/deploy/deploy.sh`` after the default environment is filled (``provision-examples.py``). The bundle
has made the ``canonical``, ``canonical_fhir`` and ``canonical_omop`` schemas, the ``files`` volume and their grants
(``databricks.yml``). This builds every table of ``examples/canonical/model.json`` in ``canonical`` from the
environment's FHIR tables (``build_canonical``), writes the FHIR views in ``canonical_fhir`` (``publish_fhir_views``),
the ``event`` view in ``canonical`` and the OMOP views in ``canonical_omop`` (``publish_views``), and copies
``examples/canonical/`` into the volume, for notebook 10 to read. The schemas have no environment tags: they are not
an environment.

It runs as the deployer: ``DATABRICKS_CONFIG_PROFILE`` names the profile (``deploy.sh`` sets it from
``databricks.local.yml``). Idempotent: every table and view is replaced. Any failure exits non-zero, which fails the
deploy.

    python scripts/deploy/provision-canonical.py --catalog <c> [--sandbox-name <name>]
"""
from __future__ import annotations

import argparse
import logging
import os
import sys
from pathlib import Path

#: DATA-CANONICAL-MODEL — the schemas, after the sandbox prefix, and the volume of the model's files.
CANONICAL, CANONICAL_FHIR, CANONICAL_OMOP, FILES_VOLUME = "canonical", "canonical_fhir", "canonical_omop", "files"


def canonical_files(examples: Path) -> dict[str, bytes]:
    """What the volume holds: ``examples/canonical/`` as it is, by path in the volume."""
    root = examples / "canonical"
    return {str(p.relative_to(root)): p.read_bytes() for p in sorted(root.rglob("*")) if p.suffix in (".json", ".sql")}


def provision(spark, files, *, catalog: str, examples: Path, prefix: str = "") -> dict[str, int]:
    """DATA-CANONICAL-MODEL — build the model in ``catalog`` from the environment's FHIR, publish its views, and write
    the volume's files. Returns the row count of each table, and how many views and files were written."""
    from cql_databricks.data_bindings.view_definitions import (build_canonical, publish_fhir_views, publish_views,
                                                               read_canonical_model)
    from shipped_sources.environment import data_table
    from shipped_sources.examples import sync_volume

    root = examples / "canonical"
    model = read_canonical_model(root)
    canonical = f"{catalog}.{prefix}{CANONICAL}"
    fhir = {t.resource: data_table(catalog, t.resource, prefix).replace("`", "") for t in model.resource_tables()}
    counts = build_canonical(spark, model, fhir=fhir, schema=canonical)
    views = publish_fhir_views(spark, model, canonical=canonical, schema=f"{catalog}.{prefix}{CANONICAL_FHIR}")
    views = list(views.values()) + publish_views(spark, root / "projections", schema=canonical, canonical=canonical)
    views += publish_views(spark, root / "projections" / "omop", schema=f"{catalog}.{prefix}{CANONICAL_OMOP}",
                           canonical=canonical)
    done = sync_volume(files, f"/Volumes/{catalog}/{prefix}{CANONICAL}/{FILES_VOLUME}", canonical_files(examples))
    return counts | {"views": len(views), "files": done["written"]}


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
    # DATA-CANONICAL-PROMOTE: start, end and recorded are TIMESTAMPs in UTC.
    spark.conf.set("spark.sql.session.timeZone", "UTC")
    prefix = f"{args.sandbox_name}_" if args.sandbox_name else ""
    counts = provision(spark, WorkspaceClient(profile=profile).files, catalog=args.catalog, examples=args.examples,
                       prefix=prefix)
    print(f"==> DATA-CANONICAL-MODEL: {args.catalog}.{prefix}{CANONICAL}: "
          f"{', '.join(f'{k}={v}' for k, v in sorted(counts.items()))}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
