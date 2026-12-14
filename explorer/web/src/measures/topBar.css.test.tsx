// EXPLORER-TOP-BAR — the Specification Explorer's controls give way in the shared bar: its breadcrumb ellipsizes, and its compact
// steps take words off its controls. The bar's own layout is the kit's (`ui/kit/src/topBar.css.test.tsx`).
//
// THE FAILURE THESE PIN. The bar was a `1fr auto 1fr` grid. At half a laptop screen (720px) the centre took 588px, so
// each side track was 54px wide while the right zone's buttons needed 106px: they painted over the centre. jsdom does
// no layout, so these read the stylesheet; the widths were measured in a browser at 600 to 1440px.

import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

const css = readFileSync("src/measures/measures.css", "utf8");
/** The body of the `@container mw-bar (max-width: <px>px)` block. */
const compact = (px: number) => {
  const at = css.indexOf(`@container mw-bar (max-width: ${px}px) {`);
  expect(at, `${px}px step`).toBeGreaterThanOrEqual(0);
  return css.slice(at, css.indexOf("\n}\n", at));
};

describe("the Specification Explorer's controls in a narrow bar (EXPLORER-TOP-BAR)", () => {
  it("lets the breadcrumb give way, by taking its title out of the zone's minimum", () => {
    expect(css).toMatch(/\.mw-crumb-here, \.mw \.mw-crumb-link \{[^}]*contain:\s*inline-size/);
  });

  it("drops words, never controls, in its compact steps, and keeps them as names", () => {
    const first = compact(880);
    expect(first).toMatch(/\.mw-exec-status \.tx, \.mw-open-btn \.lbl/);
    expect(first).toMatch(/clip-path:\s*inset\(50%\)/);
    expect(first).not.toMatch(/display:\s*none/);
    expect(compact(700)).toMatch(/\.mw-bz-center \{ gap: 8px; \}/);
  });
});
