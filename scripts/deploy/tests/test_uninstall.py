"""DEPLOY-UNINSTALL, DEPLOY-SANDBOX — an uninstall says what it removes, changes nothing without --yes, and removes it in
order."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest

from shipped_sources.sources import EARLIER_DEFAULT_ENVIRONMENT

_ROOT = Path(__file__).resolve().parents[3]
_spec = importlib.util.spec_from_file_location("uninstall", _ROOT / "scripts/deploy/uninstall.py")
uninstall = importlib.util.module_from_spec(_spec)
sys.modules["uninstall"] = uninstall  # dataclasses look their module up by name
_spec.loader.exec_module(uninstall)

ME = "dev@example.com"
OLD_TAGS = [{"tag_name": "cql_databricks_environment", "tag_value": EARLIER_DEFAULT_ENVIRONMENT},
            {"tag_name": "cql_databricks_environment_version", "tag_value": "3"}]


class _Sql:
    """Records each statement; answers the catalog's own tags with ``tags``."""

    def __init__(self, tags=()):
        self.tags, self.statements = list(tags), []

    def __call__(self, statement, params=None):
        if "information_schema.catalog_tags" in statement:
            return self.tags
        self.statements.append(statement)
        return []


SCHEMA = "prod.agent"
APP = "mcp-cql-databricks"
APP_URL = "https://mcp-cql-databricks-1111.example.com"
OURS = "mcp_cql_databricks_9999"      # the name an earlier deploy gave it; the MCP Service is bound to it
OTHER = "mcp_cql_databricks_2222"     # another workspace's agent, in the same metastore


class _Agent:
    """A shared deploy's agent objects, as a workspace and an account hold them. ``connections`` maps a name to its
    host; ``skills`` and ``integrations`` are names; ``extra`` is anything else left in the schema."""

    def __init__(self, *, bound=OURS, connections=None, skills=None, integrations=None, extra=(), app=True,
                 schema=True):
        from databricks.sdk.errors import NotFound
        self.bound, self.calls = bound, []
        self.connections = dict({OURS: APP_URL, OTHER: "https://mcp-cql-databricks-2222.example.com"}
                                if connections is None else connections)
        self.skills = set(f"skills/{SCHEMA}.{uninstall.skill_id(n)}" for n in uninstall.PUBLISHED_SKILLS) \
            if skills is None else set(skills)
        self.integrations = {f"{n}_u2m": f"id-{n}" for n in self.connections} if integrations is None \
            else dict(integrations)
        self.extra, self.schema_there = list(extra), schema

        def missing(what):
            raise NotFound(what)

        def get_service(name):
            if self.bound is None:
                missing(name)
            return NS(config=NS(source_connection=NS(name=f"connections/{self.bound}")))

        def delete_service(name):
            self.calls.append(("delete-service", name))
            if self.bound is None:
                missing(name)
            self.bound = None

        def delete_skill(name):
            self.calls.append(("delete-skill", name))
            if name not in self.skills:
                missing(name)
            self.skills.discard(name)

        def get_connection(name):
            if name not in self.connections:
                missing(name)
            return NS(options={"host": self.connections[name]})

        def delete_connection(name):
            self.calls.append(("delete-connection", name))
            del self.connections[name]

        def get_schema(name):
            if not self.schema_there:
                missing(name)

        def delete_schema(name):
            self.calls.append(("delete-schema", name))
            self.schema_there = False

        def delete_integration(integration_id):
            self.calls.append(("delete-integration", integration_id))
            self.integrations = {k: v for k, v in self.integrations.items() if v != integration_id}

        self.ai_gateway = NS(
            get_mcp_service=get_service, delete_mcp_service=delete_service, delete_skill=delete_skill,
            list_skills=lambda parent: [NS(name=n) for n in sorted(self.skills)],
            list_mcp_services=lambda parent: [] if self.bound is None else [NS(name=f"{SCHEMA}.cql_databricks")])
        self.connections_api = NS(get=get_connection, delete=delete_connection)
        self.apps = NS(get=lambda name: NS(url=APP_URL + "/") if app and name == APP else missing(name))
        self.schemas = NS(get=get_schema, delete=delete_schema)
        self.tables = NS(list=lambda catalog, schema: [NS(name=n) for n in self.extra])
        self.functions = NS(list=lambda catalog, schema: [])
        self.volumes = NS(list=lambda catalog, schema: [])
        self.account = NS(custom_app_integration=NS(
            list=lambda: [NS(name=k, integration_id=v) for k, v in self.integrations.items()],
            delete=delete_integration))


