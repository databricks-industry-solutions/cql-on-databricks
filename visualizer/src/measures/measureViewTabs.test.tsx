// APP-PANE-TABS / APP-URL-ROUTING — the Specification and Code tabs at the top of the canvas drive the view.
// The URL is the one source of the view, so a tab press changes what is shown and the address that shows it.
//
// THE BUG THESE PIN. The workspace read the view as `deepLink?.lens ?? urlView ?? "define"`. After a Welcome
// deep link ("Read the example measure", lens "define") the deep link stayed set, so the view stayed
// "define" whatever the URL said: a press on the Code tab changed the address and showed nothing. The
// last test here reproduces that flow.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { BrowserRouter, useLocation } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { MeasureWorkspace } from "./MeasureWorkspace.tsx";
import type { DeepLink } from "./model.ts";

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
function renderWorkspace(path: string, deepLink?: DeepLink) {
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
      <MeasureWorkspace deepLink={deepLink}
        chrome={{ onToggleWelcome: vi.fn(), welcomeOpen: false, theme: "light", onThemeChange: vi.fn() }} />
    </BrowserRouter>);
  return seen;
}

const tab = (name: string) => screen.getByRole("tab", { name });

describe("the Specification and Code tabs (APP-PANE-TABS)", () => {
  it("offers two tabs at the top of the canvas, and no CQL icon in the top bar", async () => {
    renderWorkspace("/measures/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const tabs = screen.getByRole("tablist", { name: "Measure views" });
    expect(within(tabs).getAllByRole("tab").map((t) => t.textContent)).toEqual(["Specification", "Code"]);
    expect(screen.queryByRole("button", { name: "CQL" })).toBeNull();
  });

  it("selects the tab the URL names: Specification at /measures/define, Code at /measures/cql", async () => {
    renderWorkspace("/measures/cql?open=Example%401.0.0");
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "false");
    expect(tab("Code")).toHaveAttribute("aria-controls", "mw-view-panel");
  });

  it("switches the view and the URL when a tab is pressed", async () => {
    const seen = renderWorkspace("/measures/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/measures/cql?open=Example%401.0.0");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/measures/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
    expect(screen.queryByRole("region", { name: "Example 1.0.0" })).toBeNull();
  });

  it("moves between the tabs with the arrow keys, as a tablist does", async () => {
    const seen = renderWorkspace("/measures/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    fireEvent.keyDown(tab("Specification"), { key: "ArrowRight" });
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toContain("/measures/cql");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");
  });
});

describe("the bar is the same in both views (VISUALIZER-TOP-BAR, APP-STABLE-LAYOUT, SPEC-CQL-FOLD-ALL)", () => {
  // THE BUG THIS PINS. Expand or Collapse all CQL sat in the bar's centre only while the Specification was the
  // view. The centre is centred and sized to its content, so a press on Code made it 42px narrower and slid
  // every centre control 21px. The button now lives on the Specification itself.
  const centre = () => {
    const zone = document.querySelector(".mw-bz-center")!;
    return [...zone.querySelectorAll("button, [role=tab]")].map((b) =>
      b.getAttribute("aria-label") ?? b.getAttribute("title") ?? b.textContent?.trim() ?? "");
  };

  it("holds the same controls in Specification and Code, and no fold button", async () => {
    renderWorkspace("/measures/define?open=Example%401.0.0");
    await screen.findByText("Example Measure");
    const inSpec = centre();
    expect(inSpec.length).toBeGreaterThan(0);
    expect(inSpec).not.toContain("Expand all CQL");
    expect(inSpec).not.toContain("Collapse all CQL");

    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(centre()).toEqual(inSpec);
  });
});

describe("a deep link does not pin the view (APP-URL-ROUTING)", () => {
  it("lets a tab change the view after the Welcome deep link has been applied", async () => {
    // The Welcome dialog's "Read the example measure": an open artifact at the Specification.
    const seen = renderWorkspace("/measures", { openId: "Example@1.0.0", lens: "define" });
    await screen.findByText("Example Measure");
    expect(seen.path).toBe("/measures/define?open=Example%401.0.0");

    fireEvent.click(tab("Code"));
    await screen.findByRole("region", { name: "Example 1.0.0" });
    expect(seen.path).toBe("/measures/cql?open=Example%401.0.0");
    expect(tab("Code")).toHaveAttribute("aria-selected", "true");

    fireEvent.click(tab("Specification"));
    expect(seen.path).toBe("/measures/define?open=Example%401.0.0");
    expect(tab("Specification")).toHaveAttribute("aria-selected", "true");
  });
});
