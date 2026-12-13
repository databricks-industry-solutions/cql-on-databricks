// APP-LOGIC-VIEW — the left nav keeps the reader in the Code view.
//
// THE BUG THIS PINS. Every nav click wrote `view: "define"`, so picking a define while reading the CQL threw the
// reader back to the Specification. In the Code view a define is selected and marked there, and a heading lands
// on the measure's header; only the Specification's own nav clicks stay in the Specification.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { BrowserRouter, useLocation } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { MeasureWorkspace } from "./MeasureWorkspace.tsx";
import fixtures from "./__fixtures__/spec-model-elm.json";

const DEMO: Definition = {
  id: "Demo@1.0.0", name: "Demo", version: "1.0.0", location: "store:example.knowledge",
  title: "Demo Measure", src: "Measure · v1.0.0", cat: "measure", status: "pub", stat: "", statk: "", mine: false,
  meta: "", desc: "", source: fixtures.demo.source,
};

vi.mock("../library-client.ts", async (orig) => ({
  ...(await orig<typeof import("../library-client.ts")>()),
  fetchDefinitions: async () => [DEMO],
  fetchLibrarySource: async () => fixtures.demo.source,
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

// A real compile result, from the fixture the nav tests use, so the nav has its defines.
vi.mock("../authoring/diagnostics.ts", () => ({
  translate: async () => ({ ok: true, elm: fixtures.demo.elm, diagnostics: [],
    includes: [{ name: "Helpers", version: "1.0.0", source: fixtures.helpers.source, elm: fixtures.helpers.elm,
      ok: true, diagnostics: [] }] }),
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
      <MeasureWorkspace chrome={{ onToggleWelcome: vi.fn(), welcomeOpen: false, theme: "light", onThemeChange: vi.fn() }} />
    </BrowserRouter>);
  return seen;
}

describe("the nav in the Code view (APP-LOGIC-VIEW)", () => {
  it("selects and marks a define without leaving the Code view", async () => {
    const seen = renderWorkspace("/measures/cql?open=Demo%401.0.0");
    const demo = await screen.findByRole("region", { name: "Demo 1.0.0" });
    const nav = screen.getAllByRole("navigation", { name: "Navigator" })[0]!;
    const row = await within(nav).findByText("Has Screening");
    fireEvent.click(row);
    await waitFor(() => expect(seen.path).toContain("crit=Has+Screening"));
    expect(seen.path.startsWith("/measures/cql")).toBe(true);
    expect(screen.getByRole("tab", { name: "Code" })).toHaveAttribute("aria-selected", "true");
    await waitFor(() => expect(demo.querySelector(".mw-code-band")).not.toBeNull());
  });

  it("shows every included library on the same surface", async () => {
    renderWorkspace("/measures/cql?open=Demo%401.0.0");
    expect(await screen.findByRole("region", { name: "Helpers 1.0.0" })).toBeInTheDocument();
  });

  it("still moves a Specification reader within the Specification", async () => {
    const seen = renderWorkspace("/measures/define?open=Demo%401.0.0");
    const nav = (await screen.findAllByRole("navigation", { name: "Navigator" }))[0]!;
    fireEvent.click(await within(nav).findByText("Has Screening"));
    await waitFor(() => expect(seen.path).toContain("crit=Has+Screening"));
    expect(seen.path.startsWith("/measures/define")).toBe(true);
  });
});
