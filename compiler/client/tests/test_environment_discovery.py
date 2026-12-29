"""CLIENT-ENVIRONMENT, CLIENT-ENVIRONMENT-RESOLVER, BIND-PUBLISHED-VIEW, RUN-CLIENT-RESULT-IDENTITY: environments found
by tags with inheritance, over fake discovery rows.
"""
from __future__ import annotations

import unittest

from cql_databricks.resolvers import environment
from cql_databricks.resolvers.environment import (DATA, DEFAULT_TAG, DRAFT, KNOWLEDGE, NAME_TAG, OFFICIAL, ROLE_TAG,
                                                  EnvironmentDataResolver, EnvironmentLookupError, EnvironmentResolver,
                                                  official_identities, read_environments)
from cql_databricks.resolvers.environment_rows import environment_rows, listed, standard_environment, tag
from cql_databricks.resolvers.interfaces import CallSite, RetrieveRequest, TableRelation


def site(fhir_type):
    return CallSite(id="retrieve_1", kind=CallSite.RETRIEVE, library="L", version="1", define="D",
                    request=RetrieveRequest(fhir_type=fhir_type))


class _Runner:
    """Answers the discovery statement with ``rows``; counts the statements."""

    def __init__(self, rows):
        self.rows = rows
        self.statements = []

    def __call__(self, statement, params=None):
        self.statements.append(statement)
        return self.rows


def schema(catalog, name, **tags):
    return [tag("schema", catalog, name, None, key, value) for key, value in tags.items()]


def table(catalog, name, table_name, **tags):
    return [tag("table", catalog, name, table_name, key, value) for key, value in tags.items()]


def named(rows, name):
    return next(e for e in read_environments(rows) if e.name == name)


#: An environment named on its catalog, with one schema per role and the tables of data and knowledge listed.
def catalog_environment(name="clinic", catalog="clinic_cat"):
    return ([tag("catalog", catalog, None, None, NAME_TAG, name)]
            + schema(catalog, "fhir", **{ROLE_TAG: DATA}) + [listed(catalog, "fhir", "patient"),
                                                            listed(catalog, "fhir", "condition")]
            + schema(catalog, "content", **{ROLE_TAG: KNOWLEDGE})
            + [listed(catalog, "content", t) for t in ("library", "measure", "valueset")]
            + schema(catalog, "kept", **{ROLE_TAG: OFFICIAL}) + schema(catalog, "mine", **{ROLE_TAG: DRAFT}))


