"""DATA-MATERIALIZE-STORAGE, EMIT-SQL-VALUE-COLUMN, BUILD-CLIENT-SESSION: ``exec()`` reads a define stored as a table
barrier, single-target and multi-target, on a local Spark Connect server.

With ``materialize.as = table`` the compiler stores each barrier as a table in ``materialize.schema`` and publishes the
define's object as ``<schema>.<object>``. A population always materializes, so this library's two defines are both
table barriers.

LIVE: it needs the local compile host and a Spark Connect server, so it skips unless
``CQL_DATABRICKS_COMPILE_ENDPOINT`` names the host. ``CQL_DATABRICKS_CONNECT`` names the server (default
``sc://localhost:15002``). From the repository root::

    ./gradlew :compiler:conformance:connectServer
    ./gradlew :compiler:service:runCompileHost -Dcqldatabricks.hostPort=8765
    cd compiler/client && CQL_DATABRICKS_COMPILE_ENDPOINT=http://127.0.0.1:8765 \\
        ../../.venv/bin/python -m unittest tests.test_table_barrier_exec

The local compile host serves no resource schema, so the test binds each type with a one-field ``resource`` struct
(``DATA-MODEL-SUBSET``). Every row is synthetic.
"""
import os
import unittest
import uuid

from cql_databricks.compiler import config

ENDPOINT = os.environ.get(config.ENV_ENDPOINT)

CQL = """library TableBarrierRead version '1.0.0'
using FHIR version '4.0.1'
context Patient
define "Initial Population": exists [Encounter]
define "Denominator": "Initial Population"
"""

CONTRACT = "patient_id string, resource struct<id: string>"
PATIENTS = [("p1", ("p1",)), ("p2", ("p2",))]
ENCOUNTERS = [("p1", ("e1",))]
EXPECTED = {"p1": True, "p2": False}


@unittest.skipUnless(ENDPOINT, f"live: set {config.ENV_ENDPOINT} to a local compile host (see the module docstring)")
class TableBarrierExecTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        from pyspark.sql import SparkSession
        from pyspark.sql.types import StringType, StructField, StructType

        from cql_databricks.compiler import CqlClient, RemoteProvider
        from cql_databricks.compiler.providers import ResourceSchema
        from cql_databricks.compiler.resolver_binder import ResolverBinder
        from cql_databricks.data_bindings import spark_runner
        from cql_databricks.resolvers import DataFrameDataResolver
        from cql_databricks_common.config import spark_remote

        cls.spark = spark = SparkSession.builder.remote(spark_remote()).getOrCreate()
        cls.schema = f"cql_barriers_{uuid.uuid4().hex[:12]}"
        spark.sql(f"CREATE SCHEMA `{cls.schema}`")
        resource = StructType([StructField("id", StringType())])
        schemas = {t: ResourceSchema(fhir_type=t, struct=resource, ddl="id STRING", patient_context=True)
                   for t in ("Patient", "Encounter")}
        data = DataFrameDataResolver({"Patient": spark.createDataFrame(PATIENTS, CONTRACT),
                                      "Encounter": spark.createDataFrame(ENCOUNTERS, CONTRACT)})
        binder = ResolverBinder(data=data, run=lambda: spark_runner(spark), spark=spark,
                                schemas=lambda types: {t: schemas[t] for t in types})
        client = (CqlClient.builder().provider(RemoteProvider(ENDPOINT)).spark(spark).data_binder(binder)
                  .materialize_as("table").materialize_schema(cls.schema).build())
        cls.query = client.cql(CQL)

    @classmethod
    def tearDownClass(cls):
        cls.spark.sql(f"DROP SCHEMA IF EXISTS `{cls.schema}` CASCADE")

    def _values(self, frame):
        return {r["__subject_id"]: r["__val"] for r in frame.collect()}

    def _stored(self):
        return {r["tableName"] for r in self.spark.sql(f"SHOW TABLES IN `{self.schema}`").collect()}

    def test_single_target_reads_its_table_barrier(self):
        self.assertEqual(self._values(self.query.exec("Initial Population")), EXPECTED)
        self.assertTrue(any(t.lower().endswith("__initial_population") for t in self._stored()), self._stored())

    def test_several_targets_read_their_table_barriers(self):
        frames = self.query.exec("Initial Population", "Denominator")
        self.assertEqual({name: self._values(frame) for name, frame in frames.items()},
                         {"Initial Population": EXPECTED, "Denominator": EXPECTED})
        self.assertTrue(any(t.lower().endswith("__denominator") for t in self._stored()), self._stored())


if __name__ == "__main__":
    unittest.main()
