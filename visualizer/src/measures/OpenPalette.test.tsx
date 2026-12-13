// APP-OPEN-PALETTE, DOC-OPEN-SAVE, RUN-ADDRESS-LOCATION, APP-READ-ONLY — the Open palette: one search-first dialog that
// opens every library, from the environment's knowledge, a store or a workspace folder.
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Definition } from "../catalog.ts";
import { OpenControl, compareVersions, isOpenShortcut, loadRecent, locationLabel, recordRecent } from "./OpenPalette.tsx";

const def = (name: string, over: Partial<Definition> = {}): Definition => ({
  id: `${name}@${over.version ?? "1.0.0"}`, name, version: "1.0.0", location: "store:k.measures", title: `${name} title`,
  cat: "measure", src: "Measure · v1.0.0", status: "pub", stat: "", statk: "", mine: false, meta: "", desc: "",
  ...over,
});

const HYPERTENSION = def("Hypertension", { title: "Hypertension: blood pressure below 140/90", desc: "Adults with hypertension." });
const DIABETES = def("Diabetes", { title: "Diabetes: HbA1c above 9%", desc: "Adults with diabetes." });
const FLU = def("Flu", { title: "Adults vaccinated against influenza", desc: "Flu season visits." });
const SCREENING_2 = def("Screening", { version: "2.0.0", id: "Screening@2.0.0", title: "Colorectal screening" });
const SCREENING_1 = def("Screening", { version: "1.0.0", id: "Screening@1.0.0", title: "Colorectal screening" });
const COMMON = def("MeasureCommon", { cat: "lib", title: undefined, src: "Shared library · v1.0.0" });
const ALL = [HYPERTENSION, DIABETES, FLU, SCREENING_1, SCREENING_2, COMMON];

const FOLDER = "/Workspace/Users/a@example.org/ExamplePackage";
const HOME = "/Workspace/Users/a@example.org";

