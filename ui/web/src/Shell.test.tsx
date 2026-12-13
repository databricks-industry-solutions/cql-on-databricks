// APP-UI-HOST, APP-UI-URLS, APP-WELCOME (PROC-TDD) — the UI App's shell: the URL's first segment names a UI, `/` opens
// the intro once and the home UI after, the bar's intro button toggles the intro, and a path that names no UI says so.
//
// The UIs here are stand-ins: the shell's whole claim is that it works for whatever `uis.json` lists.

import { describe, it, expect, afterEach, beforeEach, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter, useLocation } from "react-router-dom";
import type { UiModule, UiScreenProps } from "@cql-databricks/ui-kit/contract.ts";
import { TopBar } from "@cql-databricks/ui-kit/TopBar.tsx";
import type { ListedUi } from "virtual:cql-uis";
import { INTRO_SEEN_KEY, Shell } from "./Shell.tsx";

function Reader({ chrome }: UiScreenProps) {
  const loc = useLocation();
  return (
    <div className="mw">
      <TopBar {...chrome} />
      <p>reading {loc.pathname}{loc.search}</p>
    </div>
  );
}

function Tour({ chrome }: UiScreenProps) {
  return (
    <div role="dialog" aria-label="Welcome">
      <button onClick={chrome.intro?.onToggle}>Close welcome</button>
    </div>
  );
}

const UIS: ListedUi[] = [
  { id: "welcome", title: "Welcome", ui: { id: "welcome", Screen: Tour } satisfies UiModule },
  { id: "reader", title: "Reader", ui: { id: "reader", Screen: Reader } satisfies UiModule },
];

// This jsdom setup ships `localStorage` as a bare `{}` with no Storage API, so a real Map stands in: whether the intro
// is shown IS the thing under test.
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

function renderShell(path = "/", intro: string | null = "welcome") {
  return render(
    <MemoryRouter initialEntries={[path]}><Shell uis={UIS} home="reader" intro={intro} /></MemoryRouter>);
}

describe("the shell's routes (APP-UI-URLS)", () => {
  beforeEach(() => { store.set(INTRO_SEEN_KEY, "1"); });

  it("renders the UI the first segment names, for any path under it", () => {
    renderShell("/reader/define?open=X");
    expect(screen.getByText("reading /reader/define?open=X")).toBeTruthy();
  });

  it("opens the home UI at /, once the intro has been seen", () => {
    renderShell("/");
    expect(screen.getByText("reading /reader")).toBeTruthy();
  });

  it("says a path names no UI, and lists the ones there are, rather than opening one in its place", () => {
    renderShell("/measures/define");
    expect(screen.getByRole("alert").textContent).toContain("No page at /measures");
    expect(screen.getByRole("link", { name: "Reader" }).getAttribute("href")).toBe("/reader");
    expect(screen.queryByText(/^reading/)).toBeNull();
  });
});

describe("the intro (APP-WELCOME)", () => {
  it("opens at / on first run, and marks itself seen there", () => {
    renderShell("/");
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
    expect(store.get(INTRO_SEEN_KEY)).toBe("1");
  });

  it("opens at its own path whenever it is linked, where an install links (DEPLOY-FIRST-RUN)", () => {
    store.set(INTRO_SEEN_KEY, "1");
    renderShell("/welcome");
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
  });

  it("does not stand in front of a link to a UI on first run", () => {
    renderShell("/reader/define?open=X");
    expect(screen.getByText("reading /reader/define?open=X")).toBeTruthy();
    expect(screen.queryByRole("dialog", { name: "Welcome" })).toBeNull();
  });

  it("opens from the bar's button and closes back to where it was opened", () => {
    store.set(INTRO_SEEN_KEY, "1");
    renderShell("/reader/define?open=X");
    fireEvent.click(screen.getByRole("button", { name: "Welcome" }));
    expect(screen.getByRole("dialog", { name: "Welcome" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Close welcome" }));
    expect(screen.getByText("reading /reader/define?open=X")).toBeTruthy();
  });

  it("closes to the home UI when it was opened by a link", () => {
    renderShell("/welcome");
    fireEvent.click(screen.getByRole("button", { name: "Close welcome" }));
    expect(screen.getByText("reading /reader")).toBeTruthy();
  });

  it("draws no intro button when the deploy lists no intro", () => {
    renderShell("/reader", null);
    expect(screen.queryByRole("button", { name: "Welcome" })).toBeNull();
  });
});

describe("appearance has one owner (VISUALIZER-TOP-BAR)", () => {
  it("keeps the reader's choice in the one store", () => {
    store.set(INTRO_SEEN_KEY, "1");
    renderShell("/reader");
    fireEvent.click(screen.getByRole("button", { name: /Appearance: System/ }));
    expect(store.get("cql-databricks:theme")).toBe("light");
  });
});
