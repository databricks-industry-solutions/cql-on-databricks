"""DEPLOY-DEFAULT-ENVIRONMENT, DATA-SYNTH-LARGE, DATA-ENVIRONMENT-LAYOUT, RUN-CLIENT-DRAFT-RESULTS — filling the default
environment, whose schemas the bundle makes, and building one outside the bundle. No Spark: the statements are
recorded, and the one environment query is answered from synthetic catalog tags."""
from __future__ import annotations

import pytest

from shipped_sources import environment

TAGS = [{"catalog": "other_cat", "tag": "cql_databricks_environment", "value": "other", "comment": None},
        {"catalog": "other_cat", "tag": "cql_databricks_environment_version", "value": "3", "comment": None}]


def _build(tags, *, default=True, maintenance="maint-sp"):
    statements, order = [], []

    def run(sql, params=None):
        assert "catalog_tags" in sql
        return tags

    def load():
        order.append(len(statements))
        return {"Patient": 3}

    counts = environment.build(statements.append, run, catalog="env_cat", name="example", description="It's synthetic",
                               default=default, load=load, users="app users", maintenance=maintenance,
                               content_readers=["visualizer-sp"])
    return statements, order[0], counts


def test_schemas_come_first_then_the_content_then_tags_and_grants():
    statements, loaded_at, counts = _build(TAGS)
    assert counts == {"Patient": 3}
    schemas = [s for s in statements if s.startswith("CREATE SCHEMA IF NOT EXISTS")]
    # DATA-ENVIRONMENT-LAYOUT: no store schema, and no view: the content is the tables the load writes.
    assert [s.split("`")[3] for s in schemas] == ["data", "knowledge", "results", "draft_results"]
    assert loaded_at == len(schemas)
    assert not any("VIEW" in s for s in statements)
    assert statements[loaded_at] == (
        "ALTER CATALOG `env_cat` SET TAGS ('cql_databricks_environment' = 'example', "
        "'cql_databricks_environment_version' = '3', 'cql_databricks_environment_default' = 'true')")
    assert statements[loaded_at + 1] == "COMMENT ON CATALOG `env_cat` IS 'It\\'s synthetic'"


def test_the_catalog_is_the_default_only_if_no_other_visible_catalog_is():
    tagged_default = TAGS + [{"catalog": "other_cat", "tag": "cql_databricks_environment_default", "value": "true",
                              "comment": None}]
    statements, _, _ = _build(tagged_default)
    [tags] = [s for s in statements if s.startswith("ALTER CATALOG")]
    assert "cql_databricks_environment_default" not in tags
    statements, _, _ = _build(tagged_default, default=False)
    assert all("cql_databricks_environment_default" not in s for s in statements)


def test_users_read_published_schemas_and_create_only_their_own_draft_tables():
    statements, _, _ = _build(TAGS)
    users = [s for s in statements if s.endswith("TO `app users`")]
    assert users == ["GRANT USE CATALOG ON CATALOG `env_cat` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`data` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`knowledge` TO `app users`",
                     "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`results` TO `app users`",
                     "GRANT USE SCHEMA, CREATE TABLE ON SCHEMA `env_cat`.`draft_results` TO `app users`"]
    assert not any("_store" in s or "SELECT ON SCHEMA `env_cat`.`draft_results`" in s or "MODIFY" in s
                   for s in users)


def test_maintenance_manages_draft_results_and_the_visualizer_reads_only_content():
    statements, _, _ = _build(TAGS)
    assert "GRANT USE SCHEMA, MANAGE ON SCHEMA `env_cat`.`draft_results` TO `maint-sp`" in statements
    visualizer = [s for s in statements if s.endswith("TO `visualizer-sp`")]
    assert visualizer == ["GRANT USE CATALOG ON CATALOG `env_cat` TO `visualizer-sp`",
                        "GRANT USE SCHEMA, SELECT ON SCHEMA `env_cat`.`knowledge` TO `visualizer-sp`"]
    statements, _, _ = _build(TAGS, maintenance=None)
    assert not any("MANAGE" in s for s in statements)


def test_filling_makes_no_schema_and_no_grant():
    """DEPLOY-DEFAULT-ENVIRONMENT: the default environment's schemas and schema grants are the bundle's."""
    statements = []
    counts = environment.fill(statements.append, lambda *a: TAGS, catalog="env_cat", name="example",
                              description="d", default=True, load=lambda: {"Patient": 3})
    assert counts == {"Patient": 3}
    assert [s.split(" ", 2)[:2] for s in statements] == [["ALTER", "CATALOG"], ["COMMENT", "ON"]]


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
        environment.build(sql, lambda *a: [], catalog="c", name="n", description="d", default=True,
                          load=lambda: {}, users="u")


def test_the_change_log_is_a_table_in_data():
    """DATA-CHANGE-LOG-PERIODS: a whole-population reload logs one row with an empty map."""
    assert environment.change_log_statement("c").startswith("CREATE TABLE IF NOT EXISTS `c`.`data`.`change_log` ")
    assert environment.change_log_all_statement("c") == (
        "INSERT INTO `c`.`data`.`change_log` VALUES (map(), current_timestamp())")
