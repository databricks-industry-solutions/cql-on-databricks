"""DEPLOY-UNINSTALL — remove what the deploy made, after saying exactly what that is.

Without ``--yes`` it prints the plan and changes nothing. With ``--yes`` it removes, in order:

1. The environment tags an earlier release set on ``uc_catalog``, when it carries them, so no client finds a default
   environment that is gone. The tags on the environment's schemas go with the schemas, at the last step.
2. The skills the deploy published to a workspace folder: the deployer's own for a sandbox, the workspace skills
   folder's for a shared deploy.
3. The published example notebooks, ``/Shared/cql_databricks``.
4. The "CQL on Databricks" base environment. It stops when that is the workspace default for new serverless
   notebooks: an admin changes the default first.
5. In a shared deploy, the agent's objects in Unity Catalog and the account (`DEPLOY-AGENT-REGISTRATION`,
   `DEPLOY-AGENT-SKILLS`), whichever are there: the account OAuth integration of the agent's connection, the MCP
   Service, the connection, the UC skills, and ``agent_skills_schema`` when nothing else is left in it.
6. Every bundle resource, with ``databricks bundle destroy``: the three Apps and their service principals, the
   Job, the Volumes, and the schemas with every table in them and their tags, the run log's ``explorer`` schema and
   results people kept included.

``uc_catalog`` itself stays: the deploy did not create it. A shared deploy also made objects an uninstall leaves in
place, because they may serve other deploys; the plan names each one.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/uninstall.py --target <t> --audience <a> \\
        --catalog <uc_catalog> --warehouse <id> [--skills-schema <catalog.schema>] [--agent-app <name>] \\
        [--account-profile <account profile>] [--yes]
"""
from __future__ import annotations

import argparse
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))

from base_environment import DISPLAY_NAME, NAME as BASE_ENVIRONMENT  # noqa: E402
from publish_skills import PUBLISHED_SKILLS, WORKSPACE_SKILLS, skill_id  # noqa: E402
from register_agent_mcp import (  # noqa: E402
    SERVICE_ID, RegistrationError, bound_connection, client_name, connection_name, find_client)

#: SVC-EXAMPLE-NOTEBOOKS — the folder publish-examples.sh writes; the skills fallback lives under it too.
PUBLISHED_ROOT = "/Shared/cql_databricks"


class UninstallError(RuntimeError):
    """An uninstall step that cannot go on. Nothing after it ran, so running the uninstall again picks up there."""


@dataclass
class Plan:
    removes: list[str] = field(default_factory=list)
    keeps: list[str] = field(default_factory=list)


def skills_root(workspace, audience: str) -> str:
    """Where the deploy published the skills to a workspace folder (``DEPLOY-AGENT-SKILLS``, ``DEPLOY-SANDBOX``)."""
    if audience == "sandbox":
        return f"/Users/{workspace.current_user.me().user_name}/.assistant/skills"
    return WORKSPACE_SKILLS


def plan(workspace, *, audience: str, catalog: str, skills_schema: str = "", account_profile: str = "") -> Plan:
    """DEPLOY-UNINSTALL — what an uninstall removes and what it leaves, in the order it acts."""
    from shipped_sources.environment import OLD_CATALOG_TAGS

    root = skills_root(workspace, audience)
    schema = skills_schema or "agent_skills_schema"
    p = Plan()
    p.removes = [
        f"an earlier release's environment tags on the catalog {catalog}, if it carries them "
        f"({', '.join(OLD_CATALOG_TAGS)})",
        f"the skills {', '.join(PUBLISHED_SKILLS)} under {root}",
        f"the published notebooks and anything else under {PUBLISHED_ROOT}",
        f"the base environment {DISPLAY_NAME} ({BASE_ENVIRONMENT})",
    ]
    if audience == "shared":
        p.removes += [
            "the account OAuth integration of the agent's connection"
            + ("" if account_profile else ", only with agent_account_profile set to an account admin's profile"),
            f"the agent's MCP Service {schema}.{SERVICE_ID}",
            "the agent's Unity Catalog connection, when it points at this deploy's agent App",
            f"the Unity Catalog skills in {schema}, and the schema itself when nothing else is left in it",
        ]
    p.removes.append(
        "every bundle resource: the three Apps and their service principals, the maintenance Job, the Volumes, and "
        "the schemas with every table in them and their environment tags, including the run log's explorer "
        "schema and results people kept")
    p.keeps = [f"the catalog {catalog} itself, which the deploy did not create"]
    if audience == "shared":
        if not account_profile:
            p.keeps.append("the account OAuth integration of the agent's connection: no agent_account_profile is set, "
                           "so an account admin removes it")
        p.keeps += [
            "the maintenance service principal, and the project's admins in the workspace admins group",
            "the environment tag policies, which may govern other deploys' environments, and the policy of "
            "cql_databricks_environment_version an earlier release made",
        ]
    return p


