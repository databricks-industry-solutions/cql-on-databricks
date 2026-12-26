"""BIND-VIEWDEF-OMOP, BIND-VIEWDEF-UNION, BIND-VIEWDEF-DECLARE, BIND-VIEWDEF-REBUILD: the OMOP mapping's checks and SQL,
the labels of a type rebuilt from several ViewDefinitions, the same-answer fact and the absent approximation, and the
fill of a list a view's filter fixes. Offline. Every mapping, ViewDefinition and code here is synthetic."""
from __future__ import annotations

import unittest

from pyspark.sql.types import ArrayType, StringType, StructField, StructType

from cql_databricks.data_bindings.view_definitions import (DeclarationError, OmopMappingError, read_declarations,
                                                           read_omop_mapping, read_view_definition, rebuild)
from cql_databricks.data_bindings.view_definitions import labels as lb
from cql_databricks.data_bindings.view_definitions.omop import back_sql, forward_sql
from cql_databricks.data_bindings.view_definitions.resolver import _merge_struct, _path_struct

SNOMED = "http://snomed.info/sct"
GENDER = "http://hl7.org/fhir/administrative-gender"


def s(**fields):
    return StructType([StructField(k, v) for k, v in fields.items()])


CODING = s(system=StringType(), code=StringType())
CONDITION = s(resourceType=StringType(), id=StringType(), meta=s(profile=ArrayType(StringType())),
              status=StringType(), code=s(coding=ArrayType(CODING)), recordedDate=StringType(),
              onsetDateTime=StringType())


def vd(name, resource, columns, where=()):
    return read_view_definition({"resourceType": "ViewDefinition", "name": name, "resource": resource,
                                 "select": [{"column": [{"name": c, "path": p} for c, p in columns]}],
                                 "where": [{"path": w} for w in where]})


CONDITIONS = vd("conditions", "Condition", [("id", "getResourceKey()"), ("patient_id", "subject.getReferenceKey(Patient)"),
                                             ("code_system", "code.coding.first().system"),
                                             ("code", "code.coding.first().code"), ("onset", "onset.ofType(dateTime)")])

MAPPING = {
    "vocabularies": [{"vocabulary_id": "SNOMED", "system": SNOMED}, {"vocabulary_id": "Gender", "system": GENDER}],
    "tables": [{"table": "condition_occurrence", "sources": [
        {"view": "conditions", "columns": {
            "condition_occurrence_id": {"key": "id"}, "person_id": {"person": "patient_id"},
            "condition_concept_id": {"concept": "code", "system_column": "code_system"},
            "condition_start_date": {"date": "onset"},
            "condition_start_datetime": {"copy": "onset", "as": "timestamp"},
            "condition_type_concept_id": {"constant": 2000000001},
            "condition_source_value": {"copy": "code"}}}]}]}


class MappingTest(unittest.TestCase):
    """BIND-VIEWDEF-OMOP: a mapping that is not well formed fails, naming the table and column."""

    def test_one_form_per_column(self):
        bad = {**MAPPING, "tables": [{"table": "t", "sources": [{"view": "v", "columns": {
            "c": {"copy": "a", "constant": 1}}}]}]}
        with self.assertRaisesRegex(OmopMappingError, r"t\.c: one of"):
            read_omop_mapping(bad)

    def test_a_literal_system_needs_a_vocabulary(self):
        bad = {**MAPPING, "tables": [{"table": "t", "sources": [{"view": "v", "columns": {
            "c": {"concept": "a", "system": "http://example.org/unknown"}}}]}]}
        with self.assertRaisesRegex(OmopMappingError, "has no vocabulary"):
            read_omop_mapping(bad)

    def test_views_feeding_one_table_need_distinct_constants(self):
        source = MAPPING["tables"][0]["sources"][0]
        bad = {**MAPPING, "tables": [{"table": "condition_occurrence",
                                      "sources": [source, {**source, "view": "other"}]}]}
        with self.assertRaisesRegex(OmopMappingError, "each need a constant the others lack"):
            read_omop_mapping(bad)
        other = {**source, "view": "other",
                 "columns": {**source["columns"], "condition_type_concept_id": {"constant": 2000000002}}}
        ok = read_omop_mapping({**MAPPING, "tables": [{"table": "condition_occurrence", "sources": [source, other]}]})
        self.assertEqual([s.view for s in ok.feeding("condition_occurrence")], ["conditions", "other"])

    def test_every_view_column_comes_back(self):
        mapping = read_omop_mapping({**MAPPING, "tables": [{"table": "condition_occurrence", "sources": [
            {"view": "conditions", "columns": {"condition_occurrence_id": {"key": "id"}}}]}]})
        with self.assertRaisesRegex(OmopMappingError, "no OMOP column brings back patient_id, code_system, code, onset"):
            back_sql(mapping.sources[0], CONDITIONS, schema="c.omop")


