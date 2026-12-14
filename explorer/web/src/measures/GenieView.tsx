// APP-GENIE-PANEL — one turn's Genie One View, hosted through the MCP Apps host SDK (`AppBridge`).
//
// THE VIEW RUNS ON THIS APP'S ORIGIN (`docs/decisions/genie-panel.md`). The MCP Apps spec asks web hosts to put
// a View on a separate origin; Genie One's View is Databricks' own code, and the Specification Explorer hosts it in a frame
// of its own document (`srcdoc`) rather than adding an App for a second origin. The frame keeps the two things
// the View needs to render: `allow-same-origin` (without it the View fails with "Not connected") and
// `'unsafe-eval'` in its policy (without it the frame stays empty). The rest of its policy is what the resource
// declares in `_meta.ui.csp`.
//
// The bridge has no MCP client: the browser holds no token. Each request the View makes of its host goes to the
// BFF (`callGenie`), which forwards the View's own tools and resource and refuses anything else.

import { useEffect, useRef, useState } from "react";
import { AppBridge, PostMessageTransport } from "@modelcontextprotocol/ext-apps/app-bridge";
import type { McpUiHostContext } from "@modelcontextprotocol/ext-apps/app-bridge";
import { callGenie, type GenieCsp, type GenieResource, type GenieTurnStart } from "../genie-client.ts";

export const HOST_INFO = { name: "cql-databricks-explorer", version: "0.1.0" };
export const HOST_CAPABILITIES = { openLinks: {}, serverTools: {}, serverResources: {}, logging: {} };
/** The frame's sandbox. `allow-same-origin` is what the View needs; popups carry the links it opens. */
const TEARDOWN_WAIT_MS = 500;
export const VIEW_SANDBOX = "allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox";

/** The View's Content-Security-Policy: what its resource declares, plus `'unsafe-eval'`, which it needs. */
export function viewPolicy(csp: GenieCsp | undefined): string {
  const list = (domains: string[] | undefined) => (domains ?? []).join(" ");
  const resources = list(csp?.resourceDomains);
  return [
    "default-src 'none'",
    `script-src 'self' 'unsafe-inline' 'unsafe-eval' ${resources}`.trim(),
    `style-src 'self' 'unsafe-inline' ${resources}`.trim(),
    `img-src 'self' data: blob: ${resources}`.trim(),
    `font-src 'self' data: ${resources}`.trim(),
    `media-src 'self' data: blob: ${resources}`.trim(),
    `connect-src 'self' ${list(csp?.connectDomains)}`.trim(),
    `frame-src ${list(csp?.frameDomains) || "'none'"}`,
    "object-src 'none'",
    `base-uri 'self' ${list(csp?.baseUriDomains)}`.trim(),
  ].join("; ");
}

/** The View's HTML with its policy in a `<meta>` at the top of `<head>`, so it applies before any script runs. */
export function viewDocument(resource: GenieResource): string {
  const html = resource.text ?? (resource.blob ? atob(resource.blob) : "");
  if (!html) throw new Error(`Genie One returned no HTML for ${resource.uri}`);
  const meta = `<meta http-equiv="Content-Security-Policy" content="${viewPolicy(resource._meta?.ui?.csp)}">`;
  return /<head[^>]*>/i.test(html) ? html.replace(/<head[^>]*>/i, (head) => head + meta) : meta + html;
}

/** The host context the View is initialised with. It must carry the full `view_ask` tool: without it the View
 *  rejects `ui/initialize` and never starts. `theme` is the Specification Explorer's own, so the View matches the workspace. */
export function hostContext(start: GenieTurnStart, theme: "light" | "dark"): McpUiHostContext {
  return {
    toolInfo: { tool: start.tool },
    theme,
    displayMode: "inline",
    availableDisplayModes: ["inline"],
    platform: "web",
    locale: navigator.language,
    timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
  };
}

/** Wire one bridge to a View: forward its requests to the BFF, size the frame, and send the turn once it is ready. */
export function connectView(bridge: AppBridge, start: GenieTurnStart, onHeight: (height: number) => void): void {
  bridge.oncalltool = async (params) => callGenie("tools/call", params);
  bridge.onreadresource = async (params) => callGenie("resources/read", params);
  bridge.onopenlink = async ({ url }) => {
    window.open(url, "_blank", "noopener,noreferrer");
    return {};
  };
  bridge.onsizechange = ({ height }) => { if (typeof height === "number" && height > 0) onHeight(height); };
  bridge.oninitialized = () => {
    void bridge.sendToolInput({ arguments: start.arguments });
    void bridge.sendToolResult(start.result);
  };
}

export function GenieView({ start, theme }: { start: GenieTurnStart; theme: "light" | "dark" }) {
  const frameRef = useRef<HTMLIFrameElement>(null);
  const bridgeRef = useRef<AppBridge | null>(null);
  // The theme the bridge starts with; later changes go through `setHostContext` without rebuilding the View.
  const themeRef = useRef(theme);
  themeRef.current = theme;
  const [height, setHeight] = useState(120);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const frame = frameRef.current;
    const target = frame?.contentWindow;
    if (!frame || !target) return;
    const bridge = new AppBridge(null, HOST_INFO, HOST_CAPABILITIES,
      { hostContext: hostContext(start, themeRef.current) });
    bridgeRef.current = bridge;
    connectView(bridge, start, setHeight);
    let document: string;
    try {
      document = viewDocument(start.resource);
    } catch (e) {
      setError((e as Error).message);
      return;
    }
    // Listen before the View loads, so its first message (`ui/initialize`) is not missed. The frame's window
    // object stays the same across the `srcdoc` navigation.
    bridge.connect(new PostMessageTransport(target, target))
      .then(() => { frame.srcdoc = document; })
      .catch((e: Error) => setError(e.message));
    return () => {
      // MCP Apps: the host asks the View to tear down before removing it. A View that never started can't
      // answer, so the wait is bounded.
      const settled = new Promise((resolve) => setTimeout(resolve, TEARDOWN_WAIT_MS));
      void Promise.race([bridge.teardownResource({}).catch(() => undefined), settled])
        .finally(() => void bridge.close());
      bridgeRef.current = null;
    };
  }, [start]);

  // The reader switched the Specification Explorer's theme: tell the View (`ui/notifications/host-context-changed`).
  useEffect(() => {
    bridgeRef.current?.setHostContext(hostContext(start, theme));
  }, [start, theme]);

  if (error) return <p className="mw-genie-err" role="alert">{error}</p>;
  return (
    <iframe ref={frameRef} className="mw-genie-view" title="Genie One" sandbox={VIEW_SANDBOX}
      style={{ height }} />
  );
}
