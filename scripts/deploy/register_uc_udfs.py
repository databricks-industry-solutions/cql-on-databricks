"""SVC-RUNTIME-UDF-UC — register the opaque `cql_*` catalog as persistent Unity Catalog Scala functions, in one SQL
session on the serverless warehouse, from the release's DDL (`DEPLOY-RELEASE-ARTIFACTS`).

The release holds the DDL as a template, ``runtime/uc-ddl.json``, written by ``scripts/release/build.sh`` with
placeholders for the catalog, the schema and the runtime jar's Volume path. This fills them in, adds the registration
marker, a one-row table naming what was registered, and runs every statement in order. Nothing is built, so the laptop
deploy (``register-uc-udfs.sh``) and the workspace installer (`DEPLOY-WORKSPACE-INSTALLER`) run the same statements.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/register_uc_udfs.py --release build/release \\
        --catalog <c> --schema <s> --volume /Volumes/<c>/<s>/<v> --warehouse <id>
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "release"))
from manifest import ReleaseError, read, sha256  # noqa: E402

#: DEPLOY-RELEASE-ARTIFACTS — the DDL template the release build writes, and its placeholders.
TEMPLATE = "runtime/uc-ddl.json"
CATALOG, SCHEMA, JAR = "__CQL_RUNTIME_CATALOG__", "__CQL_RUNTIME_SCHEMA__", "__CQL_UDF_JAR__"


def runtime_jar(release: Path) -> Path:
    """The release's runtime UDF jar, the `java_dependencies` of every function."""
    found = sorted((release / "runtime").glob("cql-databricks-runtime-udf-*.jar"))
    if len(found) != 1:
        raise ReleaseError(f"the release must hold one runtime UDF jar in runtime/, not {[p.name for p in found]}")
    return found[0]


def statements(release: Path, *, catalog: str, schema: str, volume: str) -> list[str]:
    """Every statement, in order: the functions from the template, then the registration marker."""
    for name, value in (("catalog", catalog), ("schema", schema), ("volume", volume)):
        if not value or "`" in value or "'" in value or '"' in value:
            raise ValueError(f"the {name} {value!r} must be set and hold no quote")
    jar = runtime_jar(release)
    jar_path = f"{volume}/udf/{jar.name}"
    template = json.loads((release / TEMPLATE).read_text())
    ddl = [s.replace(CATALOG, catalog).replace(SCHEMA, schema).replace(JAR, jar_path) for s in template]
    left = [s for s in ddl if "__CQL_" in s]
    if left:
        raise ReleaseError(f"{TEMPLATE} holds a placeholder this step does not fill: {left[0][:120]}")
    identity = f"udf-{sha256(jar)[:12]}+release-{read(release)['version']}"
    table = f"`{catalog}`.`{schema}`.udf_registration"
    return ddl + [
        f"CREATE TABLE IF NOT EXISTS {table} (identity STRING, jar STRING, registered_at TIMESTAMP)",
        f"TRUNCATE TABLE {table}",
        f"INSERT INTO {table} VALUES (\"{identity}\", \"{jar_path}\", current_timestamp())",
    ]


def register(workspace, warehouse: str, ddl: list[str], log=print) -> None:
    """Run ``ddl`` in one warehouse session, as the deployer. The first failure stops it, naming the statement."""
    from cql_databricks.data_bindings import ResolverError, warehouse_session

    with warehouse_session(workspace, warehouse) as run:
        for i, statement in enumerate(ddl, 1):
            name = statement.split("`")[5] if statement.count("`") >= 6 else statement[:40]
            try:
                run(statement)
            except ResolverError as error:
                raise RuntimeError(f"[{i}/{len(ddl)}] {name}: {error}") from error
            log(f"    [{i}/{len(ddl)}] {name}: SUCCEEDED")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--release", type=Path, required=True)
    parser.add_argument("--catalog", required=True)
    parser.add_argument("--schema", required=True)
    parser.add_argument("--volume", required=True)
    parser.add_argument("--warehouse", required=True)
    args = parser.parse_args(argv)
    from databricks.sdk import WorkspaceClient
    try:
        ddl = statements(args.release, catalog=args.catalog, schema=args.schema, volume=args.volume)
        register(WorkspaceClient(), args.warehouse, ddl)
    except (ReleaseError, ValueError, RuntimeError) as error:
        print(f"!!! {error}", file=sys.stderr)
        return 1
    print(f"==> done. cql_* registered as persistent UC Scala functions in {args.catalog}.{args.schema}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
