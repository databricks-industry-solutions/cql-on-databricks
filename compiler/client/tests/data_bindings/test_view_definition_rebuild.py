"""BIND-VIEWDEF-REBUILD, BIND-VIEWDEF-LOSS, BIND-VIEWDEF-FORWARD: each construct's rebuild, its label, and the refusals,
offline. The live round trip is in ``test_view_definition_live``. Every ViewDefinition and model here is synthetic and
holds only the fields a test needs."""
from __future__ import annotations

import unittest

from pyspark.sql.types import (ArrayType, BooleanType, DoubleType, LongType, StringType, StructField,
                               StructType)

from cql_databricks.data_bindings.view_definitions import (RebuildError, forward_sql, read_view_definition,
                                                           rebuild)
from cql_databricks.data_bindings.view_definitions import labels as lb


def s(**fields):
    return StructType([StructField(k, v) for k, v in fields.items()])


CODING = s(system=StringType(), code=StringType(), display=StringType())
CONCEPT = s(coding=ArrayType(CODING), text=StringType())
REFERENCE = s(reference=StringType(), display=StringType())
QUANTITY = s(value=DoubleType(), unit=StringType())
EXTENSION = s(url=StringType(), valueCode=StringType(), valueString=StringType())
CONDITION = s(resourceType=StringType(), id=StringType(), extension=ArrayType(EXTENSION), code=CONCEPT,
              category=ArrayType(CONCEPT), subject=REFERENCE, onsetDateTime=StringType(),
              onsetPeriod=s(start=StringType(), end=StringType()), recordedDate=StringType())
OBSERVATION = s(resourceType=StringType(), id=StringType(), status=StringType(), code=CONCEPT, subject=REFERENCE,
                effectiveDateTime=StringType(), valueQuantity=QUANTITY, valueString=StringType(),
                valueBoolean=BooleanType(), component=ArrayType(s(code=CONCEPT, valueQuantity=QUANTITY)))
PATIENT = s(resourceType=StringType(), id=StringType(), active=BooleanType(), birthDate=StringType(),
            name=ArrayType(s(use=StringType(), family=StringType(), given=ArrayType(StringType()))),
            multipleBirthInteger=LongType())


def vd(resource, select, **extra):
    return read_view_definition({"resourceType": "ViewDefinition", "name": "v", "resource": resource,
                                 "select": select, **extra})


KEY = {"column": [{"name": "id", "path": "getResourceKey()"},
                  {"name": "patient", "path": "subject.getReferenceKey(Patient)"}]}


def build(resource, struct, select, types, **extra):
    v = vd(resource, select, **extra)
    return rebuild(v, table="c.s.t", table_types={"id": "string", "patient": "string", **types}, struct=struct)


def kinds(rb, path):
    return sorted(str(x) for x in rb.labels.of(path))