def render(p: Plan) -> str:
    lines = ["==> uninstall removes, in this order (DEPLOY-UNINSTALL):"]
    lines += [f"    {i}. {r}" for i, r in enumerate(p.removes, 1)]
    lines += ["==> and leaves in place:"] + [f"    - {k}" for k in p.keeps]
    return "\n".join(lines)


def _delete_folder(workspace, path: str) -> str:
    from databricks.sdk.errors import NotFound
    try:
        workspace.workspace.delete(path, recursive=True)
    except NotFound:
        return f"{path}: already gone"
    return f"{path}: removed"


def _connection_owner(workspace, connection: str, app_url: str) -> str:
    """``ours`` when the connection points at this deploy's agent App, ``gone`` when there is none, else ``other``.

    A connection is a metastore securable, and a metastore spans workspaces, so a connection with the agent's name
    may serve another workspace's agent. Only its ``host`` tells them apart."""
    from databricks.sdk.errors import NotFound

    try:
        found = workspace.connections.get(connection)
    except NotFound:
        return "gone"
    host = ((found.options or {}).get("host") or "").rstrip("/")
    return "ours" if app_url and host == app_url else "other"


def _schema_left(workspace, schema: str) -> list[str] | None:
    """What is still in ``schema``: its tables, functions, volumes, skills and MCP Services. None when it is gone."""
    from databricks.sdk.errors import NotFound

    catalog, name = schema.split(".", 1)
    try:
        workspace.schemas.get(schema)
    except NotFound:
        return None
    return ([f"table {t.name}" for t in workspace.tables.list(catalog, name)]
            + [f"function {f.name}" for f in workspace.functions.list(catalog, name)]
            + [f"volume {v.name}" for v in workspace.volumes.list(catalog, name)]
            + [f"skill {s.name}" for s in workspace.ai_gateway.list_skills(parent=f"schemas/{schema}")]
            + [f"MCP Service {m.name}" for m in workspace.ai_gateway.list_mcp_services(parent=f"schemas/{schema}")])


def remove_agent(workspace, account, *, schema: str, app_name: str) -> list[str]:
    """DEPLOY-UNINSTALL, DEPLOY-AGENT-REGISTRATION, DEPLOY-AGENT-SKILLS — remove the agent's objects a shared deploy
    made, whichever are there. Returns one line per object. ``account`` is None when no account profile is set: the
    OAuth integration then stays, and the line says an account admin removes it."""
    from databricks.sdk.errors import NotFound

    if schema.count(".") != 1 or not all(schema.split(".")):
        raise UninstallError(f"agent_skills_schema must be catalog.schema; got {schema!r}")
    # Read first: the MCP Service names the connection users signed in to, whatever it is named, and the App's URL
    # tells this deploy's connection from another workspace's. The bundle destroy removes the App, so this whole
    # step runs before it. If the service is gone and the connection is not (a run stopped between the two), the
    # connection is looked for under the name a first deploy gives it.
    connection = bound_connection(workspace, schema) or connection_name(workspace.get_workspace_id())
    try:
        app_url = (workspace.apps.get(app_name).url or "").rstrip("/")
    except NotFound:
        app_url = ""
    owner = _connection_owner(workspace, connection, app_url)
    done = []
    # The account step goes first: when the account refuses, nothing else has been removed, so a run with an
    # account admin's profile finds the service and its connection name still in place.
    integration = client_name(connection)
    if owner == "other":
        done.append(f"account OAuth integration {integration}: kept, with the connection it serves")
    elif account is None:
        done.append(f"account OAuth integration {integration}: kept, since no agent_account_profile is set; an "
                    "account admin removes it")
    else:
        client = find_client(account, integration)
        if client is None:
            done.append(f"account OAuth integration {integration}: already gone")
        else:
            account.custom_app_integration.delete(client.integration_id)
            done.append(f"account OAuth integration {integration}: removed")
    service = f"{schema}.{SERVICE_ID}"
    try:
        workspace.ai_gateway.delete_mcp_service(f"mcp-services/{service}")
        done.append(f"MCP Service {service}: removed")
    except NotFound:
        done.append(f"MCP Service {service}: already gone")
    if owner == "ours":
        workspace.connections.delete(connection)
        done.append(f"connection {connection}: removed")
    elif owner == "gone":
        done.append(f"connection {connection}: already gone")
    else:
        done.append(f"connection {connection}: kept, since it points at another App than {app_name}")
    for name in PUBLISHED_SKILLS:
        skill = f"{schema}.{skill_id(name)}"
        try:
            workspace.ai_gateway.delete_skill(f"skills/{skill}")
            done.append(f"skill {skill}: removed")
        except NotFound:
            done.append(f"skill {skill}: already gone")
    left = _schema_left(workspace, schema)
    if left is None:
        done.append(f"schema {schema}: already gone")
    elif left:
        done.append(f"schema {schema}: kept, since it still holds {', '.join(left)}")
    else:
        workspace.schemas.delete(schema)
        done.append(f"schema {schema}: removed")
    return done