class SurrogateKeyTest(unittest.TestCase):
    """BIND-VIEWDEF-OMOP, BIND-VIEWDEF-LOSS: a key that comes back as OMOP's number makes what it fills opaque."""

    def test_surrogate_keys(self):
        source = MAPPING["tables"][0]["sources"][0]
        cols = {**source["columns"], "visit_occurrence_id": {"key": "encounter_id"}}
        mapping = read_omop_mapping({**MAPPING, "tables": [{"table": "condition_occurrence",
                                                            "sources": [{**source, "columns": cols}]}]})
        self.assertEqual(mapping.surrogate_keys(), {"conditions": {"id", "encounter_id"}})
        patients = read_omop_mapping({"tables": [{"table": "person", "sources": [{"view": "patients", "columns": {
            "person_id": {"key": "id"}, "person_source_value": {"copy": "id"}}}]}]})
        self.assertEqual(patients.surrogate_keys(), {})

    def test_rebuild_labels(self):
        struct = s(resourceType=StringType(), id=StringType(), encounter=s(reference=StringType()))
        view = vd("conditions", "Condition", [("id", "getResourceKey()"),
                                              ("encounter_id", "encounter.getReferenceKey(Encounter)")])
        types = {"id": "string", "encounter_id": "string"}
        plain = dict(rebuild(view, table="t", table_types=types, struct=struct).labels.table())
        self.assertEqual((plain["id"], plain["encounter.reference"]), ("exact", "exact"))
        labels = dict(rebuild(view, table="t", table_types=types, struct=struct,
                              surrogate_keys={"id", "encounter_id"}).labels.table())
        self.assertEqual((labels["id"], labels["encounter.reference"]),
                         ("opaque(a surrogate key)", "opaque(a surrogate key)"))