function serve(routes: Record<string, unknown>) {
  const fetchMock = vi.fn(async (url: string) => {
    const body = routes[url];
    if (body === undefined) return new Response(JSON.stringify({ error: `no route ${url}` }), { status: 404 });
    return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
  });
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function control(over: Partial<Parameters<typeof OpenControl>[0]> = {}) {
  const onOpen = vi.fn();
  const onOpenPage = vi.fn();
  const onBack = vi.fn();
  const utils = render(<OpenControl definition={HYPERTENSION} definitions={ALL} at={null} environment="default"
    onOpen={onOpen} onOpenPage={onOpenPage} onBack={onBack} {...over} />);
  return { onOpen, onOpenPage, onBack, ...utils };
}

/** The quick switcher opens from the OS shortcut; the tests run as Windows unless one says otherwise. */
const openPalette = () => fireEvent.keyDown(window, { key: "k", ctrlKey: true });
const search = () => screen.getByRole("combobox", { name: "Search measures and libraries" });
const options = () => screen.getAllByRole("option").filter((o) => o.closest("[aria-label='Libraries']"));
const groupOf = (label: RegExp) => within(screen.getByRole("group", { name: label }));

// This jsdom setup ships `localStorage` without the Storage API (see `Root.test.tsx`), so each test gets its own.
beforeEach(() => {
  vi.spyOn(navigator, "platform", "get").mockReturnValue("Win32");
  const held = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => held.get(k) ?? null,
    setItem: (k: string, v: string) => { held.set(k, v); },
    removeItem: (k: string) => { held.delete(k); },
  });
});
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe("opening the palette (APP-OPEN-PALETTE)", () => {
  it("opens from the OS shortcut as a dialog with the search focused", () => {
    control();
    openPalette();
    expect(screen.getByRole("dialog", { name: "Open" })).toBeInTheDocument();
    expect(search()).toHaveFocus();
  });

  it("opens and closes with the OS's shortcut: Cmd+K on macOS, Ctrl+K elsewhere", () => {
    vi.spyOn(navigator, "platform", "get").mockReturnValue("MacIntel");
    control();
    fireEvent.keyDown(window, { key: "k", ctrlKey: true });
    expect(screen.queryByRole("dialog")).toBeNull();
    fireEvent.keyDown(window, { key: "k", metaKey: true });
    expect(screen.getByRole("dialog", { name: "Open" })).toBeInTheDocument();
    expect(search()).toHaveFocus();
    fireEvent.keyDown(window, { key: "k", metaKey: true });
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("matches the shortcut per OS, with no other modifier", () => {
    const k = { key: "k", metaKey: false, ctrlKey: false, altKey: false, shiftKey: false };
    expect(isOpenShortcut({ ...k, metaKey: true }, true)).toBe(true);
    expect(isOpenShortcut({ ...k, ctrlKey: true }, true)).toBe(false);
    expect(isOpenShortcut({ ...k, ctrlKey: true }, false)).toBe(true);
    expect(isOpenShortcut({ ...k, key: "K", ctrlKey: true }, false)).toBe(true);
    expect(isOpenShortcut({ ...k, metaKey: true }, false)).toBe(false);
    expect(isOpenShortcut({ ...k, ctrlKey: true, shiftKey: true }, false)).toBe(false);
  });

  it("names the OS's shortcut on the Open button", () => {
    control({ definition: null, definitions: [] });
    expect(screen.getByRole("button", { name: "Open" })).toHaveAttribute("title", expect.stringContaining("Ctrl K"));
  });

  it("opens with nothing open, so an empty location is not a dead end", () => {
    control({ definition: null, definitions: [] });
    openPalette();
    expect(screen.getByRole("dialog", { name: "Open" })).toBeInTheDocument();
    expect(screen.getByText("This location holds no libraries.")).toBeInTheDocument();
  });

  it("closes on Escape and returns focus to where it was", () => {
    control();
    screen.getByRole("button", { name: "Open" }).focus();
    openPalette();
    fireEvent.keyDown(search(), { key: "Escape" });
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(screen.getByRole("button", { name: "Open" })).toHaveFocus();
  });

  it("goes to the Open page from Browse all (APP-HOME)", () => {
    const { onOpenPage } = control();
    openPalette();
    fireEvent.click(screen.getByRole("button", { name: /Browse all/ }));
    expect(onOpenPage).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("names the environment it reads, never 'All tagged stores'", () => {
    control({ environment: "uat" });
    openPalette();
    expect(screen.getByRole("button", { name: /uat environment/ })).toBeInTheDocument();
    expect(screen.getByText(/Reads uat knowledge, as you/)).toBeInTheDocument();
    expect(screen.queryByText(/tagged stores/)).toBeNull();
    expect(locationLabel(null, "uat")).toBe("uat environment");
    expect(locationLabel("store:k.measures")).toBe("k.measures");
    expect(locationLabel(`folder:${FOLDER}`)).toBe("ExamplePackage");
  });
});

describe("the list (APP-OPEN-PALETTE)", () => {
  it("lists the open library once, marked, with each row's description and version", () => {
    control();
    openPalette();
    const open = options().filter((o) => o.classList.contains("active"));
    expect(open).toHaveLength(1);
    expect(open[0]).toHaveTextContent("Hypertension: blood pressure below 140/90");
    expect(open[0]).toHaveTextContent("Adults with hypertension.");
    expect(open[0]).toHaveTextContent("v1.0.0");
    expect(within(open[0]!).getByText("open")).toBeInTheDocument();
  });

  it("matches a query against the description, and says when nothing matches", () => {
    control();
    openPalette();
    fireEvent.change(search(), { target: { value: "flu season" } });
    expect(options().map((o) => o.textContent)).toEqual([expect.stringContaining("Adults vaccinated against influenza")]);
    fireEvent.change(search(), { target: { value: "zzz" } });
    expect(screen.getByText("Nothing matches.")).toBeInTheDocument();
  });

  it("ranks a title match above a description-only match, and marks it", () => {
    control({ definitions: [def("A", { title: "Visits", desc: "Diabetes visits" }), DIABETES] });
    openPalette();
    fireEvent.change(search(), { target: { value: "diabetes" } });
    const rows = options();
    expect(rows[0]).toHaveTextContent("Diabetes: HbA1c above 9%");
    expect(rows[0]?.querySelector("mark")?.textContent).toBe("Diabetes");
    expect(rows[1]).toHaveTextContent("Visits");
  });

  it("folds older versions under the newest and unfolds them on request", () => {
    const { onOpen } = control();
    openPalette();
    const rows = groupOf(/Measures/);
    expect(rows.getAllByText("Colorectal screening")).toHaveLength(1);
    expect(rows.getByRole("option", { name: /Colorectal screening/ })).toHaveTextContent("v2.0.0");
    fireEvent.click(rows.getByRole("button", { name: "+1 older" }));
    const versions = rows.getAllByRole("option", { name: /Colorectal screening/ });
    expect(versions.map((o) => o.querySelector(".meta")?.textContent)).toEqual(["v2.0.0", "v1.0.0"]);
    fireEvent.click(versions[1]!);
    expect(onOpen).toHaveBeenCalledWith(null, "Screening@1.0.0");
  });

  it("filters by kind, with counts", () => {
    control();
    openPalette();
    expect(screen.getByRole("button", { name: "Measures4" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Libraries1" }));
    expect(options().map((o) => o.textContent)).toEqual([expect.stringContaining("MeasureCommon")]);
  });

  it("moves with the arrow keys and opens with Enter", () => {
    const { onOpen } = control();
    openPalette();
    fireEvent.keyDown(search(), { key: "ArrowDown" });
    const active = search().getAttribute("aria-activedescendant");
    expect(document.getElementById(active!)).toHaveTextContent("Diabetes: HbA1c above 9%");
    fireEvent.keyDown(search(), { key: "Enter" });
    expect(onOpen).toHaveBeenCalledWith(null, "Diabetes@1.0.0");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("offers no file actions: it opens, and never creates, copies or saves (APP-READ-ONLY)", () => {
    control();
    openPalette();
    for (const label of [/New measure/, /New library/, /Import/, /Save as/, /Publish/]) {
      expect(screen.queryByRole("button", { name: label })).toBeNull();
    }
  });
});

describe("the bar's left zone (APP-HOME, APP-DEP-NAV, VISUALIZER-TOP-BAR)", () => {
  it("leads with the Open button, then names the open measure as where the reader is", () => {
    const { onOpenPage } = control();
    const open = screen.getByRole("button", { name: "Open" });
    expect(open).toHaveAttribute("aria-pressed", "false");
    const here = screen.getByText("Hypertension: blood pressure below 140/90").closest("[aria-current='page']");
    expect(here).toHaveTextContent("Measure · v1.0.0");
    // The title is a label, not a menu.
    expect(screen.queryByRole("button", { name: /Hypertension/ })).toBeNull();
    fireEvent.click(open);
    expect(onOpenPage).toHaveBeenCalledTimes(1);
  });

  it("on the Open page, presses Open and makes the measure the way back", () => {
    const { onBack } = control({ onPage: true });
    expect(screen.getByRole("button", { name: "Open" })).toHaveAttribute("aria-pressed", "true");
    fireEvent.click(screen.getByRole("button", { name: /Hypertension: blood pressure/ }));
    expect(onBack).toHaveBeenCalledTimes(1);
  });

  it("extends the breadcrumb with an included library, with no separate Back button", () => {
    const { onBack } = control({ dep: { name: "MeasureCommon" } });
    expect(screen.getByText("MeasureCommon").closest("[aria-current='page']")).toHaveTextContent("Included library");
    expect(screen.queryByRole("button", { name: /^Back$/ })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /Hypertension: blood pressure/ }));
    expect(onBack).toHaveBeenCalledTimes(1);
  });

  it("shows only the Open button with nothing open", () => {
    control({ definition: null, definitions: [] });
    expect(screen.getByRole("navigation", { name: "Location" }).textContent).toBe("Open");
  });
});

describe("Recent (APP-OPEN-PALETTE)", () => {
  it("keeps each library with its location and reopens that copy", () => {
    recordRecent({ id: "Measure@1.0.0", at: `folder:${FOLDER}`, title: "Folder measure", cat: "measure" });
    const { onOpen } = control();
    openPalette();
    const recent = groupOf(/Recent/).getByRole("option", { name: /Folder measure/ });
    expect(recent).toHaveTextContent("ExamplePackage");
    fireEvent.click(recent);
    expect(onOpen).toHaveBeenCalledWith(`folder:${FOLDER}`, "Measure@1.0.0");
  });

  it("records what is open, and leaves the open library out of Recent", () => {
    control({ at: "store:k.measures" });
    expect(loadRecent()[0]).toEqual({ id: HYPERTENSION.id, at: "store:k.measures", title: HYPERTENSION.title, cat: "measure" });
    openPalette();
    expect(screen.queryByRole("group", { name: /Recent/ })).toBeNull();
  });

  it("drops entries in the old id-only format", () => {
    localStorage.setItem("cql-databricks:recent", JSON.stringify(["Old@1.0.0"]));
    expect(loadRecent()).toEqual([]);
  });
});

describe("sources (DOC-OPEN-SAVE, RUN-ADDRESS-LOCATION)", () => {
  const LOCATIONS = {
    stores: [{ location: "store:k.measures", catalog: "k", schema: "measures" }],
    folders: [{ location: `folder:${HOME}`, label: "My folder" }],
  };
  const library = { id: { name: "Measure", version: "1.0.0" }, location: `folder:${FOLDER}`, kind: "measure",
    status: "draft", title: "Folder measure", metadata: { description: "A package measure.", tags: [], author: "" }, updated: "" };

  it("browses a store without navigating, then opens a library at the store", async () => {
    serve({
      "/api/locations": LOCATIONS,
      "/api/libraries/discover?location=store%3Ak.measures": [{ ...library, location: "store:k.measures", title: "Store measure" }],
    });
    const { onOpen } = control();
    openPalette();
    fireEvent.click(screen.getByRole("button", { name: /default environment/ }));
    fireEvent.click(await screen.findByRole("option", { name: /k\.measures/ }));
    expect(onOpen).not.toHaveBeenCalled();
    fireEvent.click(await screen.findByRole("option", { name: /Store measure/ }));
    expect(onOpen).toHaveBeenCalledWith("store:k.measures", "Measure@1.0.0");
  });

  it("browses a folder one level at a time and opens a library at that folder", async () => {
    serve({
      "/api/locations": LOCATIONS,
      [`/api/folders?path=${encodeURIComponent(HOME)}`]: {
        path: HOME, location: `folder:${HOME}`, folders: [{ name: "ExamplePackage", path: FOLDER }], libraries: [] },
      [`/api/folders?path=${encodeURIComponent(FOLDER)}`]: {
        path: FOLDER, location: `folder:${FOLDER}`, folders: [], libraries: [library] },
    });
    const { onOpen } = control();
    openPalette();
    fireEvent.click(screen.getByRole("button", { name: /default environment/ }));
    fireEvent.click(await screen.findByRole("option", { name: /My folder/ }));
    fireEvent.click(await screen.findByRole("option", { name: /ExamplePackage/ }));
    expect(await screen.findByRole("navigation", { name: "Folder" })).toHaveTextContent("ExamplePackage");
    const row = await screen.findByRole("option", { name: /Folder measure/ });
    expect(row).toHaveTextContent("A package measure.");
    fireEvent.click(row);
    await waitFor(() => expect(onOpen).toHaveBeenCalledWith(`folder:${FOLDER}`, "Measure@1.0.0"));
  });

  it("shows a failed read, and never an empty list in its place (KNOWLEDGE-FAIL-LOUD)", async () => {
    // A store no other test reads, so no cached answer stands in for the failure.
    serve({ "/api/locations": { ...LOCATIONS, stores: [{ location: "store:k.broken", catalog: "k", schema: "broken" }] } });
    control();
    openPalette();
    fireEvent.click(screen.getByRole("button", { name: /default environment/ }));
    fireEvent.click(await screen.findByRole("option", { name: /k\.broken/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent(/library discover failed: 404/);
  });
});

describe("compareVersions", () => {
  it("orders versions newest first, numerically", () => {
    expect(["1.0.0", "10.0.0", "2.1.0"].sort(compareVersions)).toEqual(["10.0.0", "2.1.0", "1.0.0"]);
  });
});
