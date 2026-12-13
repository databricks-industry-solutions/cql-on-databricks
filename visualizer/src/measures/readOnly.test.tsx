// APP-READ-ONLY — the Visualizer edits nothing. A library from an environment's knowledge opens with no
// read-only banner and no offer to save a copy, because nothing anywhere in the Visualizer is editable; the CQL
// view shows the library's CQL as text, with no editor.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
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

// The compile is not under test: a failed one leaves the document empty, which is enough to read the chrome.
vi.mock("../authoring/diagnostics.ts", () => ({
  translate: async () => ({ ok: false, elm: "", diagnostics: ["not compiled in this test"] }),
}));

// This jsdom setup ships `localStorage` with no Storage API (see `Root.test.tsx`); the workspace keeps its
// last-opened measure and pane sizes there.
beforeEach(() => {
  const store = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v); },
    removeItem: (k: string) => { store.delete(k); },
  });
});
afterEach(() => vi.unstubAllGlobals());

function renderWorkspace(path = "/measures/define?open=Example%401.0.0") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <MeasureWorkspace chrome={{ onToggleWelcome: vi.fn(), welcomeOpen: false, theme: "light", onThemeChange: vi.fn() }} />
    </MemoryRouter>);
}

describe("the Visualizer edits nothing (APP-READ-ONLY)", () => {
  it("opens a library from an environment's knowledge with no read-only banner and no copy to save", async () => {
    const { container } = renderWorkspace();
    await screen.findByText("Example Measure");
    expect(container.querySelector(".mw-readonly")).toBeNull();
    expect(screen.queryByText(/read-only/i)).toBeNull();
    expect(screen.queryByText(/Save a copy/)).toBeNull();
    expect(container.querySelector(".mw-save-state")).toBeNull();
  });

  it("shows the CQL as text, with no editor", async () => {
    const { container } = renderWorkspace("/measures/cql?open=Example%401.0.0");
    await screen.findByRole("region", { name: "Example 1.0.0" });
    // The source arrives after the card, so wait for it rather than read it on the card's first render.
    await waitFor(() => expect(container.querySelector(".mw-code-src")?.textContent).toContain('define "Initial Population"'));
    expect(container.querySelector("textarea, .monaco-editor, [contenteditable='true']")).toBeNull();
    // APP-PANE-TABS — the Specification tab takes the reader back from the Code view.
    fireEvent.click(screen.getByRole("tab", { name: "Specification" }));
    expect(screen.queryByRole("region", { name: "Example 1.0.0" })).toBeNull();
  });
});
