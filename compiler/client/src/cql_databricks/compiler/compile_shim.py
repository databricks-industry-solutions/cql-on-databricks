"""The `cql_*` catalog discovery that feeds the notebook compile (`SVC-NOTEBOOK-RUNTIME-BIND`).

The compiled script needs no client-side adaptation: a barrier is a temporary table, which a warehouse and serverless
both run (`DATA-MATERIALIZE-STORAGE`).

**UDF schema qualification is ordinary configuration**, set in :func:`~cql_databricks.compiler.zeroconfig.connect`
as a first-class field rather than mutating the request body. The client's ``.udf_schema(...)`` method sends
``runtime.schema`` as a field, with no body mutation.

The UDF schema is DISCOVERED, not configured: UC itself records where the catalog was registered, so
:func:`discover_udf_schema` asks ``system.information_schema.routines``. That keeps
`SVC-ZERO-CONFIG-NOTEBOOK` intact — a notebook names no catalog, no schema, and no endpoint.
"""
from __future__ import annotations

# One `cql_*` function locates the whole catalog: the deploy registers all nine into a single schema
# (`scripts/deploy/register-uc-udfs.sh`, SVC-RUNTIME-UDF-UC), so whichever schema holds this one holds them all.
_PROBE_UDF = "cql_age_at"


def discover_udf_schema(spark) -> str:
    """The ``catalog.schema`` holding the registered ``cql_*`` UC function catalog (`SVC-RUNTIME-UDF-UC`).

    Asks Unity Catalog where the catalog actually landed rather than taking it as configuration — UC's own
    ``system.information_schema.routines`` is the record of the deploy, so a notebook needs no catalog
    name (`SVC-ZERO-CONFIG-NOTEBOOK`). Raises when the catalog is absent: an unregistered ``cql_*`` catalog
    means every temporal / quantity / age operator fails later with an opaque ``UNRESOLVED_ROUTINE``, so it
    is reported here with the fix (`CORE-NO-SILENT-MISLOWER`)."""
    if spark is None:
        raise RuntimeError(
            "cannot discover the cql_* UDF catalog without a Spark session — call connect(spark) from a "
            "Databricks notebook or job, or pass udf_schema='<catalog>.<schema>' explicitly.")
    rows = spark.sql(
        "SELECT routine_catalog, routine_schema FROM system.information_schema.routines "
        f"WHERE routine_name = '{_PROBE_UDF}'").collect()
    if not rows:
        raise RuntimeError(
            f"the cql_* UDF catalog is not registered in Unity Catalog (no '{_PROBE_UDF}' in "
            "system.information_schema.routines). Deploy it with scripts/deploy/register-uc-udfs.sh "
            "(SVC-RUNTIME-UDF-UC), or pass udf_schema='<catalog>.<schema>' explicitly.")
    return f"{rows[0]['routine_catalog']}.{rows[0]['routine_schema']}"