class _Workspace:
    def __init__(self, *, default_env="", gone=(), agent: _Agent | None = None):
        from databricks.sdk.errors import NotFound
        self.calls = []
        if agent is not None:
            self.ai_gateway, self.apps, self.schemas = agent.ai_gateway, agent.apps, agent.schemas
            self.tables, self.functions, self.volumes = agent.tables, agent.functions, agent.volumes
            self.connections = agent.connections_api
            self.get_workspace_id = lambda: 1111

        def _delete(path, recursive=False):
            self.calls.append(("delete", path))
            if path in gone:
                raise NotFound(path)

        def _delete_env(name):
            self.calls.append(("delete-env", name))

        self.current_user = NS(me=lambda: NS(user_name=ME))
        self.workspace = NS(delete=_delete)
        self.environments = NS(
            get_default_workspace_base_environment=lambda name: NS(cpu_workspace_base_environment=default_env),
            delete_workspace_base_environment=_delete_env)


def test_a_sandbox_plan_removes_the_deployers_own_skills_and_keeps_the_catalog():
    p = uninstall.plan(_Workspace(), audience="sandbox", catalog="mine")
    assert any(f"/Users/{ME}/.assistant/skills" in r for r in p.removes)
    assert p.keeps == ["the catalog mine itself, which the deploy did not create"]
    assert "results people kept" in uninstall.render(p)


def test_a_shared_plan_removes_the_agents_objects_before_the_bundle_and_names_what_it_leaves():
    p = uninstall.plan(_Workspace(), audience="shared", catalog="prod", skills_schema=SCHEMA, account_profile="acct")
    assert any("/Workspace/.assistant/skills" in r for r in p.removes)
    # APP-RUN-LOG: the run log's schema is a bundle resource, so the bundle's destroy removes it.
    assert "bundle resource" in p.removes[-1] and "explorer schema" in p.removes[-1]
    agent = " | ".join(p.removes[:-1])
    assert "account OAuth integration" in agent and f"MCP Service {SCHEMA}.cql_databricks" in agent
    assert "connection, when it points at this deploy's agent App" in agent and f"skills in {SCHEMA}" in agent
    assert not any(SCHEMA in k or "OAuth" in k for k in p.keeps)
    assert any("maintenance service principal" in k for k in p.keeps)
    assert any("cql_databricks_environment_version" in k for k in p.keeps)


def test_a_shared_plan_with_no_account_profile_says_the_oauth_integration_stays():
    p = uninstall.plan(_Workspace(), audience="shared", catalog="prod", skills_schema=SCHEMA)
    assert any("only with agent_account_profile" in r for r in p.removes)
    assert any("OAuth integration" in k and "an account admin removes it" in k for k in p.keeps)


def test_the_uninstall_removes_in_the_planned_order_and_the_bundle_last():
    ws, sql, destroyed = _Workspace(gone={"/Shared/cql_databricks"}), _Sql(OLD_TAGS), []
    done = uninstall.uninstall(ws, sql, lambda: destroyed.append(ws.calls[:]), audience="sandbox",
                               catalog="mine")
    assert sql.statements == ["ALTER CATALOG `mine` UNSET TAGS ('cql_databricks_environment', "
                              "'cql_databricks_environment_version', 'cql_databricks_environment_default')"]
    deleted = [c[1] for c in ws.calls if c[0] == "delete"]
    assert deleted[:-1] == [f"/Users/{ME}/.assistant/skills/{n}" for n in uninstall.PUBLISHED_SKILLS]
    assert deleted[-1] == "/Shared/cql_databricks" and "/Shared/cql_databricks: already gone" in done
    assert destroyed and ("delete-env", uninstall.BASE_ENVIRONMENT) in destroyed[0]
    assert done[-1] == "bundle resources: destroyed"


def test_it_stops_before_removing_the_workspace_default_base_environment():
    ws, destroyed = _Workspace(default_env=uninstall.BASE_ENVIRONMENT), []
    with pytest.raises(RuntimeError, match="workspace default"):
        uninstall.uninstall(ws, _Sql(), lambda: destroyed.append(1), audience="sandbox", catalog="mine")
    assert destroyed == [] and ("delete-env", uninstall.BASE_ENVIRONMENT) not in ws.calls


def test_the_entry_script_changes_nothing_without_yes():
    script = (_ROOT / "scripts/deploy/uninstall.sh").read_text()
    assert 'yes=()' in script and "--yes) yes=(--yes)" in script


