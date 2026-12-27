# The Genie Panel

The Specification Explorer hosts Genie One's own view in a panel at the right edge of the workspace (`APP-GENIE-PANEL`). This record says why the panel is built the way it is.

## Genie One's View, Not a Chat of Its Own

The Genie One MCP server returns an interactive view from `view_ask`, but only to a client that declares the MCP Apps extension (`io.modelcontextprotocol/ui`). The view shows Genie One's progress, its answer, tables, and charts. Genie One reaches the agent's tools through the agent's MCP Service once the user has signed in to its connection (`DEPLOY-AGENT-REGISTRATION`), and it loads the agent's skills. So the panel needs no model, no tool loop, and no chat UI of its own. Genie One does all three, as the user.

## The View Runs on the UI App's Own Origin

**Decision (`DEC-GENIE-VIEW-ORIGIN`):** The view runs in a sandboxed frame of the Specification Explorer's own page, on the UI App's origin, not on a second origin.

The MCP Apps spec asks web hosts to load a view through a sandbox proxy on a different origin. The rule comes from hosts such as Claude and ChatGPT, which render views from any MCP server, and it protects the host from the view. The browser doesn't require it. A frame with `allow-scripts` and `allow-same-origin` on the host's own origin is allowed, but it isn't isolated from the host.

Genie One's view is Databricks' own code, loaded from Databricks' asset domain. A second origin would mean another Databricks App to deploy, grant, and keep running, plus a user signed in to it inside a frame of the Specification Explorer. Neither is worth it for first-party code. What the view can do on that origin, it could already do through the user's own Genie One session.

What keeps it in bounds:

- **Frame Policy:** The frame's policy is what the view's resource declares (`_meta.ui.csp`), plus `'unsafe-eval'`.
- **Backend Forwarding:** The Specification Explorer's backend forwards only the view's own tools (`view_poll_response`, `view_fetch_query_results`, and `view_respond_approval`) and its own resource. It refuses `view_ask`, `genie_ask`, and anything else the view might ask for.

## What the View Needs From Its Host

Tested on the workspace with a local host:

- **Same Origin:** `allow-same-origin` is required. Without it, the view fails with "Not connected" and shows "Something went wrong".
- **Script Policy:** `'unsafe-eval'` is required in the script policy. Without it, the frame stays empty.
- **Tool Context:** The full `view_ask` tool is required in the host context (`toolInfo.tool`), input schema included. Without it, the view rejects `ui/initialize` and never starts.
- **MCP Session:** One MCP session per user that declared MCP Apps support is required. Outside such a session, the view's tools are `Unknown tool`. The Specification Explorer's backend holds that session, so the browser never holds a token.

## Context Travels as Text

`view_ask` takes `question` and `conversation_id` only. Genie One refuses any other argument and ignores `_meta`. So the panel puts what is open (environment, library and version, location, define, period, and the page's link) at the top of the question, one value per line, and Genie One passes those values to the agent's tools. The block is visible in the user's Genie One conversation. A removable chip sends the question without it.

## Off Unless the Deploy Sets It Up

The panel needs Genie One on the workspace, `EXECUTE` on `system.ai.genie_one_mcp`, and the `ai-gateway` user scope. A developer without those can still deploy: `genie_panel` is false by default, and the panel then says Genie isn't set up (`DEPLOY-WITHOUT-ADMIN`). There is no fallback assistant. With `genie_panel` true, the deploy first checks that the deployer can open an MCP Apps session with Genie One, and it stops if the check fails.
