// APP-PANE-TABS / APP-URL-ROUTING — the Specification and Code tabs at the top of the canvas drive the view.
// The URL is the one source of the view, so a tab press changes what is shown and the address that shows it.
//
// THE BUG THESE PIN. The workspace once read the view from a welcome deep link before the URL, so after one the view
// stayed "define" whatever the URL said: a press on the Code tab changed the address and showed nothing. The welcome
// tour now links by URL (`APP-UI-LINKS`); the last test here follows such a link.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { BrowserRouter, useLocation } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { MeasureWorkspace } from "./MeasureWorkspace.tsx";

const CQL = "library Example version '1.0.0'\n\ndefine \"Initial Population\": true\n";

const EXAMPLE: Definition = {
  id: "Example@1.0.0", name: "Example", version: "1.0.0", location: "store:example.knowledge",
  title: "Example Measure", src: "v1.0.0", cat: "measure", status: "pub", stat: "", statk: "", mine: false,
  meta: "", desc: "", source: CQL,
};

vi.mock("../library-client.ts", () => ({
  fetchDefinitions: async () => [EXAMPLE],
  fetchLibrarySource: async () => CQL,
  fetchSpecification: async () => null,
  fetchDataRequirements: async () => [],
  fetchFolder: async () => ({ entries: [] }),
  fetchLocations: async () => ({ stores: [], folders: [] }),
}));

vi.mock("../run-client.ts", () => ({
  fetchEnvironments: async () => [],
  fetchWarehouses: async () => ({ warehouses: [], default: null }),
  reopenResults: async () => ({ found: false }),
  runMeasureStreaming: async () => ({ ok: false, error: "no runs in this test" }),
}));

// The compile is not under test: a failed one leaves the document empty, which is enough to read the tabs.
vi.mock("../authoring/diagnostics.ts", () => ({
  translate: async () => ({ ok: false, elm: "", diagnostics: ["not compiled in this test"] }),
}));

beforeEach(() => {
  const store = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v); },
    removeItem: (k: string) => { store.delete(k); },
  });
});
afterEach(() => vi.unstubAllGlobals());

/** The app's own router (`main.tsx` uses BrowserRouter), so the address the workspace writes is the address
 *  the window shows: `setParams` builds each write from `window.location`, which a MemoryRouter never moves.
 *  Reports the router's address after every render, so a test can read the URL a press wrote. */
function renderWorkspace(path: string) {
  window.history.replaceState(null, "", path);
  const seen = { path: "" };
  function Probe() {
    const loc = useLocation();
    seen.path = `${loc.pathname}${loc.search}`;
    return null;
  }
  render(
    <BrowserRouter>
      <Probe />
      <MeasureWorkspace chrome={{ theme: "light", onThemeChange: vi.fn() }} />
    </BrowserRouter>);
  return seen;
}

const tab = (name: string) => screen.getByRole("tab", { name });

describe("the Specification, Code and Analytics tabs (APP-PANE-TABS, APP-ANALYTICS)", () => {
  it("offers three tabs at the top of the canvas, and no CQL icon in the top bar", async () => {
    renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const tabs = screen.getByRole("tablist", { name: "Measure views" });
    expect(within(tabs).getAllByRole("tab").map((t) => t.textContent)).toEqual(["Specification", "Code", "Analytics"]);
    expect(screen.queryByRole("button", { name: "CQL" })).toBeNull();
  });

  it("selects the tab the URL names: Specification at /explorer/define, Code at /explorer/cql", async () => {
    renderWorkspace("/explorer/cql?open=Example%401.0.0");
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "false");
    expect(tab("Code")).toHaveAttribute("aria-controls", "mw-view-panel");
  });

  it("switches the view and the URL when a tab is pressed", async () => {
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/explorer/cql?open=Example%401.0.0");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
    expect(screen.queryByRole("region", { name: "Example 1.0.0" })).toBeNull();
  });

  it("moves between the tabs with the arrow keys, as a tablist does", async () => {
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.keyDown(tab("Specification"), { key: "ArrowRight" });
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toContain("/explorer/cql");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");
  });

  it("wraps from the last tab to the first with the arrow keys", async () => {
    const seen = renderWorkspace("/explorer/analytics?open=Example%401.0.0");
    await screen.findByRole("navigation", { name: "Analytics sections" });
    fireEvent.keyDown(tab("Analytics"), { key: "ArrowRight" });
    expect(seen.path).toContain("/explorer/define");
    fireEvent.keyDown(tab("Specification"), { key: "ArrowLeft" });
    expect(seen.path).toContain("/explorer/analytics");
  });

  it("opens Analytics at /explorer/analytics, on the section the URL names, with its tree in the left pane (APP-ANALYTICS-NAV)", async () => {
    const seen = renderWorkspace("/explorer/analytics?open=Example%401.0.0&section=journey");
    const nav = await screen.findByRole("navigation", { name: "Analytics sections" });
    expect(tab("Analytics")).toHaveAttribute("aria-selected", "true");
    expect(within(nav).getByRole("button", { name: "Patient Journey" })).toHaveAttribute("aria-current", "page");
    // The Define nav serves Specification and Code only.
    expect(screen.queryByRole("navigation", { name: "Navigator" })).toBeNull();
    // The compile is not under test here, so the body says why there is nothing to analyse.
    expect(await screen.findByText("The CQL does not compile.")).toBeInTheDocument();
    fireEvent.click(within(nav).getByRole("button", { name: "Terminology" }));
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0&section=terminology");
    fireEvent.click(within(nav).getByRole("button", { name: "Overview" }));
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0");
  });
});

describe("the bar is the same in both views (EXPLORER-TOP-BAR, APP-STABLE-LAYOUT, SPEC-CQL-FOLD-ALL)", () => {
  // THE BUG THIS PINS. Expand or Collapse all CQL once sat in the bar's centre only while the Specification was the
  // view. The centre is centred and sized to its content, so a press on Code made it 42px narrower and slid every
  // centre control 21px. The button is now in the bar in both views, and disabled in Code.
  const centre = () => {
    const zone = document.querySelector(".mw-bz-center")!;
    return [...zone.querySelectorAll("button, [role=tab]")].map((b) =>
      b.getAttribute("aria-label") ?? b.getAttribute("title") ?? b.textContent?.trim() ?? "");
  };
  const fold = () => within(document.querySelector<HTMLElement>(".mw-bz-center")!)
    .getByRole("button", { name: /all CQL$/ });

  it("holds the same controls in Specification and Code, the fold button enabled only in the Specification", async () => {
    renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const inSpec = centre();
    expect(inSpec).toContain("Expand all CQL");
    expect(fold()).toBeEnabled();
    // Right after the view switch, in the view's options.
    expect(fold().closest("[role=group]")?.previousElementSibling?.getAttribute("role")).toBe("tablist");

    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(centre()).toEqual(inSpec);
    expect(fold()).toBeDisabled();

    fireEvent.click(tab("Specification"));
    await screen.findByText("Example Measure");
    expect(fold()).toBeEnabled();
  });
});

describe("a link's mode does not pin anything (APP-URL-ROUTING, APP-EXPLORER-URL, APP-UI-LINKS)", () => {
  it("drops `mode` from the address once applied, and lets a tab change the view after it", async () => {
    // The welcome tour's "Trace a count to one patient": the example at the Specification, in the deck mode.
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0&mode=deck");
    await screen.findByText("Example Measure");
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");

    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/explorer/cql?open=Example%401.0.0");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
  });
});
