// APP-HOME, DOC-OPEN-SAVE, APP-READ-ONLY — the Open page: every measure of a source as a card, libraries as a compact
// list, the same sources and Recent as the quick switcher, and opening as the only action.
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Definition } from "../catalog.ts";
import { matchSnippet, OpenPage } from "./OpenPage.tsx";
import { recordRecent } from "./openSource.tsx";

const def = (name: string, over: Partial<Definition> = {}): Definition => ({
  id: `${name}@${over.version ?? "1.0.0"}`, name, version: "1.0.0", location: "store:k.measures", title: `${name} title`,
  cat: "measure", src: "Measure · v1.0.0", model: "QI-Core", status: "pub", stat: "", statk: "", mine: false, meta: "",
  desc: "", ...over,
});

const HYPERTENSION = def("Hypertension", { title: "Hypertension: blood pressure below 140/90", desc: "Adults with hypertension.",
  facts: { scoring: "proportion", improvement: "increase", subject: "Patient", basis: "boolean", strata: 0,
           libraries: 3, definitions: 13 } });
const DIABETES = def("Diabetes", { title: "Diabetes: HbA1c above 9%", desc: "Adults with diabetes.",
  facts: { scoring: "ratio", improvement: "decrease", subject: "Patient", basis: "Encounter", strata: 1,
           libraries: 1, definitions: 1 } });
const SCREENING_2 = def("Screening", { version: "2.0.0", id: "Screening@2.0.0", title: "Colorectal screening" });
const SCREENING_1 = def("Screening", { version: "1.0.0", id: "Screening@1.0.0", title: "Colorectal screening" });
const COMMON = def("MeasureCommon", { cat: "lib", title: undefined, src: "Shared library · v1.0.0", model: undefined });
const ALL = [HYPERTENSION, DIABETES, SCREENING_1, SCREENING_2, COMMON];
const HOME = "/Workspace/Users/a@example.org";
const FOLDER = `${HOME}/ExamplePackage`;

function page(over: Partial<Parameters<typeof OpenPage>[0]> = {}) {
  const onOpen = vi.fn();
  const onClose = vi.fn();
  render(<OpenPage at={null} environment="default" definitions={ALL} openId={HYPERTENSION.id} onOpen={onOpen}
    onClose={onClose} {...over} />);
  return { onOpen, onClose };
}

const cards = () => screen.getAllByRole("article");
const card = (title: RegExp) => cards().find((c) => title.test(c.textContent ?? ""))!;

function serve(routes: Record<string, unknown>) {
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    const body = routes[url];
    if (body === undefined) return new Response(JSON.stringify({ error: `no route ${url}` }), { status: 404 });
    return new Response(JSON.stringify(body), { status: 200, headers: { "content-type": "application/json" } });
  }));
}

