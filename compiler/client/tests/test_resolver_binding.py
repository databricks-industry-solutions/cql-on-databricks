"""BIND-CALL-SITE, BIND-RELATION, CLIENT-DATA-RESOLVER, CLIENT-TERMINOLOGY-RESOLVER, CLIENT-RESOLVER-IDENTITY: a run's
resolvers turned into the compile request's rules and site maps, and the binder that does it at each compile.
"""
from __future__ import annotations

import unittest
from types import SimpleNamespace

from pyspark.sql.types import LongType, StringType, StructField, StructType

from cql_databricks.compiler.binding import bound_request
from cql_databricks.resolvers.data import DataFrameDataResolver, SchemaDataResolver, TableDataResolver
from cql_databricks.compiler.providers import CompileRequest, LibraryGraph, ResourceSchema
from cql_databricks.compiler.relations import VIEW_PREFIX, ResolverError, bind
from cql_databricks.compiler.resolver_binder import ResolverBinder
from cql_databricks.resolvers.interfaces import (CallSite, DataFrameRelation, DataResolver, Overlay, RetrieveRequest,
                                               TableRelation, TerminologyResolver, ValueSetRef, VolumeRelation)
from cql_databricks.resolvers.terminology import FolderTerminologyResolver, TableTerminologyResolver

PATIENT = ResourceSchema(fhir_type="Patient",
                         struct=StructType([StructField(n, StringType()) for n in
                                            ("id", "gender")]),
                         ddl="id STRING, gender STRING",
                         patient_context=True)


def _schemas(types):
    return {t: PATIENT for t in types}


#: DATA-MODEL-SUBSET: the shape every fake view and table reports: its columns, as Spark type text.
SHAPE = "struct<`id`:string,`gender`:string>"


class _Runner:
    """Records every statement; answers the two shape reads (`DATA-MODEL-SUBSET`) as a catalog would."""

    def __init__(self):
        self.statements = []

    def __call__(self, statement, params=None):
        self.statements.append((statement, dict(params or {})))
        if "information_schema.columns" in statement:
            wanted = (params or {}).get("table")
            return [{"table_name": t, "column_name": c, "full_data_type": "string"}
                    for t in ("condition", "patient") if wanted in (None, t) for c in ("id", "gender")]
        return []


class _Frame:
    def __init__(self):
        self.schema = StructType([StructField("id", StringType()), StructField("gender", StringType())])
        self.views = []

    def createOrReplaceTempView(self, name):
        self.views.append(name)


class _ContractFrame:
    """A frame on the contract (`BIND-CONTRACT`): `patient_id` and a `resource` struct holding a subset of Patient."""

    def __init__(self, *, birth_date=True):
        fields = [StructField("id", StringType())] + ([StructField("birthDate", StringType())] if birth_date else [])
        self.schema = StructType([StructField("patient_id", LongType()), StructField("resource", StructType(fields))])
        self.views = []

    def createOrReplaceTempView(self, name):
        self.views.append(name)


def _no_schemas(types):
    raise AssertionError("a frame on the contract is not reshaped, so the model's schema is not read")


class _PerSite(DataResolver):
    def __init__(self, relations, *, name="acme.fhir", reusable=True):
        self.relations, self.name, self.reusable = relations, name, reusable

    def identity(self):
        return self.name

    def types(self):
        return frozenset(self.relations)

    def retrieve(self, site):
        return self.relations[site.request.fhir_type]


class _SiteTerms(TerminologyResolver):
    def identity(self):
        return "per-site"

    def expansions(self, site):
        return TableRelation(name=f"vs.{site.define.lower()}.valueset")

    def find_code(self, code, system):
        return []


def _retrieve(sid, fhir_type, define="D"):
    return CallSite(id=sid, kind=CallSite.RETRIEVE, library="L", version="1", define=define,
                    request=RetrieveRequest(fhir_type=fhir_type))


def _value_set(sid, define="D"):
    return CallSite(id=sid, kind=CallSite.VALUE_SET, library="L", version="1", define=define,
                    request=ValueSetRef(id="urn:vs:a"))


TERMS = TableTerminologyResolver("acme.terminology.valueset", _Runner())


