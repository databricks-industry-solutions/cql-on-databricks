"""CLIENT-ENVIRONMENT, DEPLOY-ENVIRONMENT-TAG-POLICIES, DEPLOY-SANDBOX — the client warns when the environment tags are
not governed in the caller's account, or when it cannot read whether they are. A shared deploy's Apps (``require``)
refuse while a tag is not governed."""
from __future__ import annotations

import unittest
import warnings

from cql_databricks.resolvers import environment
from cql_databricks.resolvers.environment import (DEFAULT_TAG, NAME_TAG, ROLE_TAG, EnvironmentCache,
                                                   EnvironmentLookupError, EnvironmentResolver,
                                                   UngovernedEnvironmentWarning, check_governance)
from cql_databricks.resolvers.environment_rows import environment_rows

TAGS = environment_rows("example", "env", default=True)


def runner(governed=None, refused=None):
    calls = []

    def run(sql, params=None):
        calls.append(sql)
        if "system.tags.governed_tags" in sql:
            if refused:
                raise PermissionError(refused)
            return [{"tag_key": key} for key in governed]
        return TAGS
    run.calls = calls
    return run


class GovernanceTest(unittest.TestCase):
    def setUp(self):
        self._before = (environment._governance_checked, environment._ungoverned)
        environment._governance_checked, environment._ungoverned = False, ()

    def tearDown(self):
        environment._governance_checked, environment._ungoverned = self._before

    def test_governed_tags_raise_no_warning(self):
        with warnings.catch_warnings():
            warnings.simplefilter("error")
            found = EnvironmentResolver(runner([NAME_TAG, ROLE_TAG, DEFAULT_TAG])).default()
        self.assertEqual(found.name, "example")

    def test_an_ungoverned_tag_is_named_and_the_environment_still_resolves(self):
        with self.assertWarnsRegex(UngovernedEnvironmentWarning, f"{ROLE_TAG}, {DEFAULT_TAG} are not governed"):
            self.assertEqual(EnvironmentResolver(runner([NAME_TAG])).default().name, "example")

    def test_a_refused_read_is_a_warning_not_a_failure(self):
        with self.assertWarnsRegex(UngovernedEnvironmentWarning, "could not check.*PermissionError: no access"):
            self.assertEqual(EnvironmentResolver(runner(refused="no access")).default().name, "example")

    def test_the_check_runs_once_per_process(self):
        run = runner([])
        with self.assertWarns(UngovernedEnvironmentWarning):
            EnvironmentResolver(run).environments()
        with warnings.catch_warnings():
            warnings.simplefilter("error")
            EnvironmentResolver(run).environments()
            check_governance(run)
        self.assertEqual(sum("governed_tags" in sql for sql in run.calls), 1)

    def test_a_shared_deploy_refuses_ungoverned_tags_on_every_lookup(self):
        """DEPLOY-SANDBOX: a shared deploy's Apps refuse, naming each tag, on the first lookup and every later one."""
        run, cache = runner([NAME_TAG]), EnvironmentCache(require=True)
        with self.assertWarns(UngovernedEnvironmentWarning):
            with self.assertRaisesRegex(EnvironmentLookupError, f"{ROLE_TAG}, {DEFAULT_TAG} are not governed tags"):
                cache.resolver("a@example.com", run).default()
        with self.assertRaisesRegex(EnvironmentLookupError, "this deploy is shared"):
            cache.resolver("a@example.com", run).default()
        with self.assertRaisesRegex(EnvironmentLookupError, "this deploy is shared"):
            check_governance(run, require=True)

    def test_a_shared_deploy_resolves_when_every_tag_is_governed(self):
        cache = EnvironmentCache(require=True)
        self.assertEqual(cache.resolver("a", runner([NAME_TAG, ROLE_TAG, DEFAULT_TAG])).default().name, "example")

    def test_a_shared_deploy_resolves_with_a_free_form_name_tag(self):
        """An environment's name is free-form, so the name tag is never governed: only the role and default are."""
        self.assertNotIn(NAME_TAG, environment.GOVERNED_TAGS)
        with warnings.catch_warnings():
            warnings.simplefilter("error")
            found = EnvironmentCache(require=True).resolver("a", runner([ROLE_TAG, DEFAULT_TAG])).default()
        self.assertEqual(found.name, "example")

    def test_a_shared_deploy_that_cannot_read_governance_warns_and_resolves(self):
        """DEPLOY-SANDBOX: only a tag known not to be governed refuses; a read refused stays a warning."""
        with self.assertWarnsRegex(UngovernedEnvironmentWarning, "could not check"):
            found = EnvironmentCache(require=True).resolver("a", runner(refused="no")).default()
        self.assertEqual(found.name, "example")


if __name__ == "__main__":
    unittest.main()