class SqlTest(unittest.TestCase):
    """BIND-VIEWDEF-OMOP: the forward SQL and the read back for each form."""

    def setUp(self):
        self.source = read_omop_mapping(MAPPING).sources[0]

    def test_forward(self):
        sql = forward_sql(self.source, relation="`conditions_t`", schema="c.omop")
        self.assertIn("CASE WHEN `v`.`id` IS NULL THEN NULL ELSE pmod(xxhash64(CAST(`v`.`id` AS STRING)), "
                      "1000000000000000000) END AS `condition_occurrence_id`", sql)
        self.assertIn("CASE WHEN `v`.`patient_id` IS NULL THEN NULL ELSE pmod(xxhash64(CAST(`v`.`patient_id` AS "
                      "STRING)), 1000000000000000000) END AS `person_id`", sql)
        self.assertIn("LEFT JOIN `c`.`omop`.`vocabulary` AS `vo2` ON `vo2`.`vocabulary_reference` = `v`.`code_system`",
                      sql)
        self.assertIn("CAST(CASE WHEN `v`.`code` IS NULL THEN NULL ELSE coalesce(`c2`.`concept_id`, 0) END AS INT) AS "
                      "`condition_concept_id`", sql)
        self.assertIn("CAST(`v`.`onset` AS DATE) AS `condition_start_date`", sql)
        self.assertIn("CAST(`v`.`onset` AS TIMESTAMP) AS `condition_start_datetime`", sql)
        self.assertIn("2000000001 AS `condition_type_concept_id`", sql)

    def test_forward_orders_columns_and_fills_null(self):
        sql = forward_sql(self.source, relation="`t`", schema="c.omop",
                          columns=["condition_source_value", "condition_end_date", "condition_occurrence_id"])
        select = sql.split(" FROM ")[0]
        self.assertTrue(select.startswith("SELECT `v`.`code` AS `condition_source_value`, NULL AS `condition_end_date`, "
                                          "CASE WHEN"), select)

    def test_back_without_as_fails(self):
        bad = read_omop_mapping({**MAPPING, "tables": [{"table": "t", "sources": [{"view": "conditions", "columns": {
            "c": {"copy": "onset", "back": "date"}}}]}]})
        with self.assertRaisesRegex(OmopMappingError, "'back' casts a column the load cast with 'as'"):
            forward_sql(bad.sources[0], relation="`t`", schema="c.omop")

    def test_back(self):
        sql = back_sql(self.source, CONDITIONS, schema="c.omop")
        self.assertIn("CAST(`o`.`condition_occurrence_id` AS STRING) AS `id`", sql)
        self.assertIn("`p1`.`person_source_value` AS `patient_id`", sql)
        # The code comes from the copy, and its system from the concept's vocabulary.
        self.assertIn("`o`.`condition_source_value` AS `code`", sql)
        self.assertIn("`vo2`.`vocabulary_reference` AS `code_system`", sql)
        self.assertIn("`o`.`condition_start_datetime` AS `onset`", sql)
        self.assertTrue(sql.endswith("WHERE `o`.`condition_type_concept_id` = 2000000001"), sql)

    def test_back_cast(self):
        mapping = read_omop_mapping({"vocabularies": [], "tables": [{"table": "person", "sources": [
            {"view": "patients", "columns": {"person_id": {"key": "id"},
                                             "birth_datetime": {"copy": "birth_date", "as": "timestamp",
                                                                "back": "date"},
                                             "person_source_value": {"copy": "id"}}}]}]})
        patients = vd("patients", "Patient", [("id", "getResourceKey()"), ("birth_date", "birthDate")])
        sql = back_sql(mapping.sources[0], patients, schema="c.omop")
        self.assertIn("`o`.`person_source_value` AS `id`", sql)
        self.assertIn("CAST(`o`.`birth_datetime` AS DATE) AS `birth_date`", sql)


class UnionLabelsTest(unittest.TestCase):
    """BIND-VIEWDEF-UNION: a path one view leaves out is a subset, and the resources are a subset of either filter."""

    def test_union(self):
        a = rebuild(vd("a", "Condition", [("id", "getResourceKey()"), ("onset", "onset.ofType(dateTime)")],
                       ["status = 'active'"]), table="ta", table_types={"id": "string", "onset": "string"},
                    struct=CONDITION)
        b = rebuild(vd("b", "Condition", [("id", "getResourceKey()")], ["status = 'resolved'"]), table="tb",
                    table_types={"id": "string"}, struct=CONDITION)
        labels = dict(lb.union("Condition", [("a", a.labels), ("b", b.labels)]).table())
        self.assertEqual(labels["(resource)"], "subset((status = 'active') or (status = 'resolved'))")
        self.assertEqual(labels["onsetDateTime"], "subset(kept by a only)")
        self.assertEqual(labels["id"], "exact")
        self.assertEqual(labels["status"], "exact")


class ProfileFillTest(unittest.TestCase):
    """BIND-VIEWDEF-REBUILD: an equality on a list of values fills the list with that value alone."""

    def test_profile(self):
        r = rebuild(vd("a", "Condition", [("id", "getResourceKey()")], ["meta.profile = 'http://example.org/p'"]),
                    table="t", table_types={"id": "string"}, struct=CONDITION)
        self.assertIn("'meta', named_struct('profile', array(CAST('http://example.org/p' AS STRING)))", r.sql)
        self.assertEqual(dict(r.labels.table())["meta.profile"], "exact")

    def test_resource_value(self):
        r = rebuild(vd("a", "Condition", [("id", "getResourceKey()")], ["status = 'active'"]),
                    table="t", table_types={"id": "string"}, struct=CONDITION)
        self.assertIn("'status', CAST('active' AS STRING)", r.sql)
        self.assertEqual(dict(r.labels.table())["status"], "exact")