class BindTest(unittest.TestCase):
    def test_rules_need_no_call_sites(self):
        """BIND-CALL-SITE, BIND-PUBLISHED-VIEW: resolvers that bind by rule are sent as their rules."""
        run = _Runner()
        bound = bind(None, data=SchemaDataResolver("acme.data"), terminology=TERMS, run=run, schemas=_schemas)
        self.assertEqual(bound.data, {"rule": {"schema": "acme.data", "identity": "acme.data"},
                                      "shapes": {"condition": SHAPE, "patient": SHAPE}})
        # DATA-MODEL-SUBSET: every view's shape is read in one query over the catalog's information_schema.
        self.assertEqual(run.statements, [(
            "SELECT table_name, column_name, full_data_type FROM `acme`.information_schema.columns "
            "WHERE table_schema = :schema ORDER BY table_name, ordinal_position", {"schema": "data"})])
        self.assertEqual(bound.terminology, {"rule": [{"table": "acme.terminology.valueset",
                                                       "identity": "acme.terminology"}]})
        self.assertEqual(bound.terminology_tables, ("acme.terminology.valueset",))
        self.assertTrue(bound.reusable)

    def test_a_per_site_resolver_answers_each_retrieve_site(self):
        """BIND-CALL-SITE: two retrieves of one type in two defines are two sites, each answered."""
        data = _PerSite({"Condition": TableRelation(name="acme.fhir.condition")})
        sites = [_retrieve("retrieve_a", "Condition", "A"), _retrieve("retrieve_b", "Condition", "B"),
                 _value_set("valueset_c")]
        run = _Runner()
        bound = bind(sites, data=data, terminology=TERMS, run=run, schemas=_schemas)
        self.assertEqual(bound.data, {"sites": {
            "retrieve_a": {"table": "acme.fhir.condition", "identity": "acme.fhir"},
            "retrieve_b": {"table": "acme.fhir.condition", "identity": "acme.fhir"}},
            "shapes": {"Condition": SHAPE}})
        # DATA-MODEL-SUBSET: one table bound at two sites has its columns read once, from information_schema,
        # which reports a long struct whole where DESCRIBE TABLE cuts it short.
        self.assertEqual(run.statements, [(
            "SELECT column_name, full_data_type FROM `acme`.information_schema.columns "
            "WHERE table_schema = :schema AND table_name = :table ORDER BY ordinal_position",
            {"schema": "fhir", "table": "condition"})])

    def test_a_rule_schema_with_no_views_fails_naming_it(self):
        """DATA-MODEL-SUBSET: no view means no shape to read; the run fails before it compiles."""
        with self.assertRaisesRegex(ResolverError, "acme.data has no view or table"):
            bind(None, data=SchemaDataResolver("acme.data"), terminology=None, run=lambda st, p=None: [],
                 schemas=_schemas)

    def test_one_type_bound_to_tables_of_different_shapes_fails(self):
        """DATA-MODEL-SUBSET: one run reads one shape of a type."""
        class _Two(_PerSite):
            def retrieve(self, site):
                return TableRelation(name=f"acme.fhir.{site.define.lower()}")

        def run(statement, params=None):
            return [{"column_name": "id", "full_data_type": "string"}] + (
                [{"column_name": "gender", "full_data_type": "string"}] if params["table"] == "a" else [])
        with self.assertRaisesRegex(ResolverError, "acme.fhir.a and acme.fhir.b, whose shapes differ"):
            bind([_retrieve("retrieve_a", "Condition", "A"), _retrieve("retrieve_b", "Condition", "B")],
                 data=_Two({"Condition": None}), terminology=None, run=run, schemas=_schemas)

    def test_a_reshaped_relation_is_a_contract_view_with_the_models_shape(self):
        """DATA-MODEL-SUBSET, BIND-RESHAPE, BIND-CONTRACT, DATA-SUBJECT-KEY: a volume is reshaped to the model's struct
        as ``resource``, its subject key as ``patient_id``; that row is its shape."""
        run = _Runner()
        data = _PerSite({"Patient": VolumeRelation(path="/Volumes/c/s/v/fhir", fhir_type="Patient")})
        bound = bind([_retrieve("retrieve_a", "Patient")], data=data, terminology=None, run=run, schemas=_schemas)
        self.assertEqual(bound.data["shapes"],
                         {"Patient": "struct<`patient_id`:string,`resource`:struct<id:string,gender:string>>"})
        created = run.statements[0][0]
        self.assertIn("'gender', `__r`.`gender`", created)
        self.assertIn("END AS `resource`", created)
        self.assertIn("get_json_object(`value`, '$.id') AS `patient_id`", created)
        self.assertNotIn("AS `__resource`", created)

    def test_a_per_site_terminology_answers_each_value_set_site(self):
        bound = bind([_value_set("valueset_a", "A"), _value_set("valueset_b", "B")], data=None,
                     terminology=_SiteTerms(), run=_Runner(), schemas=_schemas)
        self.assertEqual(bound.terminology["sites"]["valueset_a"], [{"table": "vs.a.valueset", "identity": "per-site"}])
        self.assertEqual(bound.terminology["sites"]["valueset_b"][0]["table"], "vs.b.valueset")

    def test_a_per_site_resolver_without_sites_fails(self):
        with self.assertRaises(ResolverError):
            bind(None, data=_PerSite({"Patient": TableRelation(name="a.b.c")}), terminology=None, run=_Runner(),
                 schemas=_schemas)

    def test_a_type_the_resolver_does_not_serve_fails_naming_it(self):
        """CLIENT-DATA-RESOLVER: a retrieved type outside types() fails before the run."""
        with self.assertRaises(ResolverError) as caught:
            bind([_retrieve("retrieve_a", "Condition")], data=TableDataResolver({"Patient": "acme.fhir.patient"}),
                 terminology=None, run=_Runner(), schemas=_schemas)
        self.assertIn("Condition", str(caught.exception))

    def test_retrieves_with_no_data_resolver_fail(self):
        with self.assertRaises(ResolverError):
            bind([_retrieve("retrieve_a", "Patient")], data=None, terminology=None, run=_Runner(), schemas=_schemas)

    def test_data_free_cql_binds_nothing(self):
        bound = bind([], data=None, terminology=None, run=_Runner(), schemas=_schemas)
        self.assertEqual((bound.data, bound.terminology, bound.reusable), ({}, {}, True))

    def test_a_dataframe_on_a_warehouse_fails_naming_the_resolver(self):
        """BIND-RELATION: one path, no silent fallback: nothing is materialized for the warehouse."""
        data = DataFrameDataResolver({"Patient": _Frame()}, name="dev-frames")
        with self.assertRaises(ResolverError) as caught:
            bind([_retrieve("retrieve_a", "Patient")], data=data, terminology=None, run=_Runner(), schemas=_schemas)
        self.assertIn("dev-frames", str(caught.exception))
        self.assertIn("warehouse", str(caught.exception))

    def test_a_dataframe_of_fhir_fields_is_reshaped_into_a_view_the_client_owns(self):
        """BIND-RELATION, BIND-RESHAPE: a frame with no `resource` column is rebuilt to the contract, and a development
        resolver makes the run unkept (CLIENT-RESOLVER-IDENTITY)."""
        frame, run = _Frame(), _Runner()
        bound = bind([_retrieve("retrieve_a", "Patient")], data=DataFrameDataResolver({"Patient": frame}),
                     terminology=None, run=run, schemas=_schemas, spark=object())
        view = bound.data["sites"]["retrieve_a"]["table"]
        self.assertTrue(view.startswith(VIEW_PREFIX))
        self.assertEqual(frame.views, [bound.views[0]])
        created = [s for s, _ in run.statements if s.startswith("CREATE OR REPLACE TEMPORARY VIEW")]
        self.assertEqual(len(created), 1)
        self.assertIn("'id', `__r`.`id`", created[0])
        self.assertIn("AS `resource`", created[0])
        self.assertIn("AS `patient_id`", created[0])
        self.assertFalse(bound.reusable)

    def test_a_dataframe_on_the_contract_passes_through_with_its_own_shape(self):
        """BIND-RELATION, DATA-MODEL-SUBSET: a frame with a `resource` column is not reshaped. The request carries its
        own columns, so a path it leaves out fails the compile (DATA-PATH-IN-SCHEMA) and never reads as null."""
        frame, run = _ContractFrame(), _Runner()
        bound = bind([_retrieve("retrieve_a", "Patient")], data=DataFrameDataResolver({"Patient": frame}),
                     terminology=None, run=run, schemas=_no_schemas, spark=object())
        view = bound.data["sites"]["retrieve_a"]["table"]
        self.assertTrue(view.startswith(VIEW_PREFIX))
        self.assertEqual(frame.views, [view])
        self.assertEqual(bound.views, (view,))
        self.assertEqual(run.statements, [], "nothing is reshaped, so no view is created over the frame")
        self.assertEqual(bound.data["shapes"],
                         {"Patient": "struct<`patient_id`:bigint,`resource`:struct<id:string,birthDate:string>>"})
        self.assertFalse(bound.reusable)

    def test_two_contract_frames_of_one_type_with_different_shapes_fail(self):
        """DATA-MODEL-SUBSET: one run reads one shape of a type, whichever relations serve it."""
        frames = {"retrieve_a": _ContractFrame(), "retrieve_b": _ContractFrame(birth_date=False)}

        class _TwoFrames(DataResolver):
            reusable = False

            def identity(self):
                return "two-frames"

            def types(self):
                return frozenset({"Patient"})

            def retrieve(self, site):
                return DataFrameRelation(frame=frames[site.id], fhir_type="Patient")

        with self.assertRaises(ResolverError) as caught:
            bind([_retrieve("retrieve_a", "Patient"), _retrieve("retrieve_b", "Patient")], data=_TwoFrames(),
                 terminology=None, run=_Runner(), schemas=_no_schemas, spark=object())
        self.assertIn("shapes differ", str(caught.exception))

    def test_a_volume_relation_reads_its_ndjson_through_the_reshape(self):
        run = _Runner()
        data = _PerSite({"Patient": VolumeRelation(path="/Volumes/c/s/v/fhir", fhir_type="Patient")})
        bound = bind([_retrieve("retrieve_a", "Patient")], data=data, terminology=None, run=run, schemas=_schemas)
        self.assertIn("read_files('/Volumes/c/s/v/fhir/Patient.ndjson', format => 'text')", run.statements[0][0])
        self.assertEqual(bound.views, (bound.data["sites"]["retrieve_a"]["table"],))

    def test_terminology_layers_are_sent_in_order_with_each_identity(self):
        """CLIENT-RESOLVER-OVERLAY: the first layer that holds a value set serves it."""
        dev = TableTerminologyResolver("dev.vs.valueset", _Runner())
        bound = bind(None, data=None, run=_Runner(), schemas=_schemas, terminology=Overlay(dev, TERMS))
        self.assertEqual([t["table"] for t in bound.terminology["rule"]],
                         ["dev.vs.valueset", "acme.terminology.valueset"])

    def test_a_volume_of_value_sets_becomes_a_view_and_refuses_compose_only_sets(self):
        """CLIENT-TERMINOLOGY-RESOLVER: a value set must carry its expansion."""
        run = _Runner()
        bound = bind(None, data=None, run=run, schemas=_schemas,
                     terminology=FolderTerminologyResolver("/Volumes/acme/vs/json"))
        self.assertTrue(bound.terminology["rule"][0]["table"].startswith(VIEW_PREFIX))
        self.assertIn("explode(concat(", run.statements[-1][0])

        class _Bare(_Runner):
            def __call__(self, statement, params=None):
                super().__call__(statement, params)
                return [{"url": "urn:vs:compose"}] if "IS NULL" in statement else []

        bare = _Bare()
        with self.assertRaises(ResolverError) as caught:
            bind(None, data=None, run=bare, schemas=_schemas,
                 terminology=FolderTerminologyResolver("/Volumes/acme/vs/json"))
        self.assertIn("urn:vs:compose", str(caught.exception))


