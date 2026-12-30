// APP-PANE-TABS / APP-LOGIC-VIEW / APP-URL-ROUTING — the Specification and Analytics tabs, and the CQL toggle that
// chooses the Specification tab's view, drive the view. The URL is the one source of the view, so a press changes what
// is shown and the address that shows it.
//
// THE BUG THESE PIN. The workspace once read the view from a welcome deep link before the URL, so after one the view
// stayed "define" whatever the URL said: a press that changed the view changed the address and showed nothing. The
// welcome tour now links by URL (`APP-MODULE-LINKS`); the last test here follows such a link.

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
  fetchLocations: async () => ({ knowledge: { catalog: "k", schema: "knowledge" }, folders: [] }),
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
const cqlToggle = () => screen.getByRole("button", { name: "CQL source" });

describe("the Specification and Analytics tabs (APP-PANE-TABS, APP-ANALYTICS)", () => {
  it("offers two tabs in the bar's centre", async () => {
    renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const tabs = screen.getByRole("tablist", { name: "Measure views" });
    expect(within(tabs).getAllByRole("tab").map((t) => t.textContent)).toEqual(["Specification", "Analytics"]);
    expect(tabs.closest(".mw-bz-center")).not.toBeNull();
  });

  it("selects the Specification tab for both of its views: the document and the CQL source", async () => {
    renderWorkspace("/explorer/cql?open=Example%401.0.0");
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
    expect(tab("Analytics")).toHaveAttribute("aria-selected", "false");
    expect(tab("Specification")).toHaveAttribute("aria-controls", "mw-view-panel");
    expect(document.getElementById("mw-view-panel")).toHaveAttribute("aria-labelledby", "mw-view-tab-spec");
  });

  it("switches the view and the URL when a tab is pressed", async () => {
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.click(tab("Analytics"));
    await screen.findByRole("navigation", { name: "Analytics sections" });
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0");
    expect(tab("Analytics")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
  });

  it("returns the Specification tab to the view the reader last had on it", async () => {
    const seen = renderWorkspace("/explorer/cql?open=Example%401.0.0");
    await screen.findByRole("region", { name: "Example 1.0.0" });
    fireEvent.click(tab("Analytics"));
    await screen.findByRole("navigation", { name: "Analytics sections" });
    fireEvent.click(tab("Specification"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/explorer/cql?open=Example%401.0.0");
  });

  it("moves between the tabs with the arrow keys, wrapping, as a tablist does", async () => {
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.keyDown(tab("Specification"), { key: "ArrowRight" });
    await screen.findByRole("navigation", { name: "Analytics sections" });
    expect(seen.path).toContain("/explorer/analytics");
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
    // The Define nav serves the Specification tab only.
    expect(screen.queryByRole("navigation", { name: "Navigator" })).toBeNull();
    // The compile is not under test here, so the body says why there is nothing to analyse.
    expect(await screen.findByText("The CQL does not compile.")).toBeInTheDocument();
    fireEvent.click(within(nav).getByRole("button", { name: "Terminology" }));
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0&section=terminology");
    fireEvent.click(within(nav).getByRole("button", { name: "Overview" }));
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0");
  });
});

describe("the CQL toggle (APP-LOGIC-VIEW)", () => {
  it("shows the CQL source while pressed, by the URL, with one accessible name in both states", async () => {
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    expect(cqlToggle()).toHaveAttribute("aria-pressed", "false");
    expect(cqlToggle()).toHaveAttribute("title", "Show the CQL source");
    // An icon only: no word on its face.
    expect(cqlToggle().textContent).toBe("");

    fireEvent.click(cqlToggle());
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/explorer/cql?open=Example%401.0.0");
    expect(cqlToggle()).toHaveAttribute("aria-pressed", "true");
    expect(cqlToggle()).toHaveAttribute("title", "Show the document");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(cqlToggle());
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");
    expect(screen.queryByRole("region", { name: "Example 1.0.0" })).toBeNull();
  });
});

describe("the bar on each tab (EXPLORER-TOP-BAR, APP-STABLE-LAYOUT, SPEC-CQL-FOLD-ALL)", () => {
  const names = (zone: string) => [...document.querySelector(zone)!.querySelectorAll("button, [role=tab]")].map((b) =>
    b.getAttribute("aria-label") ?? b.getAttribute("title") ?? b.textContent?.trim() ?? "");
  const tools = () => document.querySelector<HTMLElement>(".mw-bz-right [role=group][aria-label='View options']");
  const fold = () => within(tools()!).getByRole("button", { name: /all CQL$/ });

  it("holds the Specification tab's tools first in the right zone, before Genie, the fold enabled only in the document", async () => {
    renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    expect(within(tools()!).getAllByRole("button").map((b) => b.getAttribute("aria-label")))
      .toEqual(["CQL source", "Expand all CQL", "Export PDF"]);
    expect(tools()!.nextElementSibling?.getAttribute("aria-label")).toBe("Genie");
    expect(fold()).toBeEnabled();

    fireEvent.click(cqlToggle());
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(fold()).toBeDisabled();
    expect(fold()).toHaveAttribute("title", "Expand all CQL: in the document");
  });

  it("keeps the centre the same on both tabs, and drops the Specification tab's tools on Analytics", async () => {
    renderWorkspace("/explorer/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const centre = names(".mw-bz-center");
    const right = names(".mw-bz-right");

    fireEvent.click(tab("Analytics"));
    await screen.findByRole("navigation", { name: "Analytics sections" });
    expect(names(".mw-bz-center")).toEqual(centre);
    expect(tools()).toBeNull();
    // The right zone loses only the three tools at its start. Genie and the app toggles stay at its end.
    expect(names(".mw-bz-right")).toEqual(right.slice(3));
  });
});

describe("a link's mode does not pin anything (APP-URL-ROUTING, APP-EXPLORER-URL, APP-MODULE-LINKS)", () => {
  it("drops `mode` from the address once applied, and lets a tab change the view after it", async () => {
    // The welcome tour's "Trace a count to one patient": the example at the Specification, in the deck mode.
    const seen = renderWorkspace("/explorer/define?open=Example%401.0.0&mode=deck");
    await screen.findByText("Example Measure");
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");

    fireEvent.click(tab("Analytics"));
    await screen.findByRole("navigation", { name: "Analytics sections" });
    expect(seen.path).toBe("/explorer/analytics?open=Example%401.0.0");
    expect(tab("Analytics")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/explorer/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
  });
});