class DiscoveryTest(unittest.TestCase):
    def setUp(self):
        self._checked = environment._governance_checked
        environment._governance_checked = True

    def tearDown(self):
        environment._governance_checked = self._checked

    def test_one_statement_reads_every_tag_view_and_the_member_tables(self):
        """CLIENT-ENVIRONMENT: catalog, schema and table tags and the data and knowledge schemas' tables, as the
        caller, in one round trip."""
        run = _Runner(environment_rows("example", "cql_main", default=True))
        resolver = EnvironmentResolver(run)
        resolver.default()
        resolver.get("example")
        (statement,) = run.statements
        for view in ("catalog_tags", "schema_tags", "table_tags", "information_schema.tables"):
            self.assertIn(f"system.information_schema.{view.split('.')[-1]}", statement)

    def test_a_name_on_the_catalog_is_inherited_by_its_schemas_and_tables(self):
        """CLIENT-ENVIRONMENT: everything under the name inherits it; a listed table inherits its schema's role."""
        env = named(catalog_environment(), "clinic")
        self.assertEqual(env.problems, ())
        self.assertEqual(dict(env.data), {"condition": ("clinic_cat", "fhir", "condition"),
                                          "patient": ("clinic_cat", "fhir", "patient")})
        self.assertEqual(env.knowledge_table("valueset"), ("clinic_cat", "content", "valueset"))
        self.assertEqual((env.draft, env.official), (("clinic_cat", "mine"), ("clinic_cat", "kept")))
        self.assertEqual(env.data_schema, ("clinic_cat", "fhir"))

    def test_a_schema_with_no_role_is_not_a_member(self):
        """CLIENT-ENVIRONMENT: a user's own schema inside an environment's catalog has no role and is ignored."""
        rows = catalog_environment() + [listed("clinic_cat", "scratch", "patient")]
        env = named(rows, "clinic")
        self.assertEqual(env.problems, ())
        self.assertEqual(dict(env.data), dict(named(catalog_environment(), "clinic").data))

    def test_members_may_sit_in_different_catalogs(self):
        """CLIENT-ENVIRONMENT: the name on schemas in two catalogs makes one environment."""
        rows = (schema("raw", "fhir", **{NAME_TAG: "split", ROLE_TAG: DATA}) + [listed("raw", "fhir", "patient")]
                + schema("gov", "content", **{NAME_TAG: "split", ROLE_TAG: KNOWLEDGE, DEFAULT_TAG: "true"})
                + [listed("gov", "content", t) for t in ("library", "measure", "valueset")]
                + schema("work", "kept", **{NAME_TAG: "split", ROLE_TAG: OFFICIAL})
                + schema("work", "mine", **{NAME_TAG: "split", ROLE_TAG: DRAFT}))
        env = EnvironmentResolver(_Runner(rows)).default()
        self.assertEqual((env.name, env.catalogs()), ("split", ("gov", "raw", "work")))

    def test_a_different_name_lower_down_fails_both_environments(self):
        """CLIENT-ENVIRONMENT: an object belongs to at most one environment."""
        rows = catalog_environment() + schema("clinic_cat", "fhir", **{NAME_TAG: "other"})
        resolver = EnvironmentResolver(_Runner(rows))
        for name in ("clinic", "other"):
            with self.assertRaisesRegex(EnvironmentLookupError, "belongs to at most one environment"):
                resolver.get(name)

    def test_the_nearest_role_wins(self):
        """CLIENT-ENVIRONMENT: a table's own role overrides its schema's."""
        rows = (catalog_environment()
                + [listed("clinic_cat", "fhir", "valueset")] + table("clinic_cat", "fhir", "valueset",
                                                                     **{ROLE_TAG: KNOWLEDGE})
                + table("clinic_cat", "content", "valueset", **{ROLE_TAG: DATA}))
        env = named(rows, "clinic")
        self.assertEqual(env.knowledge_table("valueset"), ("clinic_cat", "fhir", "valueset"))
        self.assertIn("valueset", dict(env.data))
        # BIND-PUBLISHED-VIEW: a data schema holding a table of another role no longer binds by rule.
        self.assertIsNone(env.data_schema)

    def test_a_users_table_in_a_draft_schema_stays_draft(self):
        """CLIENT-ENVIRONMENT: draft and official schemas' tables are never listed, so a table a user creates there is
        a result, never data; one tagged with another role fails loud."""
        quiet = named(catalog_environment() + [listed("clinic_cat", "mine", "patient")], "clinic")
        self.assertEqual(dict(quiet.data), dict(named(catalog_environment(), "clinic").data))
        tagged = named(catalog_environment() + table("clinic_cat", "mine", "observation", **{ROLE_TAG: DATA}),
                       "clinic")
        self.assertIn("cannot change its role", "; ".join(tagged.problems))
        self.assertNotIn("observation", dict(tagged.data))


