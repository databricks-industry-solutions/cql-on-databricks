// APP-UPDATE-MODE, DOC-ENVIRONMENT-PICKER — a measure starts processing on open: the default environment is
// computing and Automatic is on, so a measure with no results runs Compute missing in it. Neither choice is
// kept between opens, so a choice stored by an earlier version does not stop it.

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { setCurrentEnvironment } from "../environment.ts";
import { reportStaleSelection } from "../stale-selection.ts";
import { MeasureWorkspace } from "./MeasureWorkspace.tsx";

const CQL = `library Example version '1.0.0'\n\ndefine "Initial Population": true\n`;
const EXAMPLE: Definition = {
  id: "Example@1.0.0", name: "Example", version: "1.0.0", location: "store:example.knowledge", title: "Example One",
  src: "v1.0.0", cat: "measure", status: "pub", stat: "", statk: "", mine: false, meta: "", desc: "", source: CQL,
};

const { runMeasureStreaming, reopenResults, stopRun } = vi.hoisted(() => ({
  runMeasureStreaming: vi.fn(), reopenResults: vi.fn(), stopRun: vi.fn(),
}));

vi.mock("../library-client.ts", () => ({
  fetchDefinitions: async () => [EXAMPLE],
  fetchLibrarySource: async () => CQL,
  fetchCurrentVersion: async () => "1.0.0",
  fetchSpecification: async () => null,
  fetchDataRequirements: async () => [],
  fetchFolder: async () => ({ entries: [] }),
  fetchLocations: async () => ({ knowledge: { catalog: "k", schema: "knowledge" }, folders: [] }),
}));

vi.mock("../run-client.ts", () => ({
  fetchEnvironments: async () => [
    { name: "prod", default: true, catalogs: ["prod"] }, { name: "uat", default: false, catalogs: ["uat"] }],
  fetchWarehouses: async () => ({ warehouses: [], default: null }),
  reopenResults,
  runMeasureStreaming,
  stopRun,
}));

vi.mock("../authoring/diagnostics.ts", () => ({
  translate: async () => ({ ok: false, elm: "", diagnostics: ["not compiled in this test"] }),
}));

let store: Map<string, string>;
beforeEach(() => {
  store = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v); },
    removeItem: (k: string) => { store.delete(k); },
  });
  reopenResults.mockReset().mockResolvedValue({ found: false });
  runMeasureStreaming.mockReset().mockResolvedValue({ ok: false, error: "no runs in this test" });
  stopRun.mockReset().mockResolvedValue(true);
});
afterEach(() => { vi.unstubAllGlobals(); setCurrentEnvironment(null); });

function open() {
  const url = "/explorer/define?open=Example%401.0.0";
  window.history.replaceState(null, "", url);
  return render(
    <MemoryRouter initialEntries={[url]}>
      <MeasureWorkspace chrome={{ theme: "light", onThemeChange: vi.fn() }} />
    </MemoryRouter>);
}

describe("opening a measure (APP-UPDATE-MODE, DOC-ENVIRONMENT-PICKER)", () => {
  it("runs Compute missing in the default environment when there are no results", async () => {
    open();
    await waitFor(() => expect(runMeasureStreaming).toHaveBeenCalledTimes(1));
    const [source, options] = runMeasureStreaming.mock.calls[0]!;
    expect(source).toBe(CQL);
    expect(options).toMatchObject({ environment: "prod", trigger: "automatic", recompute: false });
  });

  it("selects the default environment and Automatic in the menu", async () => {
    open();
    await waitFor(() => expect(runMeasureStreaming).toHaveBeenCalled());
    fireEvent.click(screen.getByRole("button", { name: "Execution control" }));
    expect(screen.getByRole("button", { name: /^Environment:/ })).toHaveAccessibleName("Environment: prod");
    expect(screen.getByRole("menuitemcheckbox", { name: /Automatic/ })).toHaveAttribute("aria-checked", "true");
  });

  it("ignores a stored Manual or None from an earlier version", async () => {
    store.set("cql-databricks:compute", JSON.stringify({ computing: false, updateMode: "paused" }));
    open();
    await waitFor(() => expect(runMeasureStreaming).toHaveBeenCalledTimes(1));
    expect(JSON.parse(store.get("cql-databricks:compute")!)).not.toHaveProperty("updateMode");
    expect(JSON.parse(store.get("cql-databricks:compute")!)).not.toHaveProperty("computing");
  });

  it("does not compute when the measure already has results, and shows them", async () => {
    reopenResults.mockResolvedValue({ found: true, result: {
      ok: true, results: [], computedAt: "2026-10-10T14:56:00", draft: "d", resultSet: "r" } });
    open();
    await waitFor(() => expect(reopenResults).toHaveBeenCalled());
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent(/^Last Data Refresh: Oct 10/));
    expect(runMeasureStreaming).not.toHaveBeenCalled();
  });
});

