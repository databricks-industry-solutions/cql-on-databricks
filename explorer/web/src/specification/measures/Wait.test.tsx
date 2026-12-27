// APP-WAIT-INDICATOR — every wait with no measured progress shows the breathing arc, at one of two sizes.
import { readdirSync, readFileSync } from "node:fs";
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { PageWait, Spinner } from "./Wait.tsx";

const css = readFileSync("src/specification/measures/measures.css", "utf8");

describe("breathing arc (APP-WAIT-INDICATOR)", () => {
  it("draws a track and an arc, hidden from assistive technology", () => {
    const { container } = render(<Spinner />);
    const svg = container.querySelector("svg.mw-spinner")!;
    expect(svg.classList.contains("inline")).toBe(true);
    expect(svg.getAttribute("aria-hidden")).toBe("true");
    expect(svg.querySelector("circle.track")).toBeTruthy();
    expect(svg.querySelector("circle.arc")).toBeTruthy();
  });

  it("puts the page-size arc above the words of a page wait", () => {
    const { container } = render(<PageWait>Loading measures…</PageWait>);
    const wait = container.querySelector(".mw-page-wait")!;
    expect(wait.firstElementChild!.matches("svg.mw-spinner.page")).toBe(true);
    expect(screen.getByText("Loading measures…").parentElement).toBe(wait);
  });

  it("sizes the arc 14px inline and 30px on a page", () => {
    expect(css).toMatch(/\.mw-spinner\.inline \{ width: 14px; height: 14px; \}/);
    expect(css).toMatch(/\.mw-spinner\.page \{ width: 30px; height: 30px; \}/);
  });

  it("stops turning and fades with reduced motion, over the workspace's blanket rule", () => {
    const block = css.slice(css.indexOf("@keyframes mw-wait-fade"));
    expect(block).toMatch(/\.mw \.mw-spinner \{ animation: mw-wait-fade [^}]*!important; \}/);
    expect(block).toMatch(/\.mw \.mw-spinner \.arc \{ animation: none !important;/);
  });

  it("is the only wait mark: no other spinner class is left in the Explorer", () => {
    const dir = "src/specification/measures";
    const users = readdirSync(dir).filter((f) => /\.(tsx|css)$/.test(f) && !f.endsWith(".test.tsx"))
      .filter((f) => /\bmw-spin\b/.test(readFileSync(`${dir}/${f}`, "utf8")));
    expect(users).toEqual([]);
  });
});
