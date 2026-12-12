"""DEPLOY-UNINSTALL — remove what the deploy made, after saying exactly what that is.

Without ``--yes`` it prints the plan and changes nothing. With ``--yes`` it removes, in order:

1. The environment tags an earlier release set on ``uc_catalog``, when it carries them, so no client finds a default
   environment that is gone. The tags on the environment's schemas go with the schemas, at the last step.
2. The skills the deploy published to a workspace folder: the deployer's own for a sandbox, the workspace skills
   folder's for a shared deploy.
3. The published example notebooks, ``/Shared/cql_databricks``.
4. The "CQL on Databricks" base environment. It stops when that is the workspace default for new serverless
   notebooks: an admin changes the default first.
5. Every bundle resource, with ``databricks bundle destroy``: the three Apps and their service principals, the
   Job, the Volumes, and the schemas with every table in them and their tags, the run log's ``visualizer`` schema and
   results people kept included.

``uc_catalog`` itself stays: the deploy did not create it. A shared deploy also made objects an uninstall leaves in
place, because they need an account admin or may serve other deploys; the plan names each one.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/uninstall.py --target <t> --audience <a> \\
        --catalog <uc_catalog> --warehouse <id> [--skills-schema <catalog.schema>] [--yes]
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
from publish_skills import PUBLISHED_SKILLS, WORKSPACE_SKILLS  # noqa: E402

#: SVC-EXAMPLE-NOTEBOOKS — the folder publish-examples.sh writes; the skills fallback lives under it too.
PUBLISHED_ROOT = "/Shared/cql_databricks"


@dataclass
class Plan:
    removes: list[str] = field(default_factory=list)
    keeps: list[str] = field(default_factory=list)


def skills_root(workspace, audience: str) -> str:
    """Where the deploy published the skills to a workspace folder (``DEPLOY-AGENT-SKILLS``, ``DEPLOY-SANDBOX``)."""
    if audience == "sandbox":
        return f"/Users/{workspace.current_user.me().user_name}/.assistant/skills"
    return WORKSPACE_SKILLS


def plan(workspace, *, audience: str, catalog: str, skills_schema: str = "") -> Plan:
    """DEPLOY-UNINSTALL — what an uninstall removes and what it leaves, in the order it acts."""
    from shipped_sources.environment import OLD_CATALOG_TAGS

    root = skills_root(workspace, audience)
    p = Plan()
    p.removes = [
        f"an earlier release's environment tags on the catalog {catalog}, if it carries them "
        f"({', '.join(OLD_CATALOG_TAGS)})",
        f"the skills {', '.join(PUBLISHED_SKILLS)} under {root}",
        f"the published notebooks and anything else under {PUBLISHED_ROOT}",
        f"the base environment {DISPLAY_NAME} ({BASE_ENVIRONMENT})",
        "every bundle resource: the three Apps and their service principals, the maintenance Job, the Volumes, and "
        f"the schemas with every table in them and their environment tags, including the run log's visualizer "
        f"schema and results people kept",
    ]
    p.keeps = [f"the catalog {catalog} itself, which the deploy did not create"]
    if audience == "shared":
        p.keeps += [
            f"the Unity Catalog skills and the MCP Service in {skills_schema or 'agent_skills_schema'}",
            "the agent's Unity Catalog connection and its account OAuth integration (an account admin removes them)",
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


def uninstall(workspace, run_sql, destroy, *, audience: str, catalog: str) -> list[str]:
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
    parser.add_argument("--yes", action="store_true", help="remove; without it, print the plan and change nothing")
    args = parser.parse_args(argv)

    from databricks.sdk import WorkspaceClient
    workspace = WorkspaceClient()
    print(render(plan(workspace, audience=args.audience, catalog=args.catalog, skills_schema=args.skills_schema)))
    if not args.yes:
        print("==> nothing was changed. Run again with --yes to uninstall.")
        return 0

    from cql_databricks.data_bindings import warehouse_session

    def destroy() -> None:
        cmd = ["databricks", "bundle", "destroy", "-t", args.target, "--auto-approve"]
        subprocess.run(cmd + (["-p", args.profile] if args.profile else []), cwd=ROOT, check=True)

    with warehouse_session(workspace, args.warehouse) as run_sql:
        for line in uninstall(workspace, run_sql, destroy, audience=args.audience, catalog=args.catalog):
            print(f"--> {line}")
    print("==> uninstalled.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
