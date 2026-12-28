// APP-EXPLORER-HOST, APP-MODULE-URLS, APP-WELCOME (PROC-TDD) — the Explorer's shell: the URL's first segment names a module, `/`
// opens the intro once and the home module after, the bar's intro button toggles the intro, and a path that names no
// module says so.
//
// The modules here are stand-ins: the shell's whole claim is that it works for whatever list it is given.

import { describe, it, expect, afterEach, beforeEach, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter, useLocation } from "react-router-dom";
import type { Module, ScreenProps } from "../kit/contract.ts";
import { TopBar } from "../kit/TopBar.tsx";
import { INTRO_SEEN_KEY, Shell } from "./Shell.tsx";

function Reader({ chrome }: ScreenProps) {
  const loc = useLocation();
  return (
    <div className="mw">
      <TopBar {...chrome} />
      <p>reading {loc.pathname}{loc.search}</p>
    </div>
  );
}

function Tour({ chrome }: ScreenProps) {
  return (
    <div role="dialog" aria-label="Welcome">
      <button onClick={chrome.intro?.onToggle}>Close welcome</button>
    </div>
  );
}

const MODULES: Module[] = [
  { id: "welcome", title: "Welcome", Screen: Tour },
  { id: "reader", title: "Reader", Screen: Reader },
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
    <MemoryRouter initialEntries={[path]}><Shell modules={MODULES} home="reader" intro={intro} /></MemoryRouter>);
}

describe("the shell's routes (APP-MODULE-URLS)", () => {
  beforeEach(() => { store.set(INTRO_SEEN_KEY, "1"); });

  it("renders the module the first segment names, for any path under it", () => {
    renderShell("/reader/define?open=X");
    expect(screen.getByText("reading /reader/define?open=X")).toBeTruthy();
  });

  it("opens the home module at /, once the intro has been seen", () => {
    renderShell("/");
    expect(screen.getByText("reading /reader")).toBeTruthy();
  });

  it("says a path names no module, and lists the ones there are, rather than opening one in its place", () => {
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

  it("does not stand in front of a link to a module on first run", () => {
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

  it("closes to the home module when it was opened by a link", () => {
    renderShell("/welcome");
    fireEvent.click(screen.getByRole("button", { name: "Close welcome" }));
    expect(screen.getByText("reading /reader")).toBeTruthy();
  });

  it("draws no intro button when the shell lists no intro", () => {
    renderShell("/reader", null);
    expect(screen.queryByRole("button", { name: "Welcome" })).toBeNull();
  });
});

describe("appearance has one owner (EXPLORER-TOP-BAR)", () => {
  it("keeps the reader's choice in the one store", () => {
    store.set(INTRO_SEEN_KEY, "1");
    renderShell("/reader");
    fireEvent.click(screen.getByRole("button", { name: /Appearance: System/ }));
    expect(store.get("cql-databricks:theme")).toBe("light");
  });
});
