"""KNOWLEDGE-LAKE-DIRECT, SEC-OBO — the Specification Explorer reads each environment's content as each signed-in user, and holds
it per user and environment."""
from __future__ import annotations

from cql_databricks.resolvers.environment import TAGS as ENVIRONMENT_KEYS, EnvironmentCache
from cql_databricks.resolvers.environment_rows import environment_rows
from cql_databricks_explorer.data_bindings import EnvironmentContents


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
