"""KNOWLEDGE-LAKE-DIRECT, SEC-OBO — the Explorer reads each environment's content as each signed-in user, and holds
it per user and environment."""
from __future__ import annotations

import pytest

from cql_databricks.resolvers.environment import TAGS as ENVIRONMENT_KEYS, EnvironmentCache
from cql_databricks.resolvers.environment_rows import environment_rows
from cql_databricks_explorer.specification.data_bindings import EnvironmentContents


class _Signed:
    """Who is signed in, and every statement each user's runner sent."""

    def __init__(self) -> None:
        self.current = "a@example.com"
        self.sent: list[tuple[str, str]] = []

    def runner(self):
        user = self.current

        def run(sql, params=None):
            self.sent.append((user, sql))
            if "governed_tags" in sql:
                return [{"tag_key": k} for k in ENVIRONMENT_KEYS]
            return (environment_rows("example", "example_cat", default=True)
                    + environment_rows("other", "other_cat"))
        return run


def test_content_is_read_as_each_user_and_held_per_user_and_environment():
    """KNOWLEDGE-LAKE-DIRECT, SEC-OBO — each user's own runner reads their content; None is the default; a reload
    drops only the caller's."""
    signed, cache = _Signed(), EnvironmentCache()
    contents = EnvironmentContents(signed.runner, caller=lambda: signed.current,
                                   environments=lambda run: cache.resolver(signed.current, run),
                                   reload_environments=cache.drop)
    default = contents.get(None)
    assert (default.catalog, default.schema) == ("example_cat", "knowledge")
    assert contents.get("example") is default
    assert contents.get("other").catalog == "other_cat"
    signed.current = "b@example.com"
    theirs = contents.get(None)
    assert theirs is not default
    assert {user for user, _ in signed.sent} == {"a@example.com", "b@example.com"}
    before = contents.generation
    contents.reload()
    assert contents.generation != before
    signed.current = "a@example.com"
    assert contents.get(None) is default, "b's reload keeps a's content"


def _contents_with_schemata(schemata: list[dict]):
    """An ``EnvironmentContents`` whose information_schema answers ``schemata``, and the statements it was sent."""
    signed, cache = _Signed(), EnvironmentCache()
    schemata_reads: list[tuple[str, dict]] = []
    environments = signed.runner()

    def run(sql, params=None):
        if "information_schema.schemata" in sql:
            schemata_reads.append((sql, params))
            return schemata
        return environments(sql, params)
    contents = EnvironmentContents(lambda: run, caller=lambda: signed.current,
                                   environments=lambda r: cache.resolver(signed.current, r))
    return contents, schemata_reads


def test_knowledge_schema_reads_the_comment_of_the_environments_knowledge_schema():
    """DOC-OPEN-SAVE — the environment's knowledge row is described by its knowledge schema's comment, read from that
    catalog's information_schema with the schema name as a parameter."""
    contents, reads = _contents_with_schemata([{"comment": "  Example measures  "}])
    assert contents.knowledge_schema("other") == ("other_cat", "knowledge", "Example measures")
    ((sql, params),) = reads
    assert sql.startswith("SELECT comment FROM other_cat.information_schema.schemata")
    assert params == {"schema": "knowledge"}


def test_knowledge_schema_with_no_comment_has_no_description():
    """DOC-OPEN-SAVE — a schema with no comment, or a blank one, gives None, so the row shows the schema instead."""
    for comment in (None, "   "):
        contents, _ = _contents_with_schemata([{"comment": comment}])
        assert contents.knowledge_schema(None) == ("example_cat", "knowledge", None)


def test_knowledge_schema_missing_from_information_schema_fails_loud():
    """KNOWLEDGE-FAIL-LOUD — a knowledge schema the catalog does not list raises, naming it, rather than reading as
    one with no comment."""
    contents, _ = _contents_with_schemata([])
    with pytest.raises(LookupError, match="example_cat.knowledge"):
        contents.knowledge_schema(None)