def uninstall(workspace, run_sql, destroy, *, audience: str, catalog: str, skills_schema: str = "",
              agent_app: str = "", account=None) -> list[str]:
    """DEPLOY-UNINSTALL — remove everything :func:`plan` lists, in its order. Returns one line per step. Raises on any
    failure, so a half-removed deploy says where it stopped; running it again picks up from there."""
    from databricks.sdk.errors import NotFound
    from shipped_sources.environment import OLD_CATALOG_TAGS, OLD_VERSION_TAG, catalog_tags

    done = []
    if OLD_VERSION_TAG in catalog_tags(run_sql, catalog):
        tags = ", ".join(f"'{t}'" for t in OLD_CATALOG_TAGS)
        run_sql(f"ALTER CATALOG `{catalog}` UNSET TAGS ({tags})")
        done.append(f"an earlier release's environment tags on {catalog}: removed")
    else:
        done.append(f"environment tags on {catalog}: none")
    root = skills_root(workspace, audience)
    done += [_delete_folder(workspace, f"{root}/{name}") for name in PUBLISHED_SKILLS]
    done.append(_delete_folder(workspace, PUBLISHED_ROOT))
    default = workspace.environments.get_default_workspace_base_environment(
        "default-workspace-base-environment").cpu_workspace_base_environment
    if default == BASE_ENVIRONMENT:
        raise RuntimeError(f"{DISPLAY_NAME} is the workspace default for new serverless notebooks. A workspace admin "
                           "picks another default first; then run the uninstall again.")
    try:
        workspace.environments.delete_workspace_base_environment(BASE_ENVIRONMENT)
        done.append(f"base environment {BASE_ENVIRONMENT}: removed")
    except NotFound:
        done.append(f"base environment {BASE_ENVIRONMENT}: already gone")
    if audience == "shared":
        done += remove_agent(workspace, account, schema=skills_schema, app_name=agent_app)
    destroy()
    done.append("bundle resources: destroyed")
    return done


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--target", required=True)
    parser.add_argument("--audience", choices=("sandbox", "shared"), required=True)
    parser.add_argument("--catalog", required=True)
    parser.add_argument("--warehouse", required=True)
    parser.add_argument("--profile", default="")
    parser.add_argument("--skills-schema", default="")
    parser.add_argument("--agent-app", default="", help="the agent App's name, from the bundle")
    parser.add_argument("--account-profile", default="",
                        help="an account admin's account-level CLI profile, from agent_account_profile. Empty: the "
                             "agent connection's account OAuth integration stays")
    parser.add_argument("--yes", action="store_true", help="remove; without it, print the plan and change nothing")
    args = parser.parse_args(argv)

    from databricks.sdk import AccountClient, WorkspaceClient
    workspace = WorkspaceClient()
    print(render(plan(workspace, audience=args.audience, catalog=args.catalog, skills_schema=args.skills_schema,
                      account_profile=args.account_profile)))
    if not args.yes:
        print("==> nothing was changed. Run again with --yes to uninstall.")
        return 0

    from cql_databricks.data_bindings import warehouse_session

    def destroy() -> None:
        cmd = ["databricks", "bundle", "destroy", "-t", args.target, "--auto-approve"]
        subprocess.run(cmd + (["-p", args.profile] if args.profile else []), cwd=ROOT, check=True)

    shared_account = args.audience == "shared" and args.account_profile
    account = AccountClient(profile=args.account_profile) if shared_account else None
    try:
        with warehouse_session(workspace, args.warehouse) as run_sql:
            for line in uninstall(workspace, run_sql, destroy, audience=args.audience, catalog=args.catalog,
                                  skills_schema=args.skills_schema, agent_app=args.agent_app, account=account):
                print(f"--> {line}")
    except (UninstallError, RegistrationError) as error:
        print(f"!!! {error}", file=sys.stderr)
        return 1
    print("==> uninstalled.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
