// SPEC-EXPORT-PDF — the Specification as a PDF, through the browser's own print: the file name, the header line, the
// print state both ways in raise, the bar's button, and the stylesheet that leaves only the reading column.
//
// jsdom lays nothing out and evaluates no media query, so the stylesheet is read as text. The printed page itself was
// checked in Chrome with print emulation.

import { readFileSync } from "node:fs";
import { act, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ExportPdfButton, printHeaderText, printTitle, usePrintMode } from "./specPrint.tsx";

describe("the printed file's name (SPEC-EXPORT-PDF)", () => {
  it("names the library, its version and the document, with no character a file name cannot hold", () => {
    expect(printTitle("DiabetesHighOrMissingA1c", "1.2.0")).toBe("DiabetesHighOrMissingA1c-1.2.0-specification");
    expect(printTitle("Example Measure", null)).toBe("Example-Measure-specification");
    expect(printTitle("A/B", "1:0")).toBe("A-B-1-0-specification");
  });
});

describe("the printed header line (SPEC-EXPORT-PDF)", () => {
  const printedAt = new Date(2026, 11, 14);
  const printed = printedAt.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" });

  it("states the environment and the refresh the figures are from", () => {
    expect(printHeaderText({ name: "M", version: "1.0.0", environment: "uat", refreshedAt: "Dec 14, 2:56 PM", printedAt }))
      .toBe(`M 1.0.0  ·  Environment uat, last data refresh Dec 14, 2:56 PM  ·  Printed ${printed}`);
  });

  it("says when the page shows no results, rather than naming an environment it read nothing from", () => {
    expect(printHeaderText({ name: "M", version: null, environment: "uat", refreshedAt: null, printedAt }))
      .toBe(`M  ·  No results shown  ·  Printed ${printed}`);
  });
});

function Probe({ title }: { title: string | null }) {
  return <output>{String(usePrintMode(title))}</output>;
}

describe("the print state (SPEC-EXPORT-PDF)", () => {
  afterEach(() => { document.title = ""; });

  it("is set before the browser prints and cleared after, with the page title set for the file and put back", () => {
    document.title = "Specification Explorer";
    render(<Probe title="M-1.0.0-specification" />);
    expect(screen.getByRole("status").textContent).toBe("false");
    // beforeprint commits synchronously: the browser lays the page out as soon as the handler returns.
    window.dispatchEvent(new Event("beforeprint"));
    expect(screen.getByRole("status").textContent).toBe("true");
    expect(document.title).toBe("M-1.0.0-specification");
    act(() => { window.dispatchEvent(new Event("afterprint")); });
    expect(screen.getByRole("status").textContent).toBe("false");
    expect(document.title).toBe("Specification Explorer");
  });

  it("keeps the page title when it has none to print under", () => {
    document.title = "Specification Explorer";
    render(<Probe title={null} />);
    window.dispatchEvent(new Event("beforeprint"));
    expect(document.title).toBe("Specification Explorer");
    act(() => { window.dispatchEvent(new Event("afterprint")); });
  });
});

describe("the bar's Export PDF button (SPEC-EXPORT-PDF)", () => {
  afterEach(() => vi.restoreAllMocks());

  it("opens the browser's print dialog", () => {
    const print = vi.spyOn(window, "print").mockImplementation(() => {});
    render(<ExportPdfButton disabledReason={null} />);
    const button = screen.getByRole("button", { name: "Export PDF" });
    expect(button).toHaveAttribute("title", "Export PDF");
    fireEvent.click(button);
    expect(print).toHaveBeenCalledTimes(1);
  });

  it("keeps its place when disabled, says why, and ignores a press", () => {
    const print = vi.spyOn(window, "print").mockImplementation(() => {});
    render(<ExportPdfButton disabledReason="once the figures are on the page" />);
    const button = screen.getByRole("button", { name: "Export PDF" });
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute("title", "Export PDF: once the figures are on the page");
    fireEvent.click(button);
    expect(print).not.toHaveBeenCalled();
  });
});

describe("the print stylesheet (SPEC-EXPORT-PDF)", () => {
  const css = readFileSync("src/measures/measures.css", "utf8");
  const at = css.indexOf("@media print {");
  const print = css.slice(at, css.indexOf("\n}\n", at));

  it("exists", () => {
    expect(at).toBeGreaterThanOrEqual(0);
  });

  it("drops the app's frame and every floating surface, chart hover cards included", () => {
    const hidden = print.match(/([^{}]+)\{ display: none !important; \}/)?.[1] ?? "";
    for (const sel of [".mw-bar", ".mw-outline", ".mw-workbench", ".mw-genie", ".mw-error", ".mw-lens-layer",
      ".mw-chart-card"]) {
      expect(hidden, sel).toContain(sel);
    }
  });

  it("turns the fixed-height frame into plain flow, so every page prints, not one screen", () => {
    // The kit's `.mw` root is one screen high with its overflow hidden (`ui/kit/src/chrome.css`).
    expect(print).toMatch(/\.mw \{ height: auto; overflow: visible;/);
    expect(print).toMatch(/\.mw-app \{ height: auto; display: block; \}/);
    expect(print).toMatch(/\.mw-body \{ display: block; \}/);
    expect(print).toMatch(/\.mw-doc \{ overflow: visible;/);
  });

  it("prints the charts' colours and keeps a chart on one page", () => {
    expect(print).toMatch(/\.mw \{[^}]*print-color-adjust: exact/);
    expect(print).toMatch(/\.mw-chart, \.mw-spec-result \{ break-inside: avoid; \}/);
  });
});
