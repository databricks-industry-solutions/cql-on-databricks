// EXPLORER-TOP-BAR — the bar's zones never overlap, at any width.
//
// THE FAILURE THESE PIN. The bar was a `1fr auto 1fr` grid. At half a laptop screen (720px) the centre took 588px, so
// each side track was 54px wide while the right zone's buttons needed 106px: they painted over the centre. jsdom does
// no layout, so these read the stylesheet (`chrome.css`); the widths were measured in a browser at 600 to 1440px. Each
// UI's compact steps for its own controls are its own (the Specification Explorer's: `topBar.css.test.tsx`).

import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const css = readFileSync("src/chrome.css", "utf8");
/** The declarations of the first top-level rule for exactly `selector`. */
const rule = (selector: string) => {
  const at = css.indexOf(`\n${selector} {`);
  expect(at, selector).toBeGreaterThanOrEqual(0);
  return css.slice(css.indexOf("{", at) + 1, css.indexOf("}", at));
};

describe("the bar's layout (EXPLORER-TOP-BAR)", () => {
  it("is a flex row and a size container, not a three-track grid", () => {
    const bar = rule(".mw-bar");
    expect(bar).toMatch(/display:\s*flex/);
    expect(bar).toMatch(/container:\s*mw-bar\s*\/\s*inline-size/);
    expect(bar).not.toMatch(/grid-template-columns/);
  });

  it("splits the space beside the centre equally, and never shrinks the centre", () => {
    expect(rule(".mw-bz-left")).toMatch(/flex:\s*1 1 0/);
    expect(rule(".mw-bz-right")).toMatch(/flex:\s*1 1 0/);
    expect(rule(".mw-bz-center")).toMatch(/flex:\s*none/);
    // A min-width of 0 would let a side shrink under its own buttons, which is the overlap.
    expect(rule(".mw-bz-left")).not.toMatch(/min-width:\s*0/);
    expect(rule(".mw-bz-right")).not.toMatch(/min-width:\s*0/);
  });
});
