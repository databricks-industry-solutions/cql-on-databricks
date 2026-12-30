"""CLIENT-ENVIRONMENT-CACHE, CLIENT-DISCOVERY-PARALLEL — an App keeps each caller's environments for its process, and
discovery runs the governance check beside the environment query."""
from __future__ import annotations

import threading
import unittest
import warnings
from unittest import mock

from cql_databricks.resolvers import in_flight
from cql_databricks.resolvers import environment
from cql_databricks.resolvers.environment import (TAGS, EnvironmentCache, EnvironmentLookupError,
                                                   EnvironmentResolver, UngovernedEnvironmentWarning,
                                                   discover_environments)
from cql_databricks.resolvers.environment_rows import environment_rows

GOVERNED = [{"tag_key": tag} for tag in TAGS]


def _tags(*environments: tuple[str, str, bool]) -> list[dict]:
    """The discovery rows of each environment, tagged on its catalog's schemas as the deploy tags them."""
    return [row for name, catalog, default in environments
            for row in environment_rows(name, catalog, default=default)]


class _Catalogs:
    """The catalogs one caller can see, changeable between reads; counts the environment queries."""

    def __init__(self, *environments: tuple[str, str, bool]) -> None:
        self.rows = _tags(*environments)
        self.reads = 0

    def __call__(self, sql, params=None):
        if "governed_tags" in sql:
            return GOVERNED
        self.reads += 1
        return self.rows


class _Clock:
    def __init__(self) -> None:
        self.now = 0.0

    def __call__(self) -> float:
        return self.now


class _Checked(unittest.TestCase):
    """Each test starts with the process's governance check done, unless it says otherwise."""

    def setUp(self) -> None:
        self._before = environment._governance_checked
        environment._governance_checked = True

    def tearDown(self) -> None:
        environment._governance_checked = self._before


class EnvironmentCacheTest(_Checked):
    def test_a_callers_list_is_found_once_for_many_calls(self):
        """CLIENT-ENVIRONMENT-CACHE — each call builds a new resolver, as an App's tool calls do; one query in all."""
        cache, run = EnvironmentCache(), _Catalogs(("example", "example_cat", True))
        for _ in range(3):
            self.assertEqual(cache.resolver("a@example.com", run).default().catalogs(), ("example_cat",))
        self.assertEqual(run.reads, 1)

    def test_callers_never_share_a_list(self):
        """CLIENT-ENVIRONMENT-CACHE — Unity Catalog shows each caller their own objects."""
        cache = EnvironmentCache()
        a, b = _Catalogs(("team", "a_cat", True)), _Catalogs(("team", "b_cat", True))
        self.assertEqual(cache.resolver("a", a).get("team").catalogs(), ("a_cat",))
        self.assertEqual(cache.resolver("b", b).get("team").catalogs(), ("b_cat",))
        self.assertEqual(cache.resolver("a", a).get("team").catalogs(), ("a_cat",))
        self.assertEqual((a.reads, b.reads), (1, 1))

    def test_a_list_older_than_its_max_age_is_found_again(self):
        """CLIENT-ENVIRONMENT-CACHE — an object retagged while the old one still exists is seen after max_age."""
        clock = _Clock()
        cache, run = EnvironmentCache(max_age=300, clock=clock), _Catalogs(("example", "old_cat", True))
        self.assertEqual(cache.resolver("a", run).default().catalogs(), ("old_cat",))
        run.rows = _tags(("example", "new_cat", True))
        clock.now = 299
        self.assertEqual(cache.resolver("a", run).default().catalogs(), ("old_cat",))
        clock.now = 300
        self.assertEqual(cache.resolver("a", run).default().catalogs(), ("new_cat",))
        self.assertEqual(run.reads, 2)

    def test_a_name_not_held_is_looked_up_again_once_before_it_fails(self):
        """CLIENT-ENVIRONMENT-CACHE — an environment tagged after the list was held is found; a missing one still fails,
        naming what the caller can see."""
        cache, run = EnvironmentCache(), _Catalogs(("example", "example_cat", True))
        cache.resolver("a", run).environments()
        run.rows = _tags(("example", "example_cat", True), ("fresh", "fresh_cat", False))
        self.assertEqual(cache.resolver("a", run).get("fresh").catalogs(), ("fresh_cat",))
        self.assertEqual(run.reads, 2)
        with self.assertRaisesRegex(EnvironmentLookupError, "no environment named 'gone'.*example, fresh"):
            cache.resolver("a", run).get("gone")
        self.assertEqual(run.reads, 3)

    def test_a_default_missing_from_a_held_list_is_looked_up_again(self):
        """CLIENT-ENVIRONMENT-CACHE — the default tag was set after the list was held; two defaults still fail."""
        cache, run = EnvironmentCache(), _Catalogs(("one", "one_cat", False), ("two", "two_cat", False))
        cache.resolver("a", run).environments()
        run.rows = _tags(("one", "one_cat", False), ("two", "two_cat", True))
        self.assertEqual(cache.resolver("a", run).default().catalogs(), ("two_cat",))
        self.assertEqual(run.reads, 2)
        run.rows = _tags(("one", "one_cat", True), ("two", "two_cat", True))
        cache.drop("a")
        with self.assertRaisesRegex(EnvironmentLookupError, "2 environments are tagged"):
            cache.resolver("a", run).default()

    def test_a_resolver_with_no_cache_never_looks_again(self):
        """CLIENT-ENVIRONMENT-RESOLVER — a notebook's resolver reads once, and a missing name fails at once."""
        run = _Catalogs(("example", "example_cat", True))
        with self.assertRaises(EnvironmentLookupError):
            EnvironmentResolver(run).get("gone")
        self.assertEqual(run.reads, 1)

    def test_calls_that_arrive_while_a_list_is_found_share_that_lookup(self):
        """CLIENT-ENVIRONMENT-CACHE — a page's reads arrive together on a cold cache; one query serves all three."""
        cache, catalogs = EnvironmentCache(), _Catalogs(("example", "example_cat", True))
        started, release = threading.Event(), threading.Event()
        #: Each later call that is waiting, on the first's lookup or, without one to share, on a lookup of its own.
        arrived = threading.Semaphore(0)

        def slow(sql, params=None):
            if "governed_tags" not in sql:
                if started.is_set():
                    arrived.release()
                started.set()
                release.wait(5)
            return catalogs(sql, params)

        class _Shared(in_flight.Future):
            def result(self, timeout=None):
                arrived.release()
                return super().result(timeout)

        found: list = []
        first = threading.Thread(target=lambda: found.append(cache.resolver("a", slow).default().name))
        with mock.patch.object(in_flight, "Future", _Shared):
            first.start()
            self.assertTrue(started.wait(5))
            waiting = [threading.Thread(target=lambda: found.append(cache.resolver("a", slow).default().name))
                       for _ in range(2)]
            for thread in waiting:
                thread.start()
            for _ in waiting:
                self.assertTrue(arrived.acquire(timeout=5))
        release.set()
        for thread in (first, *waiting):
            thread.join(5)
        self.assertEqual(found, ["example"] * 3)
        self.assertEqual(catalogs.reads, 1)

    def test_calls_waiting_on_a_lookup_that_fails_get_its_error(self):
        """CLIENT-ENVIRONMENT-CACHE — a failed lookup is no list: every waiting call fails with it, and the next call
        looks again."""
        cache, catalogs = EnvironmentCache(), _Catalogs(("example", "example_cat", True))
        started, release = threading.Event(), threading.Event()
        arrived = threading.Semaphore(0)
        lookups: list = []

        def refused(sql, params=None):
            if "governed_tags" in sql:
                return GOVERNED
            lookups.append(sql)
            if started.is_set():
                arrived.release()
            started.set()
            release.wait(5)
            raise PermissionError("warehouse refused")

        class _Shared(in_flight.Future):
            def result(self, timeout=None):
                arrived.release()
                return super().result(timeout)

        errors: list = []

        def call() -> None:
            try:
                cache.resolver("a", refused).environments()
            except PermissionError as error:
                errors.append(str(error))

        first, second = threading.Thread(target=call), threading.Thread(target=call)
        with mock.patch.object(in_flight, "Future", _Shared):
            first.start()
            self.assertTrue(started.wait(5))
            second.start()
            self.assertTrue(arrived.acquire(timeout=5))
        release.set()
        first.join(5)
        second.join(5)
        self.assertEqual(errors, ["warehouse refused"] * 2)
        self.assertEqual(len(lookups), 1)
        self.assertEqual(cache.resolver("a", catalogs).default().name, "example")

    def test_the_generation_moves_when_a_list_changes_or_is_dropped_only(self):
        """CLIENT-ENVIRONMENT-CACHE — a cache stamp keyed on it is not busted by an expiry that found the same list."""
        clock = _Clock()
        cache, run = EnvironmentCache(max_age=10, clock=clock), _Catalogs(("example", "example_cat", True))
        cache.environments("a", run)
        first = cache.generation
        clock.now = 20
        cache.environments("a", run)
        self.assertEqual(cache.generation, first)
        run.rows = _tags(("example", "other_cat", True))
        clock.now = 40
        cache.environments("a", run)
        self.assertGreater(cache.generation, first)
        changed = cache.generation
        cache.drop("a")
        self.assertGreater(cache.generation, changed)


