"""BIND-VIEWDEF-CHECK, BIND-VIEWDEF-DECLARE, BIND-VIEWDEF-COVERAGE: each lossy habit is refused for the measure that
reads its path, with the loss and the fix, and passes for one that doesn't; a declaration unblocks it and is listed.
Offline: the requirements are written as ``describe`` gives them. Every ViewDefinition, code and value set here is
synthetic."""
from __future__ import annotations

import unittest

from cql_databricks.compiler.providers import LibraryGraph, PathRequirement, RetrieveRequirement, TypeRequirements
from cql_databricks.data_bindings.view_definitions import (DeclarationError, Refusal, ViewDefinitionDataResolver,
                                                           ViewDefinitionRefused, check, coverage, read_declarations,
                                                           rebuild)
from cql_databricks.data_bindings.view_definitions.check import REFUSED, RUNS, RUNS_DECLARED

from pyspark.sql.types import ArrayType, DoubleType, StringType, StructField, StructType

from cql_databricks.data_bindings.view_definitions import read_view_definition


def s(**fields):
    return StructType([StructField(k, v) for k, v in fields.items()])


CODING = s(system=StringType(), code=StringType(), display=StringType())
CONCEPT = s(coding=ArrayType(CODING), text=StringType())
REFERENCE = s(reference=StringType(), display=StringType())
CONDITION = s(resourceType=StringType(), id=StringType(), code=CONCEPT, subject=REFERENCE,
              onsetDateTime=StringType(), onsetPeriod=s(start=StringType(), end=StringType()))
OBSERVATION = s(resourceType=StringType(), id=StringType(), status=StringType(), code=CONCEPT, subject=REFERENCE,
                valueQuantity=s(value=DoubleType(), unit=StringType()))


def vd(resource, select, **extra):
    return read_view_definition({"resourceType": "ViewDefinition", "name": "v", "resource": resource,
                                 "select": select, **extra})

SNOMED, ICD10 = "http://snomed.info/sct", "http://hl7.org/fhir/sid/icd-10-cm"
VALUE_SETS = {"vs:snomed-dx": [(SNOMED, "44054006")], "vs:mixed-dx": [(SNOMED, "44054006"), (ICD10, "E11.9")]}
KEY = [{"name": "id", "path": "getResourceKey()"}, {"name": "patient", "path": "subject.getReferenceKey(Patient)"}]


def codes(value_set):
    return VALUE_SETS[value_set]


def rb(resource, struct, select, types, **extra):
    view = vd(resource, select, **extra)
    return rebuild(view, table="c.s.t", table_types={"id": "string", "patient": "string", **types}, struct=struct)


def term(*paths, value_set="vs:snomed-dx", define="Dx"):
    return tuple(PathRequirement(path=p, defines=(define,), tests=({"valueSet": value_set},), other=False)
                 for p in paths)


def retrieve(value_set="vs:snomed-dx", define="Dx", code_path="code"):
    return RetrieveRequirement(define=define, code_path=code_path, code_filter={"valueSet": value_set})


CODINGS = term("code.coding.system", "code.coding.code")


def needs(paths=CODINGS, retrieves=(retrieve(),), whole=False):
    return {"Condition": TypeRequirements(whole=whole, paths=tuple(paths), retrieves=tuple(retrieves))}


def run_check(rebuilt, requirements, declarations=(), measure="DxMeasure"):
    structs = {t: {"Condition": CONDITION, "Observation": OBSERVATION}[t] for t in rebuilt}
    return check(measure=measure, requirements=requirements, rebuilds=rebuilt, structs=structs, codes=codes,
                 declarations=declarations)


def faithful_codes():
    return rb("Condition", CONDITION, [{"column": KEY}, {"forEachOrNull": "code.coding", "column": [
        {"name": "system", "path": "system"}, {"name": "code", "path": "code"}]}], {"system": "string", "code": "string"})


