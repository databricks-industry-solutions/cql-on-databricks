"""DEPLOY-DEFAULT-ENVIRONMENT, DATA-ENVIRONMENT-LAYOUT, RUN-CLIENT-DRAFT-RESULTS, DEPLOY-SANDBOX —
filling the default environment, whose schemas the bundle makes, and building one outside the bundle. No Spark: the
statements are recorded, and the tag queries are answered from synthetic rows."""
from __future__ import annotations

import pytest

from cql_databricks.resolvers.environment_rows import SCHEMAS as CLIENT_SCHEMAS, environment_rows
from shipped_sources import environment
from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT

OLD_CATALOG = [{"tag_name": "cql_databricks_environment", "tag_value": "example"},
               {"tag_name": "cql_databricks_environment_version", "tag_value": "3"},
               {"tag_name": "cql_databricks_environment_default", "tag_value": "true"}]


def runner(visible=(), catalog=()):
    """``visible`` answers the discovery statement, ``catalog`` the catalog's own tags."""
    def run(sql, params=None):
        if "WHERE catalog_name = :catalog" in sql:
            return list(catalog)
        if "governed_tags" in sql:
            return []
        assert "schema_tags" in sql
        return list(visible)
    return run


def _build(visible=(), *, default=True, maintenance="maint-sp", catalog=()):
    statements, order = [], []

    def load():
        order.append(len(statements))
        return {"Patient": 3}

    counts = environment.build(statements.append, runner(visible, catalog), catalog="env_cat", name="example",
                               default=default, load=load, users="app users", maintenance=maintenance,
                               prefix="landed_")
    return statements, order[0], counts


def test_the_schema_names_are_the_clients():
    """DATA-ENVIRONMENT-LAYOUT: the deploy's names by role match the rows the client's tests describe."""
    assert environment.SCHEMA_NAMES == CLIENT_SCHEMAS
    assert list(environment.SCHEMAS) == list(CLIENT_SCHEMAS.values())


def test_schemas_come_first_then_the_content_then_tags_and_grants():
    """DATA-ENVIRONMENT-LAYOUT: its own schemas, under the prefix its caller names, in the catalog its caller names."""
    statements, loaded_at, counts = _build()
    assert counts == {"Patient": 3}
    schemas = [s for s in statements if s.startswith("CREATE SCHEMA IF NOT EXISTS")]
    assert [s.split("`")[3] for s in schemas] == ["landed_data", "landed_knowledge", "landed_results",
                                                   "landed_draft_results"]
    assert loaded_at == len(schemas)
    assert not any("VIEW" in s or "COMMENT ON CATALOG" in s for s in statements)
    assert statements[loaded_at:loaded_at + 4] == [
        "ALTER SCHEMA `env_cat`.`landed_data` SET TAGS ('cql_databricks_environment' = 'example', "
        "'cql_databricks_role' = 'data', 'cql_databricks_environment_default' = 'true')",
        "ALTER SCHEMA `env_cat`.`landed_knowledge` SET TAGS ('cql_databricks_environment' = 'example', "
        "'cql_databricks_role' = 'knowledge', 'cql_databricks_environment_default' = 'true')",
        "ALTER SCHEMA `env_cat`.`landed_results` SET TAGS ('cql_databricks_environment' = 'example', "
        "'cql_databricks_role' = 'official', 'cql_databricks_environment_default' = 'true')",
        "ALTER SCHEMA `env_cat`.`landed_draft_results` SET TAGS ('cql_databricks_environment' = 'example', "
        "'cql_databricks_role' = 'draft', 'cql_databricks_environment_default' = 'true')"]


def test_the_schemas_are_tagged_before_the_old_catalog_tags_go():
    """DEPLOY-DEFAULT-ENVIRONMENT: a catalog an earlier release tagged keeps the name until every schema carries it,
    so the environment is found throughout."""
    statements = []
    environment.fill(statements.append, runner(catalog=OLD_CATALOG), catalog="env_cat", name="example",
                     default=True, load=lambda: {})
    assert [s.split(" ", 2)[:2] for s in statements] == [["ALTER", "SCHEMA"]] * 4 + [["ALTER", "CATALOG"]]
    assert statements[-1] == ("ALTER CATALOG `env_cat` UNSET TAGS ('cql_databricks_environment', "
                              "'cql_databricks_environment_version', 'cql_databricks_environment_default')")
    statements = []
    environment.fill(statements.append, runner(), catalog="env_cat", name="example", default=True, load=lambda: {})
    assert not any("CATALOG" in s for s in statements)


def test_the_default_tag_is_set_only_if_no_other_environment_is_the_default():
    """CLIENT-ENVIRONMENT-RESOLVER: another default, by name, keeps this one from being tagged; this one's own tags
    and the old catalog tags of this catalog do not."""
    others = environment_rows("other", "other_cat", default=True)
    statements, _, _ = _build(others)
    assert all("cql_databricks_environment_default" not in s for s in statements)
    statements, _, _ = _build(environment_rows("example", "env_cat", default=True, prefix="landed_"))
    assert all("cql_databricks_environment_default" in s for s in statements if s.startswith("ALTER SCHEMA"))
    old = [{"level": "catalog", "catalog_name": "env_cat", "schema_name": None, "table_name": None,
            "tag_name": r["tag_name"], "tag_value": r["tag_value"]} for r in OLD_CATALOG]
    renamed = [dict(r, tag_value=EARLIER_DEFAULT_ENVIRONMENT) if r["tag_name"] == "cql_databricks_environment"
               else r for r in OLD_CATALOG]
    statements = []
    environment.fill(statements.append, runner(old, renamed), catalog="env_cat", name="example", default=True,
                     load=lambda: {})
    assert all("cql_databricks_environment_default" in s for s in statements if s.startswith("ALTER SCHEMA"))
    statements, _, _ = _build(others, default=False)
    assert all("cql_databricks_environment_default" not in s for s in statements)


