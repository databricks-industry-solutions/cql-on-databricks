// APP-WELCOME / APP-URL-ROUTING (PROC-TDD) — the app frame's navigation invariants: the welcome page shows on
// first run and at /welcome, and every way out of it takes it down and marks it seen.
//
// The page is `position: fixed; inset: 0` at `z-index: 200`, which makes "did we navigate?" and "can the reader
// see it?" two different questions. An action that moved the app underneath the page would read as a dead
// button, so both halves are pinned here.

import { describe, it, expect, afterEach, beforeEach, vi } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { Root, WELCOME_SEEN_KEY } from "./Root.tsx";
import { MW_MODULES } from "./measures/model.ts";

// The frame fetches the catalog on mount; the navigation under test does not depend on it, and a real
// fetch in jsdom is an unhandled rejection rather than a test.
vi.mock("./library-client.ts", () => ({
  fetchDefinitions: async () => [],
  fetchLibrarySource: async () => "",
}));

// Same reasoning for the welcome page's workspace read (APP-WELCOME): it asks the BFF which workspace to link
// its notebooks into, and the navigation under test does not depend on the answer.
vi.mock("./workspace-client.ts", () => ({
  fetchWorkspaceHost: async () => "https://acme.cloud.databricks.com",
}));


// This jsdom setup ships `localStorage` as a bare `{}` with no Storage API (see `model.test.tsx`), so
// every read in `Root` throws and is swallowed — which means the first-run branch can never be exercised
// without a store. A real Map, not a mock: whether the welcome page is shown IS the thing under test.
let store: Map<string, string>;
beforeEach(() => {
  store = new Map();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => { store.set(k, v); },
    removeItem: (k: string) => { store.delete(k); },
  });
});
afterEach(() => vi.unstubAllGlobals());

function renderApp(path = "/measures") {
  return render(<MemoryRouter initialEntries={[path]}><Root /></MemoryRouter>);
}

/** Whether the one module's workspace is on screen: its bar, with no module label. */
function onWorkspace(container: HTMLElement): boolean {
  return container.querySelectorAll(".mw-bar").length === 1;
}

describe("Root — one module (VISUALIZER-ONE-MODULE)", () => {
  beforeEach(() => { store.set(WELCOME_SEEN_KEY, "1"); });

  it("has exactly one module, with no module label, no switcher and no Settings", () => {
    expect(MW_MODULES.map((m) => m.id)).toEqual(["measures"]);
    const { container } = renderApp();
    expect(onWorkspace(container)).toBe(true);
    expect(container.querySelector(".mw-crumb-btn")).toBeNull();
    expect(screen.queryByTitle("Switch module")).toBeNull();
    expect(screen.queryByRole("menu")).toBeNull();
    expect(screen.queryByRole("button", { name: "Settings" })).toBeNull();
  });

  it.each(["/scheduling", "/readiness", "/sharing", "/mapping", "/settings"])(
    "lands a removed screen's old URL %s on the one module", (path) => {
      const { container } = renderApp(path);
      expect(onWorkspace(container)).toBe(true);
    },
  );
});

describe("Root — the welcome page (APP-WELCOME)", () => {
  beforeEach(() => { store.delete(WELCOME_SEEN_KEY); });

  it("shows the welcome page on first run", () => {
    renderApp();
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
  });

  it("does not show it once seen, except at /welcome, where an install links (DEPLOY-FIRST-RUN)", () => {
    store.set(WELCOME_SEEN_KEY, "1");
    const { unmount } = renderApp();
    expect(screen.queryByRole("dialog", { name: "Welcome" })).toBeNull();
    unmount();
    renderApp("/welcome");
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
  });

  it("takes the page down when an Explore now opens the example", () => {
    renderApp();
    const welcome = screen.getByRole("dialog", { name: "Welcome" });
    fireEvent.click(within(welcome).getByRole("button", { name: /Read the example measure/ }));
    expect(screen.queryByRole("dialog", { name: "Welcome" })).toBeNull();
  });

  it("marks the page seen, so a dismissal survives a remount", () => {
    renderApp();
    fireEvent.click(screen.getByRole("button", { name: "Close welcome" }));
    expect(store.get(WELCOME_SEEN_KEY)).toBe("1");
  });

  it("reopens from the bar's welcome button", () => {
    store.set(WELCOME_SEEN_KEY, "1");
    renderApp();
    fireEvent.click(screen.getByRole("button", { name: "Welcome" }));
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
  });
});