class FailLoudTest(unittest.TestCase):
    """CLIENT-ENVIRONMENT-RESOLVER: every rule an environment breaks is named when a run resolves it."""

    def setUp(self):
        self._checked = environment._governance_checked
        environment._governance_checked = True

    def tearDown(self):
        environment._governance_checked = self._checked

    def assertFails(self, rows, pattern, name="clinic"):
        with self.assertRaisesRegex(EnvironmentLookupError, pattern):
            EnvironmentResolver(_Runner(rows)).get(name)

    def without(self, rows, schema_name):
        return [r for r in rows if r["schema_name"] != schema_name]

    def test_a_missing_role_fails(self):
        base = catalog_environment()
        self.assertFails(self.without(base, "fhir"), "no data table")
        self.assertFails(self.without(base, "content"), "no knowledge table library")
        self.assertFails(self.without(base, "kept"), f"no schema has {ROLE_TAG} = {OFFICIAL}")
        self.assertFails(self.without(base, "mine"), f"no schema has {ROLE_TAG} = {DRAFT}")

    def test_more_than_one_draft_or_official_schema_fails(self):
        self.assertFails(catalog_environment() + schema("clinic_cat", "mine2", **{ROLE_TAG: DRAFT}),
                         "2 schemas have cql_databricks_role = draft")
        self.assertFails(catalog_environment() + schema("clinic_cat", "kept2", **{ROLE_TAG: OFFICIAL}),
                         "2 schemas have cql_databricks_role = official")

    def test_the_same_fhir_type_or_knowledge_table_twice_fails(self):
        twice = catalog_environment() + schema("clinic_cat", "more", **{ROLE_TAG: DATA}) + [
            listed("clinic_cat", "more", "patient"), listed("clinic_cat", "more", "measure")]
        self.assertFails(twice, "the data table patient is found 2 times: clinic_cat.fhir.patient, "
                                "clinic_cat.more.patient")
        knowledge = catalog_environment() + table("clinic_cat", "fhir", "library", **{ROLE_TAG: KNOWLEDGE})
        self.assertFails(knowledge + [listed("clinic_cat", "fhir", "library")], "the knowledge table library is "
                                                                                "found 2 times")

    def test_draft_or_official_on_a_table_fails(self):
        for role in (DRAFT, OFFICIAL):
            self.assertFails(catalog_environment() + table("clinic_cat", "fhir", "patient", **{ROLE_TAG: role}),
                             "go on a schema only")

    def test_a_name_or_default_on_a_table_fails(self):
        self.assertFails(catalog_environment() + table("clinic_cat", "fhir", "patient", **{NAME_TAG: "clinic"}),
                         "the name goes on a catalog or a schema")
        self.assertFails(catalog_environment() + table("clinic_cat", "fhir", "patient", **{DEFAULT_TAG: "true"}),
                         "the default goes on a catalog or a schema")

    def test_an_unknown_role_fails(self):
        self.assertFails(catalog_environment() + schema("clinic_cat", "odd", **{ROLE_TAG: "results"}),
                         "a role is one of data, knowledge, draft, official")

    def test_two_defaults_fail_naming_both_and_none_fails_naming_the_tag(self):
        two = environment_rows("one", "a", default=True) + environment_rows("two", "b", default=True)
        with self.assertRaisesRegex(EnvironmentLookupError, "2 environments are tagged .*: one, two"):
            EnvironmentResolver(_Runner(two)).default()
        with self.assertRaisesRegex(EnvironmentLookupError, f"no environment you can see is tagged {DEFAULT_TAG}.*one"):
            EnvironmentResolver(_Runner(environment_rows("one", "a"))).default()

    def test_a_broken_environment_does_not_hide_the_others(self):
        """CLIENT-ENVIRONMENT-RESOLVER: one environment's problems fail only a run that resolves it."""
        rows = environment_rows("good", "g", default=True) + schema("x", "s", **{NAME_TAG: "broken"})
        resolver = EnvironmentResolver(_Runner(rows))
        self.assertEqual([e.name for e in resolver.environments()], ["broken", "good"])
        self.assertEqual(resolver.default().name, "good")
        with self.assertRaisesRegex(EnvironmentLookupError, "'broken' cannot be used"):
            resolver.get("broken")


