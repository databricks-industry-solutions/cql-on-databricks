"""BIND-VIEWDEF-SUBSET: the FHIRPath subset and the ViewDefinition reader accept the allowlisted part and refuse the
rest, naming it. Every ViewDefinition here is synthetic."""
from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

from cql_databricks.data_bindings.view_definitions import fhirpath as fp
from cql_databricks.data_bindings.view_definitions import (ViewDefinitionUnsupported, read_view_definition,
                                                           read_view_definitions)


def view(select, **extra):
    return {"resourceType": "ViewDefinition", "name": "v", "resource": "Condition", "select": select, **extra}


class FhirPathTest(unittest.TestCase):
    """BIND-VIEWDEF-SUBSET: the grammar."""

    def test_parses_navigation_functions_and_indexer(self):
        expr = fp.parse("code.coding.where(system = 'http://loinc.org')[0].code")
        self.assertEqual(expr.steps[0], fp.Member("code"))
        self.assertEqual(expr.steps[2].name, "where")
        self.assertEqual(expr.steps[3], fp.Index(0))
        self.assertEqual(fp.render(expr), "code.coding.where(system = 'http://loinc.org')[0].code")

    def test_parses_boolean_criteria(self):
        expr = fp.parse("status = 'final' and (code.exists() or category.empty())")
        self.assertEqual(expr.op, "and")
        self.assertEqual(expr.right.op, "or")

    def test_string_escapes(self):
        self.assertEqual(fp.parse(r"'it\'s'").value, "it's")
        self.assertEqual(fp.parse(r"'\u00e9'").value, "é")

    def test_backtick_names(self):
        self.assertEqual(fp.parse("`div`.x").steps[0], fp.Member("div"))

    def test_refuses_operators_outside_the_subset(self):
        for text in ("a + b", "a > 1", "a | b", "a implies b", "a is Quantity", "$this.code", "'x'.length()"):
            with self.subTest(text=text), self.assertRaises(fp.FhirPathUnsupported):
                fp.parse(text)

    def test_substitutes_constants_and_keeps_row_index(self):
        expr = fp.substitute(fp.parse("component.where(code = %c)"), {"c": fp.Literal("8480-6")})
        self.assertEqual(fp.render(expr), "component.where(code = '8480-6')")
        self.assertEqual(fp.parse("%rowIndex"), fp.Variable("rowIndex"))


class ReaderTest(unittest.TestCase):
    """BIND-VIEWDEF-SUBSET: what the reader accepts, keeps opaque, and refuses."""

    def test_reads_columns_selects_and_for_each(self):
        v = read_view_definition(view([
            {"column": [{"name": "id", "path": "getResourceKey()"}]},
            {"forEachOrNull": "code.coding", "column": [{"name": "system", "path": "system"},
                                                         {"name": "i", "path": "%rowIndex"}]},
        ]))
        self.assertEqual([c.name for c in v.columns()], ["id", "system", "i"])
        child = v.select.selects[1]
        self.assertTrue(child.or_null)
        self.assertEqual(child.for_each_text, "code.coding")

    def test_constant_is_substituted_in_where_and_for_each(self):
        v = read_view_definition(view(
            [{"forEach": "code.coding.where(code = %c)", "column": [{"name": "s", "path": "system"}]}],
            constant=[{"name": "c", "valueCode": "E11.9"}],
            where=[{"path": "clinicalStatus.coding.exists(code = %c)"}]))
        self.assertEqual(fp.render(v.select.selects[0].for_each), "code.coding.where(code = 'E11.9')")
        self.assertEqual(fp.render(v.where[0]), "clinicalStatus.coding.exists(code = 'E11.9')")

    def test_function_outside_the_allowlist_makes_an_opaque_column(self):
        v = read_view_definition(view([{"column": [
            {"name": "given", "path": "name.given.join(' ')"},
            {"name": "flag", "path": "iif(active, 'y', 'n')"},
            {"name": "sum", "path": "a + b"},
        ]}]))
        self.assertEqual([c.opaque is not None for c in v.columns()], [True, True, True])
        self.assertIn("join", v.columns()[0].opaque)

    def test_refuses_union_all_repeat_and_resolve(self):
        cases = {
            "unionAll": view([{"unionAll": [{"column": [{"name": "a", "path": "id"}]}]}]),
            "repeat": view([{"repeat": ["item"], "column": [{"name": "a", "path": "linkId"}]}]),
            "resolve": view([{"column": [{"name": "a", "path": "subject.resolve().id"}]}]),
        }
        for construct, raw in cases.items():
            with self.subTest(construct=construct), self.assertRaises(ViewDefinitionUnsupported) as e:
                read_view_definition(raw)
            self.assertIn(construct, str(e.exception))

    def test_refuses_an_unknown_variable(self):
        with self.assertRaises(ViewDefinitionUnsupported) as e:
            read_view_definition(view([{"column": [{"name": "a", "path": "code.where(system = %sys)"}]}]))
        self.assertIn("%sys", str(e.exception))

    def test_refuses_an_unmodeled_type(self):
        with self.assertRaises(ViewDefinitionUnsupported) as e:
            read_view_definition({**view([{"column": [{"name": "id", "path": "id"}]}]), "resource": "Bundle"},
                                 modeled={"Condition"})
        self.assertIn("Bundle", str(e.exception))

    def test_refuses_a_where_outside_the_subset(self):
        for path in ("status.length() > 1", "subject.resolve().exists()", "code.coding.where(code.startsWith('E'))"):
            with self.subTest(path=path), self.assertRaises(ViewDefinitionUnsupported):
                read_view_definition(view([{"column": [{"name": "id", "path": "id"}]}], where=[{"path": path}]))

    def test_refuses_a_repeated_column_name(self):
        with self.assertRaises(ViewDefinitionUnsupported):
            read_view_definition(view([{"column": [{"name": "a", "path": "id"}, {"name": "a", "path": "code"}]}]))

    def test_reads_a_folder(self):
        with tempfile.TemporaryDirectory() as d:
            for name in ("b", "a"):
                Path(d, f"{name}.json").write_text(json.dumps({**view([{"column": [{"name": "id", "path": "id"}]}]),
                                                               "name": name}))
            self.assertEqual([v.name for v in read_view_definitions([d])], ["a", "b"])


if __name__ == "__main__":
    unittest.main()
