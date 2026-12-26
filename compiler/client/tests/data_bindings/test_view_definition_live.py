"""BIND-VIEWDEF-REBUILD, BIND-VIEWDEF-FORWARD: the round trip on Spark. Each ViewDefinition runs forward over synthetic
FHIR to make its table T; the rebuild R(T) runs forward again; the two tables must hold the same rows.

LIVE: it needs a Spark Connect server, so it skips unless ``CQL_DATABRICKS_CONNECT`` names one. From the repository
root::

    ./gradlew :compiler:conformance:connectServer -Dcqldatabricks.connectPort=15012
    cd compiler/client && CQL_DATABRICKS_CONNECT=sc://localhost:15012 \\
        ../../.venv/bin/python -m unittest tests.data_bindings.test_view_definition_live

Every resource and ViewDefinition here is synthetic, and the models hold only the fields the tests need.
"""
from __future__ import annotations

import json
import os
import unittest
import uuid

from cql_databricks.data_bindings.view_definitions import forward_sql, read_view_definition, rebuild

REMOTE = os.environ.get("CQL_DATABRICKS_CONNECT")

CODING = "STRUCT<system: STRING, code: STRING, display: STRING>"
CONCEPT = f"STRUCT<coding: ARRAY<{CODING}>, text: STRING>"
MODELS = {
    "Condition": (
        f"resourceType STRING, id STRING, extension ARRAY<STRUCT<url: STRING, valueCode: STRING>>, code {CONCEPT}, "
        f"category ARRAY<{CONCEPT}>, subject STRUCT<reference: STRING>, onsetDateTime STRING, "
        f"onsetPeriod STRUCT<start: STRING, `end`: STRING>, recordedDate STRING"),
    "Observation": (
        f"resourceType STRING, id STRING, status STRING, code {CONCEPT}, subject STRUCT<reference: STRING>, "
        f"effectiveDateTime STRING, valueQuantity STRUCT<value: DOUBLE, unit: STRING>, valueString STRING, "
        f"component ARRAY<STRUCT<code: {CONCEPT}, valueQuantity: STRUCT<value: DOUBLE, unit: STRING>>>"),
    "Patient": (
        "resourceType STRING, id STRING, active BOOLEAN, birthDate STRING, "
        "name ARRAY<STRUCT<use: STRING, family: STRING, given: ARRAY<STRING>>>"),
}

SNOMED, ICD10, LOINC = "http://snomed.info/sct", "http://hl7.org/fhir/sid/icd-10-cm", "http://loinc.org"
RESOURCES = {
    "Condition": [
        {"id": "c1", "subject": {"reference": "Patient/p1"}, "onsetDateTime": "2026-03-04T10:00:00Z",
         "code": {"coding": [{"system": SNOMED, "code": "44054006"}, {"system": ICD10, "code": "E11.9"}],
                  "text": "diabetes"},
         "category": [{"coding": [{"system": "http://example.org/cat", "code": "problem"}]}],
         "extension": [{"url": "http://example.org/severity", "valueCode": "mild"}]},
        {"id": "c2", "subject": {"reference": "Patient/p2"}, "onsetPeriod": {"start": "2025-01-01"},
         "code": {"coding": [{"system": SNOMED, "code": "38341003"}]}},
        {"id": "c3", "subject": {"reference": "Patient/p2"}, "recordedDate": "2026-01-02"},
    ],
    "Observation": [
        {"id": "o1", "status": "final", "subject": {"reference": "Patient/p1"},
         "effectiveDateTime": "2026-05-01T08:30:00.000Z",
         "code": {"coding": [{"system": LOINC, "code": "85354-9"}]},
         "component": [
             {"code": {"coding": [{"system": LOINC, "code": "8480-6"}]}, "valueQuantity": {"value": 120, "unit": "mm"}},
             {"code": {"coding": [{"system": LOINC, "code": "8462-4"}]}, "valueQuantity": {"value": 80, "unit": "mm"}}]},
        {"id": "o2", "status": "preliminary", "subject": {"reference": "Patient/p2"},
         "code": {"coding": [{"system": LOINC, "code": "4548-4"}]}, "valueQuantity": {"value": 7.1, "unit": "%"}},
        {"id": "o3", "status": "final", "subject": {"reference": "Patient/p2"}, "valueString": "negative"},
    ],
    "Patient": [
        {"id": "p1", "active": True, "birthDate": "1960-02-03",
         "name": [{"use": "official", "family": "Ames", "given": ["Ann", "B."]}, {"use": "usual", "given": ["Annie"]}]},
        {"id": "p2", "active": False, "name": [{"family": "Bo"}]},
        {"id": "p3"},
    ],
}


