// APP-WELCOME (PROC-TDD) — the welcome page walks the launch story one step at a time, and every step ends in a
// real place in the product: the example measure, or a published notebook (SVC-EXAMPLE-NOTEBOOKS).

import { readdirSync, readFileSync } from "node:fs";
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { Welcome } from "./Welcome.tsx";
import { WELCOME_STEPS, exampleUrl } from "./steps.ts";

const host = vi.hoisted(() => ({ resolve: async () => "https://acme.cloud.databricks.com" }));
vi.mock("@cql-databricks/ui-kit/workspace-client.ts", () => ({ fetchWorkspaceHost: () => host.resolve() }));

function renderWelcome(onClose = vi.fn()) {
  render(<MemoryRouter><Welcome onClose={onClose} /></MemoryRouter>);
  return { onClose };
}

beforeEach(() => { host.resolve = async () => "https://acme.cloud.databricks.com"; });
afterEach(() => vi.restoreAllMocks());

describe("Welcome — the steps (APP-WELCOME)", () => {
  it("gives every step its own id, a figure that exists, and at least one way out", () => {
    const ids = WELCOME_STEPS.map((s) => s.id);
    expect(new Set(ids).size).toBe(ids.length);
    const figures = readdirSync("src/figures");
    for (const s of WELCOME_STEPS) {
      expect(figures).toContain(s.figure.file);
      expect(s.explore.length).toBeGreaterThan(0);
    }
  });

  it("links only to notebooks the deploy publishes", () => {
    const published = readdirSync("../examples").map((f) => f.replace(/\.(ipynb|py)$/, ""));
    for (const s of WELCOME_STEPS) {
      for (const x of s.explore) {
        if ("notebook" in x) expect(published).toContain(x.notebook.split("/").pop());
      }
    }
  });

  it("shows one tab per step and moves between them with Next and Back", () => {
    renderWelcome();
    expect(screen.getAllByRole("tab")).toHaveLength(WELCOME_STEPS.length);
    expect(screen.getByRole("heading", { level: 2 }).textContent).toBe(WELCOME_STEPS[0]!.title);
    fireEvent.click(screen.getByRole("button", { name: /Next/ }));
    expect(screen.getByRole("heading", { level: 2 }).textContent).toBe(WELCOME_STEPS[1]!.title);
    fireEvent.click(screen.getByRole("button", { name: /Back/ }));
    expect(screen.getByRole("heading", { level: 2 }).textContent).toBe(WELCOME_STEPS[0]!.title);
  });

  it("jumps to a step from its tab, and the last step closes into the product", () => {
    const { onClose } = renderWelcome();
    const last = WELCOME_STEPS[WELCOME_STEPS.length - 1]!;
    fireEvent.click(screen.getByRole("tab", { name: new RegExp(last.tab) }));
    expect(screen.getByRole("tab", { name: new RegExp(last.tab) }).getAttribute("aria-selected")).toBe("true");
    fireEvent.click(screen.getByRole("button", { name: "Start exploring" }));
    expect(onClose).toHaveBeenCalled();
  });

  it("links to the example measure in the step's view and mode, by the Specification Explorer's URL (APP-UI-LINKS)", () => {
    renderWelcome();
    expect(screen.getByRole("link", { name: /Read the example measure/ }).getAttribute("href"))
      .toBe("/explorer/define?mode=static");
    expect(exampleUrl({ view: "define", mode: "deck" })).toBe("/explorer/define?mode=deck");
  });
});

describe("Welcome — the published notebooks (SVC-EXAMPLE-NOTEBOOKS)", () => {
  it("links a notebook under the workspace host the BFF reports, in a new tab", async () => {
    renderWelcome();
    const link = await screen.findByRole("link", { name: /Learn the language/ });
    expect(link.getAttribute("href"))
      .toBe("https://acme.cloud.databricks.com/#workspace/Shared/cql_databricks/examples/02_cql_language_tour");
    expect(link.getAttribute("target")).toBe("_blank");
  });

  it("states the notebook's path instead of a link when no workspace host resolves", async () => {
    vi.spyOn(console, "warn").mockImplementation(() => {});
    host.resolve = async () => { throw new Error("workspace host failed: 503"); };
    renderWelcome();
    await waitFor(() => expect(console.warn).toHaveBeenCalled());
    expect(screen.queryByRole("link", { name: /Learn the language/ })).toBeNull();
    expect(screen.getByText(/02_cql_language_tour/)).toBeTruthy();
  });
});

describe("Welcome — buttons out-specify the app-wide reset (APP-WELCOME)", () => {
  // The kit's `chrome.css` resets `.mw button` at (0,1,1). A bare class at (0,1,0) loses its fill and border, so every rule
  // that styles a welcome control must carry the `.mw` qualifier.
  const css = readFileSync("src/welcome.css", "utf8");
  it.each(["mw-welcome-primary", "mw-welcome-ghost", "mw-welcome-close", "mw-welcome-tab"])("%s is qualified", (cls) => {
    const selectors = [...css.matchAll(new RegExp(`^([^\\n{]*\\.${cls}(?![\\w-])[^\\n{]*)\\{`, "gm"))].map((m) => m[1]!.trim());
    expect(selectors.length).toBeGreaterThan(0);
    expect(selectors.filter((s) => !s.startsWith(".mw "))).toEqual([]);
  });
});