class RebuildLabelTest(unittest.TestCase):
    """BIND-VIEWDEF-LOSS: the label each construct gives its paths."""

    def test_navigating_columns_are_exact(self):
        rb = build("Condition", CONDITION, [{"column": KEY["column"] + [
            {"name": "recorded", "path": "recordedDate"}]}], {"recorded": "string"})
        self.assertEqual(kinds(rb, "recordedDate"), [])
        self.assertEqual(kinds(rb, "id"), [])
        self.assertEqual(kinds(rb, "subject.reference"), [])
        self.assertTrue(rb.has_patient_id)

    def test_a_path_no_view_keeps_is_absent(self):
        rb = build("Condition", CONDITION, [KEY], {})
        self.assertEqual(kinds(rb, "onsetDateTime"), ["absent"])
        self.assertNotIn("onsetDateTime", rb.sql)

    def test_for_each_is_a_resource_subset_and_unordered(self):
        rb = build("Condition", CONDITION, [KEY, {"forEach": "code.coding", "column": [
            {"name": "system", "path": "system"}, {"name": "code", "path": "code"}]}],
            {"system": "string", "code": "string"})
        self.assertEqual(kinds(rb, "code.coding.code"), ["subset(exists(code.coding))", "unordered"])
        self.assertIn("sort_array(collect_set(", rb.sql)

    def test_for_each_or_null_keeps_resources_and_drops_empty_elements(self):
        rb = build("Condition", CONDITION, [KEY, {"forEachOrNull": "code.coding", "column": [
            {"name": "code", "path": "code"}]}], {"code": "string"})
        self.assertEqual(kinds(rb, "code.coding.code"), ["subset(a kept value is set)", "unordered"])
        self.assertEqual(kinds(rb, "code.coding.system"), ["absent"])

    def test_an_exists_column_marks_every_element_present(self):
        rb = build("Condition", CONDITION, [KEY, {"forEachOrNull": "code.coding", "column": [
            {"name": "p", "path": "exists()"}, {"name": "i", "path": "%rowIndex"}, {"name": "code", "path": "code"}]}],
            {"p": "boolean", "i": "bigint", "code": "string"})
        self.assertEqual(kinds(rb, "code.coding.code"), [])
        self.assertIn("coalesce(`p`, false)", rb.sql)

    def test_row_index_keeps_the_order(self):
        rb = build("Condition", CONDITION, [KEY, {"forEach": "code.coding", "column": [
            {"name": "i", "path": "%rowIndex"}, {"name": "code", "path": "code"}]}], {"i": "bigint", "code": "string"})
        self.assertNotIn("unordered", kinds(rb, "code.coding.code"))
        self.assertIn("sort_array(collect_list(named_struct('i'", rb.sql)

    def test_first_and_the_indexer_are_first_only(self):
        for path in ("code.coding.first().code", "code.coding[0].code"):
            with self.subTest(path=path):
                rb = build("Condition", CONDITION, [{"column": KEY["column"] + [{"name": "c", "path": path}]}],
                           {"c": "string"})
                self.assertIn("first-only", kinds(rb, "code.coding.code"))

    def test_a_single_value_across_a_list_is_first_only_and_a_collection_is_merged(self):
        rb = build("Patient", PATIENT, [{"column": [
            {"name": "id", "path": "id"}, {"name": "family", "path": "name.family"},
            {"name": "given", "path": "name.given", "collection": True}]}],
            {"family": "string", "given": "array<string>"})
        self.assertIn("first-only", kinds(rb, "name.family"))
        self.assertIn("merged", kinds(rb, "name.given"))

    def test_of_type_fills_one_slot_and_labels_the_choice(self):
        rb = build("Observation", OBSERVATION, [{"column": KEY["column"] + [
            {"name": "v", "path": "value.ofType(Quantity).value"}]}], {"v": "double"})
        self.assertEqual(kinds(rb, "valueQuantity.value"), [])
        self.assertEqual(kinds(rb, "valueString"), ["absent"])
        self.assertIn(lb.Loss(lb.ARM_ONLY, "value", "Quantity", False, "v"), rb.labels.kept["value"])

    def test_a_where_in_a_path_is_an_element_subset_and_fills_the_literal(self):
        rb = build("Condition", CONDITION, [{"column": KEY["column"] + [
            {"name": "c", "path": "code.coding.where(system = 'http://snomed.info/sct').code.first()"}]}],
            {"c": "string"})
        self.assertIn("subset(system = 'http://snomed.info/sct')", kinds(rb, "code.coding.system"))
        self.assertTrue(rb.labels.is_kept("code.coding.system"))
        self.assertIn("'system', CAST('http://snomed.info/sct' AS STRING)", rb.sql)

    def test_a_filter_fills_a_witness_where_no_column_keeps_its_path(self):
        rb = build("Observation", OBSERVATION, [KEY, {
            "forEach": "component.where(code.coding.exists(system = 'http://loinc.org' and code = '8480-6'))",
            "column": [{"name": "v", "path": "value.ofType(Quantity).value"}]}], {"v": "double"})
        self.assertTrue(rb.labels.is_kept("component.code.coding.code"))
        self.assertIn("subset(a witness of code.coding.exists(system = 'http://loinc.org' and code = '8480-6'))",
                      kinds(rb, "component.code.coding.code"))
        self.assertIn("'code', CAST('8480-6' AS STRING)", rb.sql)

    def test_a_view_where_is_a_resource_subset(self):
        rb = build("Observation", OBSERVATION, [{"column": KEY["column"] + [{"name": "st", "path": "status"}]}],
                   {"st": "string"}, where=[{"path": "status = 'final'"}])
        self.assertEqual(kinds(rb, "status"), ["subset(status = 'final')"])

    def test_a_view_where_fills_a_root_value_no_column_keeps(self):
        rb = build("Observation", OBSERVATION, [KEY], {}, where=[{"path": "status = 'final'"}])
        self.assertIn("'status', CAST('final' AS STRING)", rb.sql)
        self.assertTrue(rb.labels.is_kept("status"))

    def test_an_equality_on_a_list_of_values_fills_the_list_with_that_value_alone(self):
        profiled = s(resourceType=StringType(), id=StringType(), meta=s(profile=ArrayType(StringType())),
                     subject=REFERENCE)
        rb = build("Observation", profiled, [KEY], {}, where=[{"path": "meta.profile = 'http://example.org/p'"}])
        self.assertIn("'meta', named_struct('profile', array(CAST('http://example.org/p' AS STRING)))", rb.sql)
        self.assertTrue(rb.labels.is_kept("meta.profile"))

    def test_extension_keeps_its_url(self):
        rb = build("Condition", CONDITION, [{"column": KEY["column"] + [
            {"name": "x", "path": "extension('http://example.org/x').value.ofType(code)"}]}], {"x": "string"})
        self.assertIn("subset(url = 'http://example.org/x')", kinds(rb, "extension.valueCode"))
        self.assertIn("'url', CAST('http://example.org/x' AS STRING)", rb.sql)

    def test_a_date_column_is_truncated_and_never_a_date_time(self):
        rb = build("Condition", CONDITION, [{"column": KEY["column"] + [
            {"name": "onset", "path": "onset.ofType(dateTime)"}]}], {"onset": "date"})
        self.assertEqual(kinds(rb, "onsetDateTime"), ["truncated(date)"])
        self.assertIn("date_format(`onset`, 'yyyy-MM-dd')", rb.sql)
        rb = build("Condition", CONDITION, [{"column": KEY["column"] + [
            {"name": "onset", "path": "onset.ofType(dateTime)"}]}], {"onset": "timestamp"})
        self.assertEqual(kinds(rb, "onsetDateTime"), ["truncated(timestamp)"])

    def test_an_opaque_column_fills_nothing(self):
        rb = build("Patient", PATIENT, [{"column": [{"name": "id", "path": "id"},
                                                    {"name": "g", "path": "name.given.join(' ')"}]}], {"g": "string"})
        self.assertEqual([c.name for c in rb.opaque], ["g"])
        self.assertEqual(kinds(rb, "name.given"), ["absent"])

    def test_two_disjoint_filters_on_one_list_are_both_kept(self):
        rb = build("Patient", PATIENT, [{"column": [
            {"name": "id", "path": "id"},
            {"name": "official", "path": "name.where(use = 'official').family"},
            {"name": "usual", "path": "name.where(use = 'usual').family"}]}],
            {"official": "string", "usual": "string"})
        self.assertIn("subset(use = 'official')", kinds(rb, "name.family"))
        self.assertIn("subset(use = 'usual')", kinds(rb, "name.family"))
        self.assertIn("concat(", rb.sql)

    def test_the_rebuild_uses_no_lambda(self):
        rb = build("Observation", OBSERVATION, [KEY, {"forEach": "component", "column": [
            {"name": "cc", "path": "code.text"}, {"name": "v", "path": "value.ofType(Quantity).value"}],
            "select": [{"forEachOrNull": "code.coding", "column": [{"name": "s", "path": "system"}]}]}],
            {"cc": "string", "v": "double", "s": "string"})
        self.assertNotIn("->", rb.sql)