def test_a_catalog_with_no_earlier_releases_tags_is_left_as_it_is():
    """DEPLOY-UNINSTALL: the schemas' tags go with the schemas; a catalog's own name tag is not the deploy's."""
    sql = _Sql([{"tag_name": "cql_databricks_environment", "tag_value": "someone-else"}])
    done = uninstall.uninstall(_Workspace(), sql, lambda: None, audience="sandbox", catalog="mine")
    assert sql.statements == [] and "environment tags on mine: none" in done


def _shared(agent, *, account=True):
    """A shared uninstall over ``agent``; returns its lines and the agent's calls made before the bundle's destroy."""
    ws, sql, before = _Workspace(agent=agent), _Sql(), []
    done = uninstall.uninstall(ws, sql, lambda: before.append(list(agent.calls)), audience="shared", catalog="prod",
                               skills_schema=SCHEMA, agent_app=APP, account=agent.account if account else None)
    return done, before, sql


def test_a_shared_uninstall_leaves_the_run_log_to_the_bundle():
    """APP-RUN-LOG: the run log's schema is a bundle resource, so nothing drops it before the bundle's destroy."""
    _, _, sql = _shared(_Agent())
    assert sql.statements == []


def test_a_shared_uninstall_drops_the_agents_objects_before_the_bundle():
    """DEPLOY-UNINSTALL: the integration, the MCP Service, the connection it is bound to, the skills and the empty
    schema all go, in that order, while the App still answers with its URL."""
    agent = _Agent()
    done, before, _ = _shared(agent)
    skills = [("delete-skill", f"skills/{SCHEMA}.{uninstall.skill_id(n)}") for n in uninstall.PUBLISHED_SKILLS]
    service = ("delete-service", f"mcp-services/{SCHEMA}.cql_databricks")
    assert before == [[("delete-integration", f"id-{OURS}"), service, ("delete-connection", OURS), *skills,
                       ("delete-schema", SCHEMA)]]
    assert f"account OAuth integration {OURS}_u2m: removed" in done and f"schema {SCHEMA}: removed" in done
    assert done[-1] == "bundle resources: destroyed"


def test_another_workspaces_connection_and_its_integration_stay():
    """DEPLOY-UNINSTALL: a connection whose host is another App serves another workspace, so it and its OAuth
    integration stay, and so does every connection the deploy is not bound to."""
    agent = _Agent(bound=OTHER)
    done, _, _ = _shared(agent)
    assert OTHER in agent.connections and f"{OTHER}_u2m" in agent.integrations
    assert OURS in agent.connections and f"{OURS}_u2m" in agent.integrations
    assert f"connection {OTHER}: kept, since it points at another App than {APP}" in done
    assert ("delete-service", f"mcp-services/{SCHEMA}.cql_databricks") in agent.calls


def test_with_no_account_profile_the_integration_stays_and_the_rest_goes():
    agent = _Agent()
    done, _, _ = _shared(agent, account=False)
    assert f"{OURS}_u2m" in agent.integrations and OURS not in agent.connections and not agent.schema_there
    assert any("no agent_account_profile is set; an account admin removes it" in line for line in done)


def test_a_second_run_finds_everything_already_gone():
    """DEPLOY-UNINSTALL: each step can run again."""
    agent = _Agent(bound=None, connections={}, skills=(), integrations={}, schema=False)
    done, _, _ = _shared(agent)
    gone = [line for line in done if "already gone" in line]
    assert f"MCP Service {SCHEMA}.cql_databricks: already gone" in gone
    assert "connection mcp_cql_databricks_1111: already gone" in gone and f"schema {SCHEMA}: already gone" in gone
    assert len([line for line in gone if line.startswith("skill ")]) == len(uninstall.PUBLISHED_SKILLS)


def test_a_schema_that_still_holds_something_else_stays():
    agent = _Agent(extra=["someone_elses_table"])
    done, _, _ = _shared(agent)
    assert agent.schema_there and f"schema {SCHEMA}: kept, since it still holds table someone_elses_table" in done


def test_a_sandbox_uninstall_touches_no_agent_object():
    """DEPLOY-SANDBOX: a sandbox makes no MCP Service, connection or UC skill, so its uninstall looks for none."""
    agent = _Agent()
    uninstall.uninstall(_Workspace(agent=agent), _Sql(), lambda: None, audience="sandbox", catalog="mine")
    assert agent.calls == []


def test_the_entry_script_passes_the_agent_app_and_the_account_profile():
    script = (_ROOT / "scripts/deploy/uninstall.sh").read_text()
    assert '--agent-app "$(app cql_databricks_agent)"' in script
    assert '--account-profile "$(var agent_account_profile)"' in script