def test_the_name_an_earlier_release_gave_the_same_schemas_is_no_other_default():
    """DEPLOY-DEFAULT-ENVIRONMENT, CLIENT-ENVIRONMENT-RESOLVER — a redeploy over a release that tagged these schemas
    the default under its earlier name tags them the default again, under the new name; any other default still
    keeps it from being tagged."""
    earlier = environment_rows("synthetic-population-small", "env_cat", default=True)
    statements = []
    environment.fill(statements.append, runner(earlier), catalog="env_cat", name="synthetic-population", default=True,
                     load=lambda: {}, earlier_name="synthetic-population-small")
    assert all("cql_databricks_environment_default" in s for s in statements if s.startswith("ALTER SCHEMA"))
    statements = []
    environment.fill(statements.append, runner(earlier + environment_rows("other", "other_cat", default=True)),
                     catalog="env_cat", name="synthetic-population", default=True, load=lambda: {},
                     earlier_name="synthetic-population-small")
    assert all("cql_databricks_environment_default" not in s for s in statements)


def test_a_catalog_named_for_another_environment_is_refused():
    """CLIENT-ENVIRONMENT: an object belongs to at most one environment."""
    with pytest.raises(RuntimeError, match="tagged cql_databricks_environment = 'other'"):
        environment.fill(lambda s: None, runner(catalog=[{"tag_name": "cql_databricks_environment",
                                                          "tag_value": "other"}]),
                         catalog="env_cat", name="example", default=True, load=lambda: {})


def test_users_read_published_schemas_and_create_only_their_own_draft_tables():
    statements, _, _ = _build()
    users = [s for s in statements if s.endswith("TO `app users`")]
    assert users == ["GRANT USE CATALOG ON CATALOG `env_cat` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`landed_data` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`landed_knowledge` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`landed_results` TO `app users`",
                     "GRANT USE SCHEMA, CREATE TABLE ON SCHEMA `env_cat`.`landed_draft_results` TO `app users`"]
    assert not any("SELECT ON SCHEMA `env_cat`.`landed_draft_results`" in s or "MODIFY" in s for s in users)


def test_maintenance_manages_the_draft_schema_and_no_app_is_granted():
    """RUN-CLIENT-MAINTENANCE, KNOWLEDGE-LAKE-DIRECT: the Apps read knowledge as the user."""
    statements, _, _ = _build()
    assert "GRANT USE SCHEMA, MANAGE ON SCHEMA `env_cat`.`landed_draft_results` TO `maint-sp`" in statements
    assert {s.rsplit(" TO ", 1)[1] for s in statements if s.startswith("GRANT")} == {"`app users`", "`maint-sp`"}
    statements, _, _ = _build(maintenance=None)
    assert not any("MANAGE" in s for s in statements)


def test_filling_makes_no_schema_and_no_grant():
    """DEPLOY-DEFAULT-ENVIRONMENT: the default environment's schemas and schema grants are the bundle's."""
    statements = []
    counts = environment.fill(statements.append, runner(), catalog="env_cat", name="example", default=True,
                              load=lambda: {"Patient": 3})
    assert counts == {"Patient": 3}
    assert all(s.startswith("ALTER SCHEMA") for s in statements)
    assert [s.split("`")[3] for s in statements] == ["data", "knowledge", "results", "draft_results"]


def test_a_sandbox_fills_its_prefixed_schemas():
    """DEPLOY-SANDBOX: every schema after the sandbox's prefix."""
    statements = []
    environment.fill(statements.append, runner(), catalog="shared_cat", name="dan-synthetic-population",
                     default=True, load=lambda: {}, prefix="dan_")
    assert [s.split("`")[3] for s in statements] == ["dan_data", "dan_knowledge", "dan_results", "dan_draft_results"]
    assert environment.maintenance_grant("c", "me", "dan_") == (
        "GRANT USE SCHEMA, MANAGE ON SCHEMA `c`.`dan_draft_results` TO `me`")
    assert environment.data_table("c", "Patient", "dan_") == "`c`.`dan_data`.`patient`"


def test_the_grants_a_bundle_cannot_make():
    """USE CATALOG on a catalog the bundle does not hold, and the maintenance principal's MANAGE."""
    assert environment.catalog_grant("env_cat", "app users") == "GRANT USE CATALOG ON CATALOG `env_cat` TO `app users`"
    assert environment.maintenance_grant("env_cat", "maint-sp") == (
        "GRANT USE SCHEMA, MANAGE ON SCHEMA `env_cat`.`draft_results` TO `maint-sp`")


def test_a_failing_statement_fails_the_build():
    def sql(statement):
        if "draft_results" in statement:
            raise RuntimeError("PERMISSION_DENIED")

    with pytest.raises(RuntimeError, match="PERMISSION_DENIED"):
        environment.build(sql, runner(), catalog="c", name="n", default=True, load=lambda: {}, users="u",
                          prefix="landed_")


def test_the_change_log_is_a_table_in_data():
    """DATA-CHANGE-LOG-PERIODS: a whole-population reload logs one row with an empty map."""
    assert environment.change_log_statement("c").startswith("CREATE TABLE IF NOT EXISTS `c`.`data`.`change_log` ")
    assert environment.change_log_all_statement("c") == (
        "INSERT INTO `c`.`data`.`change_log` VALUES (map(), current_timestamp())")
