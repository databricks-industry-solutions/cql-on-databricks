"""L1 unit tests for the notebook compile shim (SVC-NOTEBOOK-RUNTIME-BIND): UC-backed discovery of the udf schema.

The compiled script needs no adaptation, as a barrier is a temporary table (`DATA-MATERIALIZE-STORAGE`). The
`sources.udfs.schema` injection is not done here: the OSS client owns that knob (`.udf_schema()`, EMIT-UDF-QUALIFY).
No workspace and no Spark: the Spark session is a stub.
"""
import unittest
from unittest import mock

from cql_databricks.compiler.compile_shim import discover_udf_schema


class _Row(dict):
    """A stand-in for a Spark Row — indexable by column name, which is all the discovery reads."""


class _Spark:
    """A Spark session stub returning fixed rows for the discovery query."""

    def __init__(self, rows):
        self._rows = rows
        self.sql_seen = None

    def sql(self, text):
        self.sql_seen = text
        return mock.Mock(collect=lambda: self._rows)


class DiscoverUdfSchemaTest(unittest.TestCase):
    """The `cql_*` catalog's location is READ FROM UC, so a notebook names no catalog
    (SVC-ZERO-CONFIG-NOTEBOOK)."""

    def test_resolves_catalog_and_schema_from_information_schema(self):
        spark = _Spark([_Row(routine_catalog="acme", routine_schema="runtime")])
        self.assertEqual(discover_udf_schema(spark), "acme.runtime")
        self.assertIn("system.information_schema.routines", spark.sql_seen)
        self.assertIn("cql_age_at", spark.sql_seen)

    def test_unregistered_catalog_is_loud(self):
        """An absent catalog fails HERE with the fix, not later as an opaque UNRESOLVED_ROUTINE
        (CORE-NO-SILENT-MISLOWER)."""
        with self.assertRaises(RuntimeError) as ctx:
            discover_udf_schema(_Spark([]))
        self.assertIn("register-uc-udfs.sh", str(ctx.exception))

    def test_no_session_is_loud(self):
        with self.assertRaises(RuntimeError) as ctx:
            discover_udf_schema(None)
        self.assertIn("Spark session", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