class RebuildRefusalTest(unittest.TestCase):
    """BIND-VIEWDEF-REBUILD: what can't be rebuilt is refused, naming the ViewDefinition and the fix."""

    def test_no_resource_key(self):
        with self.assertRaises(RebuildError) as e:
            build("Condition", CONDITION, [{"column": [{"name": "c", "path": "recordedDate"}]}], {"c": "string"})
        self.assertIn("getResourceKey()", str(e.exception))

    def test_a_list_kept_two_ways_that_may_overlap(self):
        with self.assertRaises(RebuildError):
            build("Patient", PATIENT, [{"column": [
                {"name": "id", "path": "id"}, {"name": "a", "path": "name.family"},
                {"name": "b", "path": "name.where(use = 'official').family"}]}], {"a": "string", "b": "string"})

    def test_a_column_type_fhir_does_not_have(self):
        with self.assertRaises(RebuildError) as e:
            build("Patient", PATIENT, [{"column": [{"name": "id", "path": "id"},
                                                   {"name": "a", "path": "active"}]}], {"a": "string"})
        self.assertIn("boolean", str(e.exception))

    def test_a_path_the_model_does_not_have(self):
        with self.assertRaises(RebuildError):
            build("Condition", CONDITION, [{"column": KEY["column"] + [{"name": "a", "path": "nosuch"}]}],
                  {"a": "string"})

    def test_a_reference_key_without_a_type(self):
        with self.assertRaises(RebuildError) as e:
            build("Condition", CONDITION, [{"column": [{"name": "id", "path": "id"},
                                                       {"name": "p", "path": "subject.getReferenceKey()"}]}],
                  {"p": "string"})
        self.assertIn("getReferenceKey(Patient)", str(e.exception))


class ForwardSqlTest(unittest.TestCase):
    """BIND-VIEWDEF-FORWARD: the shape of the forward query. Its results are checked live."""

    def test_for_each_or_null_is_an_outer_lateral_view(self):
        v = vd("Condition", [KEY, {"forEachOrNull": "code.coding", "column": [{"name": "c", "path": "code"}]}])
        sql = forward_sql(v, relation="`t`", struct=CONDITION)
        self.assertIn("LATERAL VIEW OUTER posexplode(`r`.`resource`.`code`.`coding`)", sql)

    def test_a_single_column_over_many_values_fails_the_query(self):
        v = vd("Patient", [{"column": [{"name": "id", "path": "id"}, {"name": "f", "path": "name.family"}]}])
        self.assertIn("raise_error(", forward_sql(v, relation="`t`", struct=PATIENT))

    def test_the_view_where_filters_resources(self):
        v = vd("Observation", [KEY], where=[{"path": "status = 'final'"}])
        self.assertIn("WHERE coalesce((`r`.`resource`.`status` = 'final'), false)",
                      forward_sql(v, relation="`t`", struct=OBSERVATION))


if __name__ == "__main__":
    unittest.main()
