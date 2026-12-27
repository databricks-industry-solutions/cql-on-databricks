"""APP-GENIE-PANEL, DEPLOY-WITHOUT-ADMIN — check, before a deploy that sets up the Genie panel, that the deployer
can open an MCP Apps session with Genie One and is offered ``view_ask``.

The panel reaches Genie One as each reader. The deployer is the one identity the deploy can test, so a workspace
without Genie One, or a deployer without EXECUTE on ``system.ai.genie_one_mcp``, stops the deploy here, before
anything is built, rather than leaving a panel that fails for everyone. It uses the Explorer's own client
(``cql_databricks_explorer.specification.genie_one``), so the check and the panel open the same session.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/check_genie_one.py

Exit 0 and one line when Genie One offers the View; exit 1 with Genie One's own message otherwise.
"""
from __future__ import annotations

import sys

from databricks.sdk import WorkspaceClient

from cql_databricks_explorer.specification.genie_one import SERVICE, GenieOneClient, GenieOneError


def check(client, genie: GenieOneClient | None = None) -> list[str]:
    """The tool names Genie One offers ``client``'s user in an MCP Apps session. Raises if ``view_ask`` is not one."""
    tools = [t.get("name") for t in (genie or GenieOneClient()).request(client, "tools/list").get("tools") or []]
    if "view_ask" not in tools:
        raise GenieOneError(f"Genie One offered no view_ask in an MCP Apps session (offered: {', '.join(tools)})")
    return tools


def main() -> int:
    try:
        check(WorkspaceClient())
    except GenieOneError as e:
        print(f"!!! genie_panel is true, but the Genie panel can't reach Genie One as you: {e}", file=sys.stderr)
        print(f"!!! Check that Genie One is on in this workspace and that you have EXECUTE on {SERVICE}, or set "
              "genie_panel to false (DEPLOY-WITHOUT-ADMIN).", file=sys.stderr)
        return 1
    print("==> Genie One offers its View (APP-GENIE-PANEL)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