class CheckTest(unittest.TestCase):

    def test_a_faithful_view_runs(self):
        report = run_check({"Condition": faithful_codes()}, needs())
        self.assertEqual(report.outcome, RUNS, str(report))

    def test_first_coding_only_is_refused_with_its_fix(self):
        first = rb("Condition", CONDITION, [{"column": KEY + [
            {"name": "system", "path": "code.coding.first().system"},
            {"name": "code", "path": "code.coding.first().code"}]}], {"system": "string", "code": "string"})
        report = run_check({"Condition": first}, needs())
        self.assertEqual(report.outcome, REFUSED)
        text = str(report.refusals[0])
        self.assertIn("Condition.code.coding keeps only the first element of the list", text)
        self.assertIn('"Dx"', text)
        self.assertIn("single-element", text)

    def test_a_declared_fact_unblocks_the_first_coding_and_is_listed(self):
        first = rb("Condition", CONDITION, [{"column": KEY + [
            {"name": "system", "path": "code.coding.first().system"},
            {"name": "code", "path": "code.coding.first().code"}]}], {"system": "string", "code": "string"})
        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "single-element",
                                                    "path": "Condition.code.coding", "measures": ["DxMeasure"]}]})
        report = run_check({"Condition": first}, needs(), decl)
        self.assertEqual(report.outcome, RUNS_DECLARED, str(report))
        self.assertIn("holds at most one element", report.declarations[0].describe())
        self.assertEqual(run_check({"Condition": first}, needs(), decl, measure="Other").outcome, REFUSED,
                         "a declaration covers only the measures it names")

    def test_a_code_without_its_system_is_refused(self):
        no_system = rb("Condition", CONDITION, [{"column": KEY}, {"forEachOrNull": "code.coding", "column": [
            {"name": "code", "path": "code"}]}], {"code": "string"})
        report = run_check({"Condition": no_system}, needs())
        self.assertEqual([r.loss.kind for r in report.refusals], ["absent"])
        self.assertIn("Add Condition.code.coding.system to a ViewDefinition", str(report.refusals[0]))

    def test_one_code_system_passes_only_when_every_tested_code_is_in_it(self):
        snomed = rb("Condition", CONDITION, [{"column": KEY}, {"forEachOrNull": f"code.coding.where(system = '{SNOMED}')",
                                                               "column": [{"name": "code", "path": "code"}]}],
                    {"code": "string"})
        self.assertEqual(run_check({"Condition": snomed}, needs()).outcome, RUNS)
        mixed = needs(paths=term("code.coding.system", "code.coding.code", value_set="vs:mixed-dx"),
                      retrieves=(retrieve("vs:mixed-dx"),))
        report = run_check({"Condition": snomed}, mixed)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn(ICD10, str(report))

    def test_a_status_filter_is_refused_and_a_true_fact_unblocks_it(self):
        final = rb("Observation", OBSERVATION, [{"column": KEY + [{"name": "st", "path": "status"}]}], {"st": "string"},
                   where=[{"path": "status = 'final'"}])
        req = {"Observation": TypeRequirements(paths=(PathRequirement(path="status", defines=("Labs",)),),
                                               retrieves=(retrieve(define="Labs"),))}
        report = run_check({"Observation": final}, req)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn("Observation keeps only the resources where status = 'final'", str(report))
        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "all-match", "path": "Observation",
                                                    "measures": ["DxMeasure"]}]})
        self.assertEqual(run_check({"Observation": final}, req, decl).outcome, RUNS_DECLARED)

    def test_for_each_drops_resources_safely_only_under_a_code_filter(self):
        each = rb("Condition", CONDITION, [{"column": KEY}, {"forEach": "code.coding", "column": [
            {"name": "system", "path": "system"}, {"name": "code", "path": "code"}]}],
            {"system": "string", "code": "string"})
        self.assertEqual(run_check({"Condition": each}, needs()).outcome, RUNS)
        unfiltered = needs(retrieves=(RetrieveRequirement(define="All"),))
        report = run_check({"Condition": each}, unfiltered)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn("forEachOrNull", str(report))

    def test_a_date_cut_to_a_day_is_refused_at_full_precision(self):
        dated = rb("Condition", CONDITION, [{"column": KEY + [{"name": "onset", "path": "onset.ofType(dateTime)"}]}],
                   {"onset": "date"})
        full = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="full"),))
        report = run_check({"Condition": dated}, full)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn("compares it at full precision", str(report))
        year = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="Year"),))
        self.assertEqual(run_check({"Condition": dated}, year).outcome, RUNS)
        day = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="Day"),))
        self.assertEqual(run_check({"Condition": dated}, day).outcome, REFUSED, "a DATE may pad a month to a day")
        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "precision", "value": "Day",
                                                    "path": "Condition.onsetDateTime", "measures": ["DxMeasure"]}]})
        self.assertEqual(run_check({"Condition": dated}, day, decl).outcome, RUNS_DECLARED)
        self.assertEqual(run_check({"Condition": dated}, full, decl).outcome, REFUSED,
                         "a precision fact covers comparisons at that precision or coarser")

    def test_a_precision_fact_never_covers_what_the_sql_type_dropped(self):
        # BIND-VIEWDEF-DECLARE: a source known to the millisecond, held as a DATE, still lost its time of day.
        dated = rb("Condition", CONDITION, [{"column": KEY + [{"name": "onset", "path": "onset.ofType(dateTime)"}]}],
                   {"onset": "date"})
        fine = read_declarations({"declarations": [{"kind": "fact", "fact": "precision", "value": "Millisecond",
                                                    "path": "Condition.onsetDateTime", "measures": ["DxMeasure"]}]})
        hour = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="Hour"),))
        report = run_check({"Condition": dated}, hour, fine)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn("compares it at Hour precision", str(report))
        day = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="Day"),))
        self.assertEqual(run_check({"Condition": dated}, day, fine).outcome, RUNS_DECLARED)

    def test_a_refusal_names_its_defines_in_plain_words(self):
        # BIND-VIEWDEF-CHECK: the refusal names each define, and its verb agrees with how many there are.
        one = Refusal(measure="M", fhir_type="Immunization", path="vaccineCode.coding", defines=("Numerator",),
                      loss=None, need="reads the whole list", fix="Keep it")
        self.assertIn('"Numerator" reads the whole list.', str(one))
        two = Refusal(measure="M", fhir_type="Immunization", path="vaccineCode.coding",
                      defines=("Denominator Exceptions", "Numerator"), loss=None, need="reads the whole list",
                      fix="Keep it")
        self.assertIn('"Denominator Exceptions" and "Numerator" read the whole list.', str(two))
        three = Refusal(measure="M", fhir_type="Encounter", path="", defines=("A", "B", "C"), loss=None,
                        need="retrieves every Encounter with no code filter", fix="Keep it")
        self.assertIn('"A", "B" and "C" retrieve every Encounter', str(three))

    def test_a_list_read_by_position_needs_its_order(self):
        positional = needs(paths=CODINGS + (PathRequirement(path="code.coding", defines=("First",), positional=True),))
        report = run_check({"Condition": faithful_codes()}, positional)
        self.assertEqual(report.outcome, REFUSED)
        self.assertIn("%rowIndex", str(report))

    def test_an_approximation_runs_and_is_listed(self):
        dated = rb("Condition", CONDITION, [{"column": KEY + [{"name": "onset", "path": "onset.ofType(dateTime)"}]}],
                   {"onset": "date"})
        full = needs(paths=(PathRequirement(path="onsetDateTime", defines=("Recent",), precision="full"),))
        decl = read_declarations({"declarations": [{"kind": "approximation", "accepts": "truncated",
                                                    "path": "Condition.onsetDateTime", "measures": ["DxMeasure"],
                                                    "why": "onsets are recorded by day"}]})
        report = run_check({"Condition": dated}, full, decl)
        self.assertEqual(report.outcome, RUNS_DECLARED)
        self.assertIn("results may differ", report.declarations[0].describe())

    def test_a_type_with_no_view_and_a_whole_resource_are_refused(self):
        req = {**needs(), "Encounter": TypeRequirements(retrieves=(RetrieveRequirement(define="Visits"),))}
        report = run_check({"Condition": faithful_codes()}, req)
        self.assertIn("Add a ViewDefinition over Encounter", str(report))
        report = run_check({"Condition": faithful_codes()}, needs(whole=True))
        self.assertIn("reads whole Condition resources", str(report))

    def test_a_whole_read_needs_every_path_under_it(self):
        whole = needs(paths=(PathRequirement(path="code", defines=("Codes",), whole=True),))
        report = run_check({"Condition": faithful_codes()}, whole)
        absent = sorted(r.path for r in report.refusals if r.loss.kind == "absent")
        self.assertIn("code.text", absent)
        self.assertIn("code.coding.display", absent)

    def test_no_requirements_from_the_service_is_refused(self):
        with self.assertRaises(ViewDefinitionRefused):
            run_check({"Condition": faithful_codes()}, None)