def vd(name, resource, select, **extra):
    return read_view_definition({"resourceType": "ViewDefinition", "name": name, "resource": resource,
                                 "select": select, **extra})


KEY = {"column": [{"name": "id", "path": "getResourceKey()"},
                  {"name": "patient_id", "path": "subject.getReferenceKey(Patient)"}]}

VIEWS = [
    vd("condition_codes", "Condition", [KEY, {"forEachOrNull": "code.coding", "column": [
        {"name": "system", "path": "system"}, {"name": "code", "path": "code"}]}]),
    vd("condition_first_snomed", "Condition", [{"column": KEY["column"] + [
        {"name": "snomed", "path": f"code.coding.where(system = '{SNOMED}').code.first()"},
        {"name": "onset", "path": "onset.ofType(dateTime)"},
        {"name": "onset_start", "path": "onset.ofType(Period).start"},
        {"name": "severity", "path": "extension('http://example.org/severity').value.ofType(code)"}]}]),
    vd("condition_categories", "Condition", [KEY, {"forEach": "category", "select": [
        {"forEach": "coding", "column": [{"name": "i", "path": "%rowIndex"}, {"name": "cat", "path": "code"}]}]}]),
    vd("bp_components", "Observation", [KEY, {"forEach": "component.where(code.coding.exists(code = %sbp))",
                                              "column": [{"name": "sbp", "path": "value.ofType(Quantity).value"},
                                                         {"name": "unit", "path": "value.ofType(Quantity).unit"}]}],
       constant=[{"name": "sbp", "valueCode": "8480-6"}]),
    vd("final_observations", "Observation", [{"column": KEY["column"] + [
        {"name": "status", "path": "status"}, {"name": "effective", "path": "effective.ofType(dateTime)"},
        {"name": "text", "path": "value.ofType(string)"}]}], where=[{"path": "status = 'final'"}]),
    vd("observation_components", "Observation", [KEY, {"forEach": "component", "column": [
        {"name": "ci", "path": "%rowIndex"}, {"name": "v", "path": "value.ofType(Quantity).value"}],
        "select": [{"forEachOrNull": "code.coding", "column": [{"name": "c", "path": "code"}]}]}]),
    vd("patient_names", "Patient", [{"column": [{"name": "id", "path": "id"}, {"name": "active", "path": "active"},
                                                {"name": "birth", "path": "birthDate"}]},
                                    {"forEachOrNull": "name", "column": [
                                        {"name": "ni", "path": "%rowIndex"}, {"name": "np", "path": "exists()"},
                                        {"name": "use", "path": "use"},
                                        {"name": "family", "path": "family"},
                                        {"name": "given", "path": "given", "collection": True}]}]),
]