class _Service:
    def __init__(self, sites):
        self.sites, self.described = sites, []

    def describe(self, request):
        self.described.append(request)
        return LibraryGraph(defines=[], dependencies={}, boundaries=[], materialized_defines=[], compiler_version="t",
                            sites=self.sites)


def _library(binder, service):
    return SimpleNamespace(binder=binder, provider=service)


class ResolverBinderTest(unittest.TestCase):
    def test_a_compile_bound_by_rule_makes_no_describe_call(self):
        """BIND-CALL-SITE, SVC-COMPILE-BATCH: one compiler call."""
        service = _Service(None)
        binder = ResolverBinder(data=SchemaDataResolver("acme.data"), terminology=TERMS, run=_Runner,
                                schemas=_schemas)
        bound = bound_request(_library(binder, service), CompileRequest(cql="library X"))
        self.assertEqual(service.described, [])
        self.assertEqual(bound.data["rule"]["schema"], "acme.data")
        self.assertEqual(bound.to_json()["data"], {"rule": {"identity": "acme.data", "schema": "acme.data"},
                                                   "shapes": {"condition": SHAPE, "patient": SHAPE}})

    def test_a_session_reads_its_data_shapes_once(self):
        """DATA-MODEL-SUBSET: the binder keeps the shapes it read; forget_shapes reads them again."""
        runner = _Runner()
        binder = ResolverBinder(data=SchemaDataResolver("acme.data"), terminology=TERMS, run=lambda: runner,
                                schemas=_schemas)
        library = _library(binder, _Service(None))
        reads = lambda: sum("information_schema" in st for st, _ in runner.statements)
        first = bound_request(library, CompileRequest(cql="library X"))
        second = bound_request(library, CompileRequest(cql="library Y"))
        self.assertEqual(reads(), 1)
        self.assertEqual(first.data["shapes"], second.data["shapes"])
        binder.forget_shapes()
        bound_request(library, CompileRequest(cql="library Z"))
        self.assertEqual(reads(), 2)

    def test_a_per_site_resolver_asks_describe_with_the_compiles_own_request(self):
        service = _Service((_retrieve("retrieve_a", "Patient"),))
        binder = ResolverBinder(data=TableDataResolver({"Patient": "acme.fhir.patient"}), terminology=TERMS,
                                run=_Runner, schemas=_schemas)
        request = CompileRequest(cql="library X")
        bound = bound_request(_library(binder, service), request)
        self.assertEqual(service.described, [request])
        self.assertEqual(bound.data["sites"]["retrieve_a"]["table"], "acme.fhir.patient")

    def test_a_per_site_resolver_admits_the_library_before_it_binds(self):
        """BIND-VIEWDEF-CHECK: the resolver sees the describe graph and the library's name first, and a refusal there
        binds nothing."""
        class Refusing(TableDataResolver):
            def __init__(self):
                super().__init__({"Patient": "acme.fhir.patient"})
                self.admitted, self.asked = [], 0

            def admit(self, graph, *, library, terminology, run):
                self.admitted.append((library, graph.sites))
                raise ResolverError("not this library")

            def retrieve(self, site):
                self.asked += 1
                return super().retrieve(site)

        data = Refusing()
        binder = ResolverBinder(data=data, terminology=TERMS, run=_Runner, schemas=_schemas)
        sites = (_retrieve("retrieve_a", "Patient"),)
        with self.assertRaisesRegex(ResolverError, "not this library"):
            bound_request(_library(binder, _Service(sites)), CompileRequest(cql="library Screening version '1'"))
        self.assertEqual(data.admitted, [("Screening", sites)])
        self.assertEqual(data.asked, 0)

    def test_resolvers_may_be_factories_called_on_first_compile(self):
        made = []
        binder = ResolverBinder(data=lambda: made.append(1) or SchemaDataResolver("acme.data"), terminology=None,
                                run=_Runner, schemas=_schemas)
        self.assertEqual(made, [])
        bound_request(_library(binder, _Service(None)), CompileRequest(cql="library X"))
        self.assertEqual(made, [1])

    def test_a_durable_compile_refuses_a_development_resolver(self):
        """CLIENT-RESOLVER-IDENTITY: its results are never kept."""
        binder = ResolverBinder(data=DataFrameDataResolver({"Patient": _Frame()}), terminology=None, run=_Runner,
                                spark=object(), schemas=_schemas)
        with self.assertRaises(ResolverError):
            bound_request(_library(binder, _Service((_retrieve("retrieve_a", "Patient"),))),
                          CompileRequest(cql="library X"), durable=True)

    def test_an_older_service_that_reports_no_sites_fails(self):
        binder = ResolverBinder(data=TableDataResolver({"Patient": "acme.fhir.patient"}), run=_Runner,
                                schemas=_schemas)
        with self.assertRaisesRegex(Exception, "call sites"):
            bound_request(_library(binder, _Service(None)), CompileRequest(cql="library X"))


if __name__ == "__main__":
    unittest.main()
