// APP-GENIE-PANEL — the SPA's calls for the Genie panel. The BFF reaches Genie One as the signed-in user
// (`routes/genie.py`); the browser never holds a token. `askGenie` starts a turn with `view_ask` and returns what
// the host needs to render Genie One's View; `callGenie` forwards one request the View made of its host.

import type { CallToolResult, ReadResourceResult, Tool } from "@modelcontextprotocol/client";

/** DEPLOY-WITHOUT-ADMIN — whether the deployment set the panel up, and if not, the sentence that says so. */
export interface GenieStatus {
  enabled: boolean;
  reason: string | null;
}

/** The View's HTML resource, `ui://genie/mcp-app.html`, with the policy it declares. */
export interface GenieResource {
  uri: string;
  mimeType?: string;
  text?: string;
  blob?: string;
  _meta?: { ui?: { csp?: GenieCsp; permissions?: Record<string, unknown> } };
}

/** MCP Apps `_meta.ui.csp`: the domains the View may load from, connect to and frame. */
export interface GenieCsp {
  connectDomains?: string[];
  resourceDomains?: string[];
  frameDomains?: string[];
  baseUriDomains?: string[];
}

/** One started turn: the `view_ask` tool, the arguments it was called with, its result and the View. */
export interface GenieTurnStart {
  tool: Tool;
  arguments: Record<string, unknown>;
  result: CallToolResult;
  resource: GenieResource;
}

async function failure(res: Response): Promise<Error> {
  const body = await res.json().catch(() => null) as { error?: string } | null;
  return new Error(body?.error ?? `Genie request failed: ${res.status}`);
}

export async function fetchGenieStatus(): Promise<GenieStatus> {
  const res = await fetch("/api/visualizer/genie");
  if (!res.ok) throw await failure(res);
  return await res.json() as GenieStatus;
}

export async function askGenie(question: string, conversationId?: string): Promise<GenieTurnStart> {
  const res = await fetch("/api/visualizer/genie/ask", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ question, conversationId }),
  });
  if (!res.ok) throw await failure(res);
  return await res.json() as GenieTurnStart;
}

export async function callGenie(method: "tools/call", params: unknown): Promise<CallToolResult>;
export async function callGenie(method: "resources/read", params: unknown): Promise<ReadResourceResult>;
export async function callGenie(method: "tools/call" | "resources/read", params: unknown): Promise<unknown> {
  const res = await fetch("/api/visualizer/genie/call", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ method, params }),
  });
  if (!res.ok) throw await failure(res);
  return await res.json();
}

/** The conversation a turn belongs to and its link into Genie One, read from `view_ask`'s structured result. */
export function turnConversation(start: GenieTurnStart): { conversationId?: string; deepLink?: string } {
  const sc = (start.result.structuredContent ?? {}) as { conversation_id?: unknown; deep_link?: unknown };
  return {
    conversationId: typeof sc.conversation_id === "string" ? sc.conversation_id : undefined,
    deepLink: typeof sc.deep_link === "string" ? sc.deep_link : undefined,
  };
}