@unittest.skipUnless(REMOTE, "live: set CQL_DATABRICKS_CONNECT to a Spark Connect server (see the module docstring)")
class RoundTripTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        from pyspark.sql import SparkSession
        from pyspark.sql.types import StructType

        cls.spark = spark = SparkSession.builder.remote(REMOTE).getOrCreate()
        spark.conf.set("spark.sql.ansi.enabled", "true")
        cls.schema = f"cql_viewdef_{uuid.uuid4().hex[:12]}"
        spark.sql(f"CREATE SCHEMA `{cls.schema}`")
        cls.structs = {t: StructType.fromDDL(ddl) for t, ddl in MODELS.items()}
        for t, rows in RESOURCES.items():
            ddl = MODELS[t].replace("'", "\\'")
            spark.createDataFrame([(json.dumps({"resourceType": t, **r}),) for r in rows], "j string") \
                .selectExpr(f"from_json(j, '{ddl}') AS resource").createOrReplaceTempView(f"fhir_{t.lower()}")

    @classmethod
    def tearDownClass(cls):
        cls.spark.sql(f"DROP SCHEMA IF EXISTS `{cls.schema}` CASCADE")

    def _table(self, view):
        frame = self.spark.sql(forward_sql(view, relation=f"`fhir_{view.resource.lower()}`",
                                           struct=self.structs[view.resource]))
        name = f"spark_catalog.{self.schema}.{view.name}_{uuid.uuid4().hex[:8]}"
        frame.write.format("parquet").saveAsTable(name)
        table = self.spark.table(name)
        return name, table, {f.name: f.dataType.simpleString() for f in table.schema.fields}

    def _rows(self, frame):
        return sorted(json.dumps(r.asDict(recursive=True), sort_keys=True) for r in frame.distinct().collect())

    def test_forward_of_the_rebuild_gives_back_the_table(self):
        for view in VIEWS:
            with self.subTest(view=view.name):
                name, table, types = self._table(view)
                rb = rebuild(view, table=name, table_types=types, struct=self.structs[view.resource])
                back = self.spark.sql(rb.sql)
                back.createOrReplaceTempView(f"rebuilt_{view.name}")
                again = self.spark.sql(forward_sql(view, relation=f"`rebuilt_{view.name}`",
                                                   struct=back.schema["resource"].dataType))
                self.assertEqual(self._rows(again), self._rows(table), rb.sql)

    def test_exact_paths_hold_the_source_values(self):
        view = VIEWS[0]
        name, _, types = self._table(view)
        rb = rebuild(view, table=name, table_types=types, struct=self.structs["Condition"])
        rows = {r["resource"]["id"]: r.asDict(recursive=True) for r in self.spark.sql(rb.sql).collect()}
        codings = rows["c1"]["resource"]["code"]["coding"]
        self.assertEqual(sorted((c["system"], c["code"]) for c in codings), [(ICD10, "E11.9"), (SNOMED, "44054006")])
        self.assertEqual(rows["c1"]["patient_id"], "p1")
        self.assertEqual(rows["c1"]["resource"]["subject"]["reference"], "Patient/p1")
        self.assertIsNone(rows["c3"]["resource"]["code"])

    def test_row_index_keeps_list_order(self):
        view = VIEWS[6]
        name, _, types = self._table(view)
        rb = rebuild(view, table=name, table_types=types, struct=self.structs["Patient"])
        p1 = next(r for r in self.spark.sql(rb.sql).collect() if r["resource"]["id"] == "p1")
        self.assertEqual([n["use"] for n in p1["resource"]["name"]], ["official", "usual"])
        self.assertEqual(p1["resource"]["name"][0]["given"], ["Ann", "B."])

    def test_a_date_column_comes_back_as_a_fhir_date(self):
        view = VIEWS[4]
        frame = self.spark.sql(forward_sql(view, relation="`fhir_observation`", struct=self.structs["Observation"]))
        name = f"spark_catalog.{self.schema}.observation_dates"
        frame.selectExpr("id", "patient_id", "status", "CAST(substr(effective, 1, 10) AS DATE) AS effective",
                         "text").write.format("parquet").saveAsTable(name)
        types = {f.name: f.dataType.simpleString() for f in self.spark.table(name).schema.fields}
        rb = rebuild(view, table=name, table_types=types, struct=self.structs["Observation"])
        o1 = next(r for r in self.spark.sql(rb.sql).collect() if r["resource"]["id"] == "o1")
        self.assertEqual(o1["resource"]["effectiveDateTime"], "2026-05-01")
        self.assertEqual(sorted(str(x) for x in rb.labels.of("effectiveDateTime")),
                         ["subset(status = 'final')", "truncated(date)"])

    def test_a_session_binding_rebuilds_from_dataframes_and_writes_nothing(self):
        # BIND-VIEWDEF, BIND-VIEWDEF-FORWARD: the tables run forward as DataFrames, rebuilt for this session only.
        import types

        from cql_databricks.data_bindings.view_definitions import (DeclarationError, bind_view_definitions,
                                                                   read_declarations, run_forward)

        class Model:
            def resource_schema(_, t):
                return types.SimpleNamespace(struct=self.structs[t])

        fhir = f"spark_catalog.{self.schema}.fhir_condition"
        self.spark.table("fhir_condition").write.format("parquet").saveAsTable(fhir)
        view = VIEWS[0]
        frame = run_forward(self.spark, view, fhir=fhir)
        name, table, types_ = self._table(view)
        self.assertEqual(self._rows(frame), self._rows(table))

        def kept():
            return {t.name for t in self.spark.catalog.listTables(self.schema) if not t.isTemporary}

        before = kept()
        session = bind_view_definitions(self.spark, view_definitions=[view], frames={view.name: frame}, client=Model())
        self.assertEqual(kept(), before, "a session binding writes nothing to a catalog")
        named = rebuild(view, table=name, table_types=types_, struct=self.structs["Condition"])
        self.assertEqual(self._rows(session.frames["Condition"]), self._rows(self.spark.sql(named.sql)))
        self.assertFalse(session.reusable)

        # BIND-VIEWDEF-DECLARE: c1 holds two codings, so the fact that each Condition holds one is false.
        false = read_declarations({"declarations": [{"kind": "fact", "fact": "single-element",
                                                     "path": "Condition.code.coding", "measures": ["M"]}]})
        with self.assertRaisesRegex(DeclarationError, "1 resources break it"):
            bind_view_definitions(self.spark, view_definitions=[view], frames={view.name: frame}, client=Model(),
                                  declarations=false, fhir={"Condition": fhir})

    def test_a_precision_fact_is_checked_without_the_offset(self):
        # BIND-VIEWDEF-DECLARE: `+00:00` makes a value known to the second as long as one known to the millisecond.
        from cql_databricks.data_bindings.view_definitions import read_declarations
        from cql_databricks.data_bindings.view_definitions.declarations import violations_sql

        onsets = ["2026-03-04T10:00:00+00:00", "2026-03-04T10:00:00.250-05:00", "2026-03-04", "2026-03-04T10:00:00Z"]
        ddl = MODELS["Condition"].replace("'", "\\'")
        self.spark.createDataFrame(
            [(json.dumps({"resourceType": "Condition", "id": f"d{i}", "onsetDateTime": o}),) for i, o in
             enumerate(onsets)], "j string").selectExpr(f"from_json(j, '{ddl}') AS resource") \
            .createOrReplaceTempView("fhir_onsets")

        def violations(value):
            d, = read_declarations({"declarations": [{"kind": "fact", "fact": "precision", "value": value,
                                                      "path": "Condition.onsetDateTime", "measures": ["M"]}]})
            sql = violations_sql(d, view=VIEWS[0], loss=None, relation="`fhir_onsets`",
                                 struct=self.structs["Condition"])
            return self.spark.sql(sql).collect()[0]["violations"]

        self.assertEqual(violations("Millisecond"), 3)
        self.assertEqual(violations("Second"), 1)
        self.assertEqual(violations("Day"), 0)


if __name__ == "__main__":
    unittest.main()