class ParallelDiscoveryTest(unittest.TestCase):
    def setUp(self) -> None:
        self._before = environment._governance_checked
        environment._governance_checked = False

    def tearDown(self) -> None:
        environment._governance_checked = self._before

    def test_the_governance_check_runs_beside_the_environment_query(self):
        """CLIENT-DISCOVERY-PARALLEL — each query waits for the other to start; run one after the other, neither
        would, and the barrier breaks."""
        both = threading.Barrier(2, timeout=5)
        threads = set()

        def run(sql, params=None):
            threads.add(threading.get_ident())
            both.wait()
            return GOVERNED if "governed_tags" in sql else _tags(("example", "example_cat", True))

        found = discover_environments(run)
        self.assertEqual([e.name for e in found.environments], ["example"])
        self.assertIsNone(found.note)
        self.assertEqual(len(threads), 2)

    def test_the_governance_warning_is_given_on_the_thread_that_takes_the_list(self):
        """CLIENT-DISCOVERY-PARALLEL — a discovery run on another thread warns only when its list is taken."""
        def run(sql, params=None):
            return [] if "governed_tags" in sql else _tags(("example", "example_cat", True))

        with warnings.catch_warnings():
            warnings.simplefilter("error")
            found = discover_environments(run)
        with self.assertWarnsRegex(UngovernedEnvironmentWarning, "are not governed"):
            self.assertEqual([e.name for e in found.emit()], ["example"])

    def test_the_check_runs_once_per_process(self):
        """CLIENT-ENVIRONMENT — a second discovery reads only the environments."""
        calls = []

        def run(sql, params=None):
            calls.append(sql)
            return GOVERNED if "governed_tags" in sql else _tags(("example", "example_cat", True))

        discover_environments(run)
        discover_environments(run)
        self.assertEqual(sum("governed_tags" in sql for sql in calls), 1)
        self.assertEqual(sum("catalog_tags" in sql for sql in calls), 2)


if __name__ == "__main__":
    unittest.main()
