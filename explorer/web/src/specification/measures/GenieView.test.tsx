// APP-GENIE-PANEL — hosting Genie One's View: the frame, its policy, the host context and the bridge's handlers.

import { describe, expect, it, vi } from "vitest";
import type { GenieTurnStart } from "../genie-client.ts";

vi.mock("../genie-client.ts", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../genie-client.ts")>()),
  callGenie: vi.fn(async (method: string, params: unknown) => ({ forwarded: method, params })),
}));

const { callGenie } = await import("../genie-client.ts");
const { VIEW_SANDBOX, connectView, hostContext, viewDocument, viewPolicy } = await import("./GenieView.tsx");

const TOOL = { name: "view_ask", inputSchema: { type: "object" as const } };
const START: GenieTurnStart = {
  tool: TOOL,
  arguments: { question: "How many?" },
  result: { content: [], structuredContent: { conversation_id: "c1" } },
  resource: {
    uri: "ui://genie/mcp-app.html",
    text: "<!doctype html><html><head><title>Genie</title></head><body></body></html>",
    _meta: { ui: { csp: {
      connectDomains: [],
      resourceDomains: ["https://workspace.example", "https://ui-assets.example"],
      frameDomains: ["https://workspace.example"],
    } } },
  },
};

describe("the View's frame", () => {
  it("keeps allow-same-origin and scripts, which the View needs to start", () => {
    expect(VIEW_SANDBOX.split(" ")).toEqual(expect.arrayContaining(["allow-scripts", "allow-same-origin"]));
  });

  it("applies the resource's declared domains, plus unsafe-eval, which the View needs to render", () => {
    const policy = viewPolicy(START.resource._meta?.ui?.csp);
    expect(policy).toContain("default-src 'none'");
    expect(policy).toContain("script-src 'self' 'unsafe-inline' 'unsafe-eval' https://workspace.example https://ui-assets.example");
    expect(policy).toContain("connect-src 'self'");
    expect(policy).toContain("frame-src https://workspace.example");
    expect(policy).not.toContain("connect-src 'self' https");
  });

  it("frames nothing when the resource declares no frame domains", () => {
    expect(viewPolicy({})).toContain("frame-src 'none'");
  });

  it("puts the policy at the top of <head>, before any script", () => {
    const doc = viewDocument(START.resource);
    expect(doc.indexOf('http-equiv="Content-Security-Policy"')).toBeLessThan(doc.indexOf("<title>"));
  });

  it("fails loud on a resource with no HTML", () => {
    expect(() => viewDocument({ uri: "ui://genie/mcp-app.html" })).toThrow(/no HTML/);
  });
});

describe("the host context", () => {
  it("carries the full view_ask tool, without which the View never starts", () => {
    const ctx = hostContext(START, "dark");
    expect(ctx.toolInfo?.tool).toEqual(TOOL);
    expect(ctx.theme).toBe("dark");
    expect(ctx.displayMode).toBe("inline");
    expect(ctx.platform).toBe("web");
  });
});

describe("the bridge", () => {
  function bridge() {
    return {
      sendToolInput: vi.fn(async () => undefined),
      sendToolResult: vi.fn(async () => undefined),
    } as Record<string, unknown> & { sendToolInput: ReturnType<typeof vi.fn>; sendToolResult: ReturnType<typeof vi.fn> };
  }

  it("forwards the View's tool calls and resource reads to the BFF, never to Genie One directly", async () => {
    const b = bridge();
    connectView(b as never, START, () => undefined);
    const params = { name: "view_poll_response", arguments: { conversation_id: "c1" } };
    await (b.oncalltool as (p: unknown) => Promise<unknown>)(params);
    await (b.onreadresource as (p: unknown) => Promise<unknown>)({ uri: "ui://genie/mcp-app.html" });
    expect(callGenie).toHaveBeenCalledWith("tools/call", params);
    expect(callGenie).toHaveBeenCalledWith("resources/read", { uri: "ui://genie/mcp-app.html" });
  });

  it("sends the turn's input and result once the View says it is ready", () => {
    const b = bridge();
    connectView(b as never, START, () => undefined);
    expect(b.sendToolInput).not.toHaveBeenCalled();
    (b.oninitialized as () => void)();
    expect(b.sendToolInput).toHaveBeenCalledWith({ arguments: START.arguments });
    expect(b.sendToolResult).toHaveBeenCalledWith(START.result);
  });

  it("sizes the frame to what the View reports", () => {
    const b = bridge();
    const onHeight = vi.fn();
    connectView(b as never, START, onHeight);
    (b.onsizechange as (p: { height?: number }) => void)({ height: 640 });
    (b.onsizechange as (p: { height?: number }) => void)({});
    expect(onHeight).toHaveBeenCalledTimes(1);
    expect(onHeight).toHaveBeenCalledWith(640);
  });

  it("opens the View's links in a new tab", async () => {
    const open = vi.spyOn(window, "open").mockReturnValue(null);
    const b = bridge();
    connectView(b as never, START, () => undefined);
    await (b.onopenlink as (p: { url: string }) => Promise<unknown>)({ url: "https://workspace.example/genie" });
    expect(open).toHaveBeenCalledWith("https://workspace.example/genie", "_blank", "noopener,noreferrer");
  });
});