class DeclarationsTest(unittest.TestCase):
    """BIND-VIEWDEF-DECLARE: the same-answer fact and the approximation that holds a path as null."""

    def test_same_answer(self):
        (d,) = read_declarations({"declarations": [{"kind": "fact", "fact": "same-answer", "measures": ["M"],
                                                    "value": "2026-01-01/2026-12-31"}]})
        self.assertEqual(d.period, ("2026-01-01", "2026-12-31"))
        loss = lb.Loss(lb.FIRST_ONLY, "code.coding")
        self.assertTrue(d.covers("M", loss, "Condition"))
        self.assertTrue(d.covers("M", loss, "Observation"))
        self.assertFalse(d.covers("Other", loss, "Condition"))
        self.assertEqual(d.describe(), "Declared fact: M gives the same answer over these tables as over their FHIR "
                                       "for 2026-01-01 to 2026-12-31.")

    def test_same_answer_needs_a_period_and_no_path(self):
        for raw, message in [({"value": "2026"}, "period as <start>/<end>"), ({}, "period as <start>/<end>"),
                             ({"value": "a/b", "path": "Condition.code"}, "not a path")]:
            with self.subTest(raw=raw), self.assertRaisesRegex(DeclarationError, message):
                read_declarations({"declarations": [{"kind": "fact", "fact": "same-answer", "measures": ["M"],
                                                     **raw}]})

    def test_same_answer_without_fhir_fails(self):
        from cql_databricks.data_bindings.view_definitions.resolver import _same_answer

        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "same-answer", "measures": ["M"],
                                                    "value": "2026-01-01/2026-12-31"}]})
        with self.assertRaisesRegex(DeclarationError, r"the binding needs that FHIR \(fhir=\)"):
            _same_answer(None, decl, data=None, fhir=None, runner=None)

    def test_same_answer_counts_differences(self):
        from cql_databricks.data_bindings.view_definitions.resolver import _same_answer

        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "same-answer", "measures": ["M"],
                                                    "value": "2026-01-01/2026-12-31"}]})
        answers = {"fhir": {"Numerator": {"p1": True, "p2": False}}, "data": {"Numerator": {"p1": True, "p2": True}}}

        def runner(measure, data, period):
            self.assertEqual((measure, period), ("M", ("2026-01-01", "2026-12-31")))
            return answers["data" if data == "rebuilt" else "fhir"]
        (check,) = _same_answer(None, decl, data="rebuilt", fhir={"Condition": "c.s.condition"}, runner=runner)
        self.assertFalse(check.holds)
        self.assertEqual(check.detail, "1 answer differs: M Numerator p2")

    def test_absent(self):
        (d,) = read_declarations({"declarations": [{"kind": "approximation", "path": "Condition.recordedDate",
                                                    "accepts": "absent", "measures": ["M"], "why": "not kept"}]})
        self.assertEqual(d.describe(), "Approximation: Condition.recordedDate is not kept, and is held as null, so "
                                       "results may differ. (not kept)")


class StructTest(unittest.TestCase):
    """BIND-VIEWDEF-UNION, BIND-VIEWDEF-DECLARE: the struct the parts of a union, and a path held as null, conform to."""

    def test_merge_in_model_order(self):
        a = s(id=StringType(), onsetDateTime=StringType())
        b = s(id=StringType(), code=s(coding=ArrayType(s(code=StringType()))))
        c = s(code=s(coding=ArrayType(s(system=StringType()))))
        merged = _merge_struct(_merge_struct(a, b, CONDITION), c, CONDITION)
        self.assertEqual(merged.simpleString(),
                         "struct<id:string,code:struct<coding:array<struct<system:string,code:string>>>,"
                         "onsetDateTime:string>")

    def test_path_struct(self):
        self.assertEqual(_path_struct(CONDITION, "recordedDate", "Condition").simpleString(),
                         "struct<recordedDate:string>")
        with self.assertRaisesRegex(DeclarationError, "Condition.nope is not in the model"):
            _path_struct(CONDITION, "nope", "Condition")


if __name__ == "__main__":
    unittest.main()
