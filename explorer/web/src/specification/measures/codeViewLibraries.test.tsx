// APP-LOGIC-VIEW, APP-DEP-NAV — the Code view: the measure and every library it includes as cards on one surface,
// a long include folded, and the nav's define marked in whichever library declares it.
import { fireEvent, render, screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { CodeView, FOLD_LINES, codeLibraries, defineSpans, includeAliases, type CodeLibrary } from "./CodeView.tsx";

const ROOT = [
  "library Demo version '1.0.0'",
  "",
  "include Helpers version '1.0.0' called H",
  "include \"Long Helpers\" version '2.0.0'",
  "",
  "/*",
  "@description: Everyone.",
  "*/",
  "define \"Initial Population\":",
  "  true",
  "",
  "define \"Numerator\":",
  "  H.\"Is Adult\"",
  "    and true",
  "",
].join("\n");
const HELPERS = "library Helpers version '1.0.0'\n\ndefine \"Is Adult\":\n  true\n\ndefine function \"ToString\"(value String):\n  value\n";
const LONG = ["library \"Long Helpers\" version '2.0.0'", ...Array.from({ length: FOLD_LINES }, (_, i) => `// line ${i}`),
  "define \"Deep\":", "  1"].join("\n");

const libs = (): CodeLibrary[] => codeLibraries(
  { name: "Demo", version: "1.0.0", source: ROOT, location: "store:k.measures", status: "Compiles" },
  [
    { name: "Helpers", version: "1.0.0", source: HELPERS, elm: null, ok: true, diagnostics: [] },
    { name: "Long Helpers", version: "2.0.0", source: LONG, elm: null, ok: false, diagnostics: ["one problem"] },
  ]);

describe("reading a library's statements", () => {
  it("finds each define and its lines, ending before the next comment or statement", () => {
    expect(defineSpans(ROOT)).toEqual([
      { name: "Initial Population", start: 9, end: 10 },
      { name: "Numerator", start: 12, end: 14 },
    ]);
    expect(defineSpans(HELPERS).map((d) => d.name)).toEqual(["Is Adult", "ToString"]);
  });

  it("names each include by what the measure calls it", () => {
    expect(includeAliases(ROOT)).toEqual(new Map([["Helpers", "H"], ["Long Helpers", "Long Helpers"]]));
  });
});

describe("the Code view (APP-LOGIC-VIEW)", () => {
  it("shows the measure first, then an Included libraries break, then each include with its alias", () => {
    render(<CodeView libraries={libs()} selected={null} jump={{ target: null, n: 0 }} />);
    const cards = screen.getAllByRole("region");
    expect(cards.map((c) => c.getAttribute("aria-label"))).toEqual(["Demo 1.0.0", "Helpers 1.0.0", "Long Helpers 2.0.0"]);
    expect(cards[0]).toHaveTextContent("this measure");
    expect(cards[0]).toHaveTextContent("Compiles");
    expect(screen.getByRole("heading", { name: "Included libraries · 2" })).toBeInTheDocument();
    expect(cards[1]).toHaveTextContent("included as H");
  });

  it("numbers every line of a card, so the card is its full height", () => {
    render(<CodeView libraries={libs()} selected={null} jump={{ target: null, n: 0 }} />);
    const demo = screen.getByRole("region", { name: "Demo 1.0.0" });
    expect(demo.querySelectorAll(".mw-code-gutter span")).toHaveLength(ROOT.split("\n").length);
    expect(demo.querySelector(".mw-code-src")?.textContent).toBe(ROOT);
  });

  it("folds an include longer than FOLD_LINES to a button, and opens it in full", () => {
    render(<CodeView libraries={libs()} selected={null} jump={{ target: null, n: 0 }} />);
    const long = screen.getByRole("region", { name: "Long Helpers 2.0.0" });
    expect(long.querySelector(".mw-code-src")).toBeNull();
    expect(within(long).getByRole("list", { name: "Problems" })).toHaveTextContent("one problem");
    fireEvent.click(within(long).getByRole("button", { name: /^Show \d+ lines$/ }));
    expect(long.querySelector(".mw-code-src")?.textContent).toBe(LONG);
  });

  it("marks the selected define in the library that declares it", () => {
    render(<CodeView libraries={libs()} selected="Is Adult" jump={{ target: "Is Adult", n: 1 }} />);
    const helpers = screen.getByRole("region", { name: "Helpers 1.0.0" });
    expect([...helpers.querySelectorAll(".mw-code-gutter span.on")].map((s) => s.textContent)).toEqual(["3", "4"]);
    expect(helpers.querySelector(".mw-code-band")).not.toBeNull();
    expect(screen.getByRole("region", { name: "Demo 1.0.0" }).querySelector(".mw-code-band")).toBeNull();
  });

  it("unfolds a folded include when the nav jumps to one of its defines", () => {
    render(<CodeView libraries={libs()} selected="Deep" jump={{ target: "Deep", n: 1 }} />);
    const long = screen.getByRole("region", { name: "Long Helpers 2.0.0" });
    expect(long.querySelector(".mw-code-src")).not.toBeNull();
    expect(long.querySelectorAll(".mw-code-gutter span.on")).toHaveLength(2);
  });

  it("is text, with no editor (APP-READ-ONLY)", () => {
    const { container } = render(<CodeView libraries={libs()} selected={null} jump={{ target: null, n: 0 }} />);
    expect(container.querySelector("textarea, .monaco-editor, [contenteditable='true']")).toBeNull();
  });
});