class DeclarationsTest(unittest.TestCase):

    def test_a_declaration_names_its_measures(self):
        with self.assertRaisesRegex(DeclarationError, "no global declaration"):
            read_declarations({"declarations": [{"kind": "fact", "fact": "single-element", "path": "Condition.code"}]})

    def test_a_fact_is_one_the_check_knows(self):
        with self.assertRaisesRegex(DeclarationError, "a fact is one of"):
            read_declarations({"declarations": [{"kind": "fact", "fact": "trust-me", "path": "Condition",
                                                 "measures": ["M"]}]})


class ResolverTest(unittest.TestCase):

    def _resolver(self, declarations=()):
        return ViewDefinitionDataResolver(views={"Condition": "c.vd.condition"}, rebuilds={"Condition": first_only()},
                                          structs={"Condition": CONDITION}, declarations=declarations)

    def test_admit_refuses_and_keeps_the_report(self):
        resolver = self._resolver()
        graph = LibraryGraph(defines=[], dependencies={}, boundaries=[], materialized_defines=[], compiler_version="1",
                             data_requirements=needs(retrieves=(RetrieveRequirement(define="Dx", code_path="code",
                                                                                   code_filter={"codes": [{
                                                                                       "system": SNOMED,
                                                                                       "code": "44054006"}]}),)))
        with self.assertRaises(ViewDefinitionRefused) as e:
            resolver.admit(graph, library="DxMeasure", terminology=None, run=None)
        self.assertEqual(e.exception.report.outcome, REFUSED)
        self.assertIs(resolver.last_report, e.exception.report)

    def test_a_session_resolver_binds_its_frames_and_keeps_nothing(self):
        # BIND-VIEWDEF, BIND-RELATION: a rebuild bound as a DataFrame is read as a DataFrame, and never kept.
        from cql_databricks.resolvers.interfaces import (CallSite, DataFrameRelation, RetrieveRequest,
                                                          TableRelation)

        frame = object()
        session = ViewDefinitionDataResolver(frames={"Condition": frame}, rebuilds={"Condition": first_only()},
                                             structs={"Condition": CONDITION})
        site = CallSite(id="s1", kind="retrieve", library="DxMeasure", version="1.0.0", define="Dx",
                        request=RetrieveRequest(fhir_type="Condition"))
        relation = session.retrieve(site)
        self.assertIsInstance(relation, DataFrameRelation)
        self.assertIs(relation.frame, frame)
        self.assertFalse(session.reusable)
        self.assertTrue(session.identity().startswith("viewdefs:session:Condition:"))
        self.assertEqual(session.types(), frozenset({"Condition"}))
        tables = self._resolver()
        self.assertIsInstance(tables.retrieve(site), TableRelation)
        self.assertTrue(tables.reusable)

    def test_a_resolver_takes_views_or_frames(self):
        with self.assertRaisesRegex(ValueError, "views or as frames"):
            ViewDefinitionDataResolver(views={"Condition": "c.vd.condition"}, frames={"Condition": object()},
                                       rebuilds={}, structs={})
        with self.assertRaisesRegex(ValueError, "views or as frames"):
            ViewDefinitionDataResolver(rebuilds={}, structs={})

    def test_the_identity_covers_the_declarations(self):
        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "single-element",
                                                    "path": "Condition.code.coding", "measures": ["DxMeasure"]}]})
        self.assertNotEqual(self._resolver().identity(), self._resolver(decl).identity())

    def test_coverage_counts_each_outcome(self):
        decl = read_declarations({"declarations": [{"kind": "fact", "fact": "single-element",
                                                    "path": "Condition.code.coding", "measures": ["Declared"]}]})
        graph = LibraryGraph(defines=[], dependencies={}, boundaries=[], materialized_defines=[], compiler_version="1",
                             data_requirements={"Condition": TypeRequirements(
                                 paths=term("code.coding.system", "code.coding.code"),
                                 retrieves=(RetrieveRequirement(define="Dx", code_path="code", code_filter={
                                     "codes": [{"system": SNOMED, "code": "44054006"}]}),))})
        none = LibraryGraph(defines=[], dependencies={}, boundaries=[], materialized_defines=[], compiler_version="1",
                            data_requirements={})
        report = coverage(self._resolver(decl), {"Refused": graph, "Declared": graph, "NoData": none})
        self.assertEqual([r["outcome"] for r in report.rows()], [RUNS_DECLARED, RUNS, REFUSED])
        self.assertEqual(report.summary, "3 measures: 1 run, 1 run under declarations, 1 refused")
        self.assertTrue(str(report).startswith(report.summary))


def first_only():
    return rb("Condition", CONDITION, [{"column": KEY + [
        {"name": "system", "path": "code.coding.first().system"},
        {"name": "code", "path": "code.coding.first().code"}]}], {"system": "string", "code": "string"})


if __name__ == "__main__":
    unittest.main()