describe("leaving a scope while its run computes (APP-RUN-STOP)", () => {
  it("stops the run, drops its stream and shows the new scope at once", async () => {
    let signal: AbortSignal | undefined;
    runMeasureStreaming.mockImplementationOnce((_cql: string, options: { signal: AbortSignal },
                                                onStage: (stage: unknown) => void) => {
      signal = options.signal;
      onStage({ stage: "executing", tasks: [{ taskKey: "a", status: "running" }] });
      return new Promise((_resolve, reject) => {
        options.signal.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")));
      });
    });
    open();
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent("Running: computing 0/1"));
    const [, options] = runMeasureStreaming.mock.calls[0]!;
    fireEvent.click(screen.getByRole("button", { name: "Execution control" }));
    fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
    fireEvent.click(within(screen.getByRole("listbox", { name: "Environment" })).getByRole("option", { name: /uat/ }));
    await waitFor(() => expect(stopRun).toHaveBeenCalledWith(options.stopKey));
    expect(signal?.aborted).toBe(true);
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).not.toHaveTextContent(/^Running/));
    // The new scope looks itself up, and with no results runs in it.
    await waitFor(() => expect(runMeasureStreaming).toHaveBeenCalledTimes(2));
    expect(runMeasureStreaming.mock.calls[1]![1]).toMatchObject({ environment: "uat" });
  });
});

describe("a selection a refresh replaced (RUN-CLIENT-REQUEST-REOPEN)", () => {
  const shown = (selection: string) => ({ found: true, result: {
    ok: true, results: [], computedAt: "2026-10-10T14:56:00", draft: "d", resultSet: { selection_id: selection } } });

  it("is looked up again once, for the calculation's current selection", async () => {
    reopenResults.mockResolvedValueOnce(shown("before-refresh")).mockResolvedValueOnce(shown("after-refresh"));
    open();
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent(/^Last Data Refresh/));
    act(() => { reportStaleSelection("before-refresh", "no matching completed result"); });
    await waitFor(() => expect(reopenResults).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent(/^Last Data Refresh/));
    // A late report about the selection no longer shown changes nothing.
    act(() => { reportStaleSelection("before-refresh", "no matching completed result"); });
    await new Promise((r) => setTimeout(r, 20));
    expect(reopenResults).toHaveBeenCalledTimes(2);
    expect(runMeasureStreaming).not.toHaveBeenCalled();
  });

  it("shows the server's reason when the same selection is stale again", async () => {
    reopenResults.mockResolvedValue(shown("still-stale"));
    open();
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent(/^Last Data Refresh/));
    act(() => { reportStaleSelection("still-stale", "no matching completed result"); });
    await waitFor(() => expect(reopenResults).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(document.querySelector(".mw-exec-live")).toHaveTextContent(/^Last Data Refresh/));
    act(() => { reportStaleSelection("still-stale", "no matching completed result"); });
    expect(await screen.findByText(/no matching completed result/)).toBeInTheDocument();
    expect(reopenResults).toHaveBeenCalledTimes(2);
  });
});

