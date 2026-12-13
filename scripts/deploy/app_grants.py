"""DEPLOY-APP-GRANTS — give each App's service principal `USE CATALOG` on the deploy's catalog, and nothing that reaches
data: every read is the signed-in user's (`SEC-OBO`), so a principal's `USE SCHEMA` or `SELECT` there is removed.

In a shared deploy the Visualizer's principal also gets `USE CATALOG` on the Visualizer catalog, when it differs, for
its run log (`APP-RUN-LOG`). The laptop deploy (``grant-app-access.sh``) and the workspace installer
(`DEPLOY-WORKSPACE-INSTALLER`) run this one step. Granting needs the catalog's owner or `MANAGE`.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/app_grants.py --catalog <c> --visualizer-catalog <v> \\
        --audience sandbox|shared --visualizer-app <name> --agent-app <name>
"""
from __future__ import annotations

import argparse
import sys


def changes(*, catalog: str, visualizer_catalog: str, audience: str, visualizer_app: str, agent_app: str,
            principal_of) -> list[tuple[str, str, list[str], list[str]]]:
    """Each grant change, ``(catalog, principal, add, remove)``, in order. ``principal_of`` names an App's principal."""
    if audience not in ("sandbox", "shared"):
        raise ValueError(f"audience must be sandbox or shared, not {audience!r}")
    out = []
    for app in (visualizer_app, agent_app):
        principal = principal_of(app)
        if not principal:
            raise ValueError(f"{app} has no service principal yet; deploy it first")
        out.append((catalog, principal, ["USE_CATALOG"], []))
        if audience == "shared" and app == visualizer_app and visualizer_catalog != catalog:
            out.append((visualizer_catalog, principal, ["USE_CATALOG"], []))
        out.append((catalog, principal, [], ["USE_SCHEMA", "SELECT"]))
    return out


def apply(workspace, planned, log=print) -> None:
    """Make each change on its catalog. A refused one stops the step, naming what to check."""
    from databricks.sdk.service.catalog import PermissionsChange, Privilege

    for catalog, principal, add, remove in planned:
        change = PermissionsChange(principal=principal, add=[Privilege(a) for a in add] or None,
                                   remove=[Privilege(r) for r in remove] or None)
        try:
            workspace.grants.update(securable_type="catalog", full_name=catalog, changes=[change])
        except Exception as error:
            raise RuntimeError(f"could not change {add or remove} on catalog {catalog} for {principal}: {error}. "
                               f"Granting needs the catalog's owner or MANAGE") from error
        log(f"    UC: {'add' if add else 'remove'} {add or remove} on catalog {catalog} for {principal}")


def run(workspace, **names) -> None:
    """DEPLOY-APP-GRANTS — every change, for the Apps named."""
    principal_of = lambda app: workspace.apps.get(app).service_principal_client_id or ""  # noqa: E731
    apply(workspace, changes(principal_of=principal_of, **names))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--catalog", required=True)
    parser.add_argument("--visualizer-catalog", required=True)
    parser.add_argument("--audience", required=True)
    parser.add_argument("--visualizer-app", required=True)
    parser.add_argument("--agent-app", required=True)
    args = parser.parse_args(argv)
    from databricks.sdk import WorkspaceClient
    try:
        run(WorkspaceClient(), catalog=args.catalog, visualizer_catalog=args.visualizer_catalog, audience=args.audience,
            visualizer_app=args.visualizer_app, agent_app=args.agent_app)
    except (ValueError, RuntimeError) as error:
        print(f"!!! {error}", file=sys.stderr)
        return 1
    print("==> done. App service principals hold USE CATALOG and nothing that reaches data.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
