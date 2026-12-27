"""APP-RUN-LOG, DEC-RUN-LOG-LOCATION — create the Explorer run log tables, as the deployer, in a shared deploy.

Run by ``scripts/deploy/deploy.sh`` after the bundle deploy, which creates the ``explorer`` schema and its whole
grant list: the Explorer App's ``USE SCHEMA`` and ``MODIFY``, the readers' ``USE SCHEMA`` and ``SELECT``. A sandbox
keeps no run log, so the deploy does not run this there and its schema stays empty (`DEPLOY-SANDBOX`). Idempotent.
The tables' one definition is ``cql_databricks_explorer.specification.run_log``; the App only inserts and never runs this DDL.

1. ``CREATE TABLE IF NOT EXISTS`` both tables, then migrate a table an earlier deploy made (:data:`RENAMED`), then
   compare their columns with that definition. A table that differs fails the deploy: ``IF NOT EXISTS`` does not
   change an existing table, so a column added to the definition needs a migration here, not a silent mismatch.
2. ``USE CATALOG`` on ``explorer_catalog`` for the readers group: the bundle does not hold the catalog, so it cannot
   grant on it. The Explorer App's ``USE CATALOG`` is ``grant-app-access.sh``'s, the one place an App principal's
   catalog grants are made (`DEPLOY-APP-GRANTS`).

    python scripts/deploy/provision-run-log.py --catalog <explorer_catalog> --warehouse <id> \\
        --readers-group <group>
"""
from __future__ import annotations

import argparse
import sys


#: APP-RUN-LOG — columns an earlier deploy named differently, ``(table, old, new)``. A rename needs Delta column mapping,
#: which upgrades the table's protocol (reader 2, writer 5) once; a reader older than that can no longer read it.
RENAMED: tuple[tuple[str, str, str], ...] = (("runs", "data_source", "environment"),)


def _columns(run, catalog: str) -> dict[str, list[str]]:
    from cql_databricks_explorer.specification import run_log
    rows = run(f"SELECT table_name, column_name FROM `{catalog}`.information_schema.columns "
               "WHERE table_schema = :schema AND table_name IN (:runs, :steps) ORDER BY table_name, ordinal_position",
               {"schema": run_log.SCHEMA, "runs": run_log.RUNS, "steps": run_log.STEPS})
    out: dict[str, list[str]] = {}
    for r in rows:
        out.setdefault(r["table_name"], []).append(r["column_name"])
    return out


def migrate(run, catalog: str) -> list[str]:
    """APP-RUN-LOG — rename each :data:`RENAMED` column a table still has under its old name, and only then: a table
    with the new name, or with both, is left for :func:`column_problems` to judge. Idempotent. Returns what ran."""
    from cql_databricks_explorer.specification import run_log
    columns, ran = _columns(run, catalog), []
    for table, old, new in RENAMED:
        held = columns.get(table, [])
        if old not in held or new in held:
            continue
        name = run_log.table_sql(catalog, table)
        for sql in (f"ALTER TABLE {name} SET TBLPROPERTIES ('delta.columnMapping.mode' = 'name', "
                    "'delta.minReaderVersion' = '2', 'delta.minWriterVersion' = '5')",
                    f"ALTER TABLE {name} RENAME COLUMN `{old}` TO `{new}`"):
            run(sql)
            ran.append(sql)
    return ran


def column_problems(run, catalog: str) -> list[str]:
    """Each way the deployed tables differ from ``run_log``'s column definition; empty when they match."""
    from cql_databricks_explorer.specification import run_log
    rows = run(f"SELECT table_name, column_name, full_data_type FROM `{catalog}`.information_schema.columns "
               "WHERE table_schema = :schema AND table_name IN (:runs, :steps) "
               "ORDER BY table_name, ordinal_position",
               {"schema": run_log.SCHEMA, "runs": run_log.RUNS, "steps": run_log.STEPS})
    problems = []
    for table, columns in ((run_log.RUNS, run_log.RUN_COLUMNS), (run_log.STEPS, run_log.STEP_COLUMNS)):
        found = [(r["column_name"], r["full_data_type"].upper()) for r in rows if r["table_name"] == table]
        if found != list(columns):
            problems.append(f"{catalog}.{run_log.SCHEMA}.{table} has {found}, the definition is {list(columns)}")
    return problems


def provision(run, catalog: str, readers_group: str) -> None:
    """APP-RUN-LOG — the tables in the bundle's ``explorer`` schema, and the readers' ``USE CATALOG``, in a shared
    deploy. Raises on any failure, which fails the deploy."""
    from cql_databricks_explorer.specification import run_log
    if not readers_group:
        raise ValueError("a shared deploy needs the readers group (run_log_readers_group)")
    for ddl in run_log.create_statements(catalog):
        run(ddl)
    migrate(run, catalog)
    problems = column_problems(run, catalog)
    if problems:
        raise RuntimeError("the run log tables do not match their definition; add a migration to this "
                           "script:\n  " + "\n  ".join(problems))
    run(f"GRANT USE CATALOG ON CATALOG `{catalog}` TO `{readers_group}`")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--catalog", required=True, help="explorer_catalog")
    parser.add_argument("--warehouse", required=True)
    parser.add_argument("--readers-group", required=True, help="run_log_readers_group")
    args = parser.parse_args(argv)

    from cql_databricks.data_bindings import warehouse_session
    from cql_databricks_common.workspace import service_principal_client

    # Locally the shared client IS the deployer (`SEC-LOCAL-IDENTITY`): the profile's OAuth.
    w = service_principal_client()
    # RUN-CLIENT-WAREHOUSE-CONNECTOR — one warehouse session for the provisioning, closed at its end.
    with warehouse_session(w, args.warehouse) as run:
        provision(run, args.catalog, args.readers_group)
    print(f"==> APP-RUN-LOG: {args.catalog}.explorer.runs and run_steps current; USE CATALOG to {args.readers_group}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
