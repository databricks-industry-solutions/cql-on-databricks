"""DEPLOY-APP-USER-AUTHORIZATION — check, after the Apps start, that each App acts as the signed-in user.

An App's declared user scopes (``user_api_scopes`` in ``databricks.yml``) take effect only when user authorization
for Apps is on in the workspace (``SEC-OBO``). Without it the Apps start, and every data request fails. The
deployer manages its own Apps, so this check works for a deployer who may not read the workspace setting, which
the preflight then reports as unknown (``DEPLOY-PREFLIGHT``).

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/check_app_user_authorization.py --app <name> ...

Exit 0 when every App's declared scopes are in effect; exit 1 with a note for the workspace admin otherwise.
"""
from __future__ import annotations

import argparse
import sys


def missing_scopes(app) -> list[str]:
    """The scopes ``app`` declares that are not in effect, in declared order."""
    effective = set(app.effective_user_api_scopes or [])
    return [s for s in app.user_api_scopes or [] if s not in effective]


def check(workspace, names: list[str]) -> list[str]:
    """One problem per App whose declared scopes are not all in effect; empty when every App is fine."""
    problems = []
    for name in names:
        gap = missing_scopes(workspace.apps.get(name))
        if gap:
            problems.append(f"{name}: user scopes not in effect: {', '.join(gap)}")
    return problems


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--app", action="append", required=True, help="an App that acts as the user; repeatable")
    args = parser.parse_args(argv)

    from databricks.sdk import WorkspaceClient
    problems = check(WorkspaceClient(), args.app)
    if problems:
        for p in problems:
            print(f"!!! {p}", file=sys.stderr)
        print("!!! The Apps can't act as the signed-in user, so every data request would fail (SEC-OBO).\n"
              "!!! Ask your workspace admin: turn on user authorization for Databricks Apps. Then deploy again.",
              file=sys.stderr)
        return 1
    print(f"==> every App acts as the signed-in user: {', '.join(args.app)} (DEPLOY-APP-USER-AUTHORIZATION)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