class BindingTest(unittest.TestCase):
    """BIND-PUBLISHED-VIEW: a run reads each role's own schema or table."""

    def test_data_in_one_schema_binds_by_rule(self):
        resolver = EnvironmentResolver(_Runner([]))
        env = named(catalog_environment(), "clinic")
        self.assertEqual(resolver.data(env).rule(), "clinic_cat.fhir")
        self.assertEqual(resolver.terminology(env).rule(), TableRelation(name="clinic_cat.content.valueset"))
        self.assertEqual(resolver.results(env).base.schema, ("clinic_cat", "kept"))

    def test_data_spread_over_schemas_binds_each_type_to_its_table(self):
        """BIND-CALL-SITE: per site, by table name; a type the environment lacks fails naming it."""
        rows = (catalog_environment() + schema("other_cat", "extra", **{NAME_TAG: "clinic", ROLE_TAG: DATA})
                + [listed("other_cat", "extra", "observation")])
        env = named(rows, "clinic")
        data = EnvironmentResolver(_Runner([])).data(env)
        self.assertIsInstance(data, EnvironmentDataResolver)
        self.assertIsNone(data.rule())
        self.assertEqual(data.retrieve(site("Observation")), TableRelation(name="other_cat.extra.observation"))
        self.assertEqual(data.retrieve(site("Patient")), TableRelation(name="clinic_cat.fhir.patient"))
        with self.assertRaisesRegex(LookupError, "has no data table encounter"):
            data.retrieve(site("Encounter"))

    def test_knowledge_tables_are_read_where_they_sit(self):
        """KNOWLEDGE-LAKE-DIRECT: library and measure may sit in different schemas; the identity is library's."""
        rows = [r for r in catalog_environment()
                if not (r["schema_name"] == "content" and r["table_name"] == "measure")]
        rows += schema("clinic_cat", "measures", **{ROLE_TAG: KNOWLEDGE}) + [listed("clinic_cat", "measures",
                                                                                   "measure")]
        resolver = EnvironmentResolver(_Runner([]))
        source = resolver.knowledge_source(named(rows, "clinic"))
        self.assertEqual(source.table("library"), "`clinic_cat`.`content`.`library`")
        self.assertEqual(source.table("measure"), "`clinic_cat`.`measures`.`measure`")
        self.assertEqual(resolver.content(named(rows, "clinic")).identity(), "clinic_cat.content")


class DefaultEnvironmentIdentityTest(unittest.TestCase):
    """RUN-CLIENT-RESULT-IDENTITY, DEPLOY-DEFAULT-ENVIRONMENT: the default environment, now tagged on its schemas, binds
    the same relations under the same identities as it did when its catalog carried the tags, so its kept results
    stay reusable."""

    def test_the_identities_and_result_schemas_are_unchanged(self):
        env = standard_environment("synthetic-population-nested", "cql_main", default=True)
        resolver = EnvironmentResolver(_Runner([]))
        # What the catalog-tagged layout bound: <catalog>.data by rule, <catalog>.knowledge.valueset, and the
        # knowledge read by name or from store:<catalog>.knowledge.
        self.assertEqual(resolver.data(env).rule(), "cql_main.data")
        self.assertEqual(resolver.data(env).identity(), "cql_main.data")
        self.assertEqual(resolver.terminology(env).rule(), TableRelation(name="cql_main.knowledge.valueset"))
        self.assertEqual(resolver.terminology(env).identity(), "cql_main.knowledge")
        self.assertEqual(resolver.content(env).identity(), "cql_main.knowledge")
        self.assertEqual(official_identities(resolver, env),
                         {"data": frozenset({"cql_main.data"}), "terminology": frozenset({"cql_main.knowledge"}),
                          "knowledge": frozenset({"cql_main.knowledge", "store:cql_main.knowledge"})})
        self.assertEqual((env.draft, env.official), (("cql_main", "draft_results"), ("cql_main", "results")))
        self.assertEqual(env.change_log, ("cql_main", "data", "change_log"))

    def test_a_prefixed_sandbox_environment_reads_its_own_schemas(self):
        """DEPLOY-SANDBOX: a sandbox's schemas carry its name as a prefix."""
        env = standard_environment("dan-synthetic-population-nested", "shared_cat", prefix="dan_")
        resolver = EnvironmentResolver(_Runner([]))
        self.assertEqual(resolver.data(env).rule(), "shared_cat.dan_data")
        self.assertEqual(env.draft, ("shared_cat", "dan_draft_results"))


if __name__ == "__main__":
    unittest.main()
