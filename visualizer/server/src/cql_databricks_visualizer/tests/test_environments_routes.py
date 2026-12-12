"""DOC-ENVIRONMENT-PICKER, CLIENT-ENVIRONMENT-RESOLVER, SEC-OBO — the environments the Visualizer's picker offers.

The list is read as the signed-in user and cached per user; a reload drops only the caller's entry. Content is read
as the signed-in user and held per user and environment (`KNOWLEDGE-LAKE-DIRECT`).
"""
from __future__ import annotations

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks.resolvers.environment import TAGS as ENVIRONMENT_KEYS, EnvironmentCache
from cql_databricks.resolvers.environment_rows import environment_rows, tag
from cql_databricks_common.environments import process_environments, user_environments
from cql_databricks_visualizer.data_bindings import EnvironmentContents
from cql_databricks_visualizer.routes import environments as routes


def _tags(user: str) -> list[dict]:
    """The tags ``user`` can see: the shared example environment and their own team's."""
    return environment_rows("example", "example_cat", default=True) + environment_rows(f"team_{user}", f"{user}_cat")


class _Users:
    """Who is signed in, and how many lookups each user's reads cost."""

    def __init__(self) -> None:
        self.current = "a@example.com"
        self.loads: list[str] = []
        self.opened = 0

    def runner(self):
        """The signed-in user's SQL runner; opening one is counted, so a held list is seen to open none."""
        self.opened += 1
        user = self.current

        def run(sql, params=None):
            if "catalog_tags" in sql:
                self.loads.append(user)
                return _tags(user.split("@")[0])
            return [{"tag_key": key} for key in ENVIRONMENT_KEYS]
        return run


def _client(cache: EnvironmentCache, users: _Users, caller=None) -> TestClient:
    app = FastAPI()
    app.include_router(routes.router(environments=cache, caller=caller or (lambda: users.current),
                                     runner=users.runner))
    return TestClient(app)


def test_each_user_sees_their_own_environments_cached_until_their_reload():
    """CLIENT-ENVIRONMENT-CACHE — the picker reads the process's cache, per user; a held list opens no session."""
    users = _Users()
    cache = EnvironmentCache()
    client = _client(cache, users)
    listed = client.get("/api/environments").json()
    assert listed == [{"name": "example", "default": True, "catalogs": ["example_cat"]},
                      {"name": "team_a", "default": False, "catalogs": ["a_cat"]}]
    opened = users.opened
    client.get("/api/environments")
    assert users.opened == opened
    users.current = "b@example.com"
    assert [e["name"] for e in client.get("/api/environments").json()] == ["example", "team_b"]
    assert users.loads == ["a@example.com", "b@example.com"]
    generation = cache.generation
    assert client.post("/api/environments/reload").json() == {"ok": True}
    assert cache.generation > generation
    client.get("/api/environments")
    assert users.loads == ["a@example.com", "b@example.com", "b@example.com"]


def test_the_picker_and_a_run_share_one_list():
    """CLIENT-ENVIRONMENT-CACHE — a run resolving through the process's cache finds what the picker already found."""
    users = _Users()
    cache = process_environments()
    # Nothing is forwarded in a test, so the run's key is the local one, "" (SEC-LOCAL-IDENTITY); so is the picker's.
    _client(cache, users, caller=lambda: "").get("/api/environments")
    assert user_environments(users.runner()).get("team_a").catalogs() == ("a_cat",)
    assert users.loads == ["a@example.com"]


def test_an_environment_that_breaks_a_rule_is_listed_with_its_problems():
    """DOC-ENVIRONMENT-PICKER, CLIENT-ENVIRONMENT — the picker shows it, and says why a run in it would fail."""
    users = _Users()
    users.runner = lambda: (lambda sql, params=None: [{"tag_key": k} for k in ENVIRONMENT_KEYS]
                            if "governed_tags" in sql else [tag("schema", "broken_cat", "s", None, ENVIRONMENT_KEYS[0], "broken")])
    listed = _client(EnvironmentCache(), users).get("/api/environments").json()
    assert listed[0]["name"] == "broken" and "no data table" in "; ".join(listed[0]["problems"])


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