beforeEach(() => {
  const held = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (k: string) => held.get(k) ?? null,
    setItem: (k: string, v: string) => { held.set(k, v); },
    removeItem: (k: string) => { held.delete(k); },
  });
});
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe("the Open page (APP-HOME)", () => {
  it("puts the search first, focused", () => {
    page();
    expect(screen.getByRole("heading", { name: "Open a measure" })).toBeInTheDocument();
    expect(screen.getByRole("textbox", { name: "Search measures and libraries" })).toHaveFocus();
  });

  it("shows each measure as a card with its description, CQL name, version and model", () => {
    page();
    expect(cards()).toHaveLength(3);
    const h = card(/Hypertension/);
    expect(h).toHaveTextContent("Adults with hypertension.");
    expect(h).toHaveTextContent("Hypertension");
    expect(h).toHaveTextContent("v1.0.0");
    expect(h).toHaveTextContent("QI-Core");
  });

  it("shows a measure's chips and size from its Measure facts (BIND-DISCOVER-MEASURE-FACTS)", () => {
    page();
    const chips = (c: HTMLElement) => [...c.querySelectorAll(".chip")].map((e) => e.textContent);
    expect(chips(card(/Hypertension/))).toEqual(["Proportion", "Higher is better", "Per patient", "QI-Core"]);
    expect(card(/Hypertension/).querySelector(".size")).toHaveTextContent("3 libraries · 13 definitions");
    expect(chips(card(/Diabetes/))).toEqual(["Ratio", "Lower is better", "Per encounter", "QI-Core"]);
    expect(card(/Diabetes/).querySelector(".size")).toHaveTextContent("1 library · 1 definition · 1 stratum");
  });

  it("shows no chip for a fact the Measure does not declare, and no size without facts", () => {
    const bare = def("Bare", { title: "Bare measure", model: undefined,
      facts: { scoring: null, improvement: null, subject: null, basis: "boolean", strata: 0, libraries: 1, definitions: 2 } });
    page({ definitions: [bare, SCREENING_2] });
    expect(card(/Bare measure/).querySelector(".chips")).toBeNull();
    expect(card(/Bare measure/).querySelector(".size")).toHaveTextContent("1 library · 2 definitions");
    expect(card(/Colorectal/).querySelector(".size")).toBeNull();
    expect([...card(/Colorectal/).querySelectorAll(".chip")].map((e) => e.textContent)).toEqual(["QI-Core"]);
  });

  it("marks the open measure, once", () => {
    page();
    expect(cards().filter((c) => c.classList.contains("active"))).toEqual([card(/Hypertension/)]);
    expect(within(card(/Hypertension/)).getByText("open")).toBeInTheDocument();
  });

  it("opens the newest version from the card, and an older one from its own button", () => {
    const { onOpen } = page();
    const s = card(/Colorectal screening/);
    expect(s).toHaveTextContent("v2.0.0");
    fireEvent.click(within(s).getByRole("button", { name: /Colorectal screening/ }));
    expect(onOpen).toHaveBeenLastCalledWith(null, "Screening@2.0.0");
    fireEvent.click(within(s).getByRole("button", { name: "v1.0.0" }));
    expect(onOpen).toHaveBeenLastCalledWith(null, "Screening@1.0.0");
  });

  it("lists libraries compactly under the measures", () => {
    const { onOpen } = page();
    const libs = screen.getByRole("region", { name: "Libraries · 1" });
    fireEvent.click(within(libs).getByRole("button", { name: /MeasureCommon/ }));
    expect(onOpen).toHaveBeenCalledWith(null, "MeasureCommon@1.0.0");
  });

  it("filters by the query and by kind, and Enter opens the first match", () => {
    const { onOpen } = page();
    const q = screen.getByRole("textbox", { name: "Search measures and libraries" });
    fireEvent.change(q, { target: { value: "diabetes" } });
    expect(cards()).toHaveLength(1);
    fireEvent.keyDown(q, { key: "Enter" });
    expect(onOpen).toHaveBeenCalledWith(null, "Diabetes@1.0.0");
    fireEvent.change(q, { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: "Libraries1" }));
    expect(screen.queryAllByRole("article")).toHaveLength(0);
  });

  it("says when the location holds nothing", () => {
    page({ definitions: [], openId: null });
    expect(screen.getByText("This location holds no libraries.")).toBeInTheDocument();
  });

  it("lists Recent in the left rail, each reopening at its own location, the open one marked", () => {
    recordRecent({ id: "Measure@1.0.0", at: `folder:${FOLDER}`, title: "Folder measure", cat: "measure" });
    recordRecent({ id: HYPERTENSION.id, at: null, title: HYPERTENSION.title!, cat: "measure" });
    const { onOpen, onClose } = page();
    const rail = screen.getByRole("complementary", { name: "Recent" });
    const open = within(rail).getByRole("button", { name: /Hypertension/ });
    expect(open).toHaveAttribute("aria-current", "true");
    fireEvent.click(open);
    expect(onClose).toHaveBeenCalledTimes(1);
    fireEvent.click(within(rail).getByRole("button", { name: /Folder measure/ }));
    expect(onOpen).toHaveBeenCalledWith(`folder:${FOLDER}`, "Measure@1.0.0");
  });

  it("keeps Recent whatever the query", () => {
    recordRecent({ id: "Measure@1.0.0", at: `folder:${FOLDER}`, title: "Folder measure", cat: "measure" });
    page();
    fireEvent.change(screen.getByRole("textbox", { name: "Search measures and libraries" }), { target: { value: "zzz" } });
    expect(within(screen.getByRole("complementary", { name: "Recent" })).getByText("Folder measure")).toBeInTheDocument();
  });

  it("closes from its Close button and from Esc, back to the open measure", () => {
    const { onClose } = page();
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    fireEvent.keyDown(document, { key: "Escape" });
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it("offers no Close with nothing open", () => {
    page({ onClose: undefined, openId: null });
    expect(screen.queryByRole("button", { name: "Close" })).toBeNull();
  });

  it("shows the passage a description-only match is in, marked", () => {
    const deep = def("Deep", { title: "Older adults: preventive care complete",
      desc: "Adults 65 or older with a finished visit. The measure asks whether care is complete: four vaccines, a cognitive check and a depression screen with follow-up of every positive screen." });
    page({ definitions: [deep], openId: null });
    fireEvent.change(screen.getByRole("textbox", { name: "Search measures and libraries" }), { target: { value: "depression" } });
    const d = card(/Older adults/).querySelector(".d.match")!;
    expect(d.textContent?.startsWith("…")).toBe(true);
    expect(d.querySelector("mark")?.textContent).toBe("depression");
  });

  it("opens More info across the row with the whole description and the library's details", () => {
    page();
    const s = card(/Colorectal screening/);
    fireEvent.click(within(s).getByRole("button", { name: /More info/ }));
    expect(s.classList.contains("expanded")).toBe(true);
    expect(within(s).getByText("CQL library").nextElementSibling).toHaveTextContent("Screening v2.0.0");
    expect(within(s).getByText("Versions").nextElementSibling).toHaveTextContent("v2.0.0, v1.0.0");
    fireEvent.click(within(s).getByRole("button", { name: /Less info/ }));
    expect(s.classList.contains("expanded")).toBe(false);
  });

  it("offers no file actions (APP-READ-ONLY)", () => {
    page();
    for (const label of [/New measure/, /New library/, /Import/, /Save as/, /Publish/]) {
      expect(screen.queryByRole("button", { name: label })).toBeNull();
    }
  });
});

describe("matchSnippet", () => {
  it("returns the words around the match, with ellipses where it cuts", () => {
    const text = "one two three four five six seven eight nine ten eleven twelve depression thirteen fourteen fifteen";
    expect(matchSnippet(text, "depression", 12)).toBe("…eleven twelve depression thirteen fourteen…");
    expect(matchSnippet(text, "absent")).toBeNull();
  });
});

describe("the Open page's sources (DOC-OPEN-SAVE)", () => {
  const LOCATIONS = {
    stores: [{ location: "store:k.other", catalog: "k", schema: "other" }],
    folders: [{ location: `folder:${HOME}`, label: "My folder" }],
  };
  const record = (location: string, title: string) => ({ id: { name: "Measure", version: "1.0.0" }, location,
    kind: "measure", status: "draft", title, metadata: { description: "", tags: [], author: "" }, updated: "" });

  it("names the environment, and browses a store without opening anything", async () => {
    serve({
      "/api/visualizer/locations": LOCATIONS,
      "/api/visualizer/libraries/discover?location=store%3Ak.other": [record("store:k.other", "Store measure")],
    });
    const { onOpen } = page({ environment: "uat" });
    fireEvent.click(screen.getByRole("button", { name: /uat environment/ }));
    fireEvent.click(await screen.findByRole("option", { name: /k\.other/ }));
    expect(await screen.findByRole("button", { name: /Store measure/ })).toBeInTheDocument();
    expect(onOpen).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: /Store measure/ }));
    expect(onOpen).toHaveBeenCalledWith("store:k.other", "Measure@1.0.0");
  });

  it("browses a folder one level at a time and opens a library at that folder", async () => {
    serve({
      "/api/visualizer/locations": LOCATIONS,
      [`/api/visualizer/folders?path=${encodeURIComponent(HOME)}`]: {
        path: HOME, location: `folder:${HOME}`, folders: [{ name: "ExamplePackage", path: FOLDER }], libraries: [] },
      [`/api/visualizer/folders?path=${encodeURIComponent(FOLDER)}`]: {
        path: FOLDER, location: `folder:${FOLDER}`, folders: [], libraries: [record(`folder:${FOLDER}`, "Folder measure")] },
    });
    const { onOpen } = page();
    fireEvent.click(screen.getByRole("button", { name: /default environment/ }));
    fireEvent.click(await screen.findByRole("option", { name: /My folder/ }));
    fireEvent.click(await screen.findByRole("button", { name: /ExamplePackage/ }));
    expect(await screen.findByRole("navigation", { name: "Folder" })).toHaveTextContent("ExamplePackage");
    fireEvent.click(await screen.findByRole("button", { name: /Folder measure/ }));
    await waitFor(() => expect(onOpen).toHaveBeenCalledWith(`folder:${FOLDER}`, "Measure@1.0.0"));
  });
});
