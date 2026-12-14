// APP-STYLE-GUIDE — text has two inks, and a role that must stand out takes ink and weight, never a lighter grey.
//
// THE FAILURE THESE PIN. Labels, meta lines and percentages were set in navy-400 (#90A5B1), 2.2 to 2.6:1 on the
// app's grounds, under the 4.5:1 small text needs. A darker third grey that passes looks the same as ink-2, so
// the fix is two inks plus weight: a label or a pane title takes ink, the rest takes ink-2, and navy-400 is
// `faint`, for rules and separators only.

import { readFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";

const SHEETS = ["../../ui/kit/src/theme.css", "../../ui/kit/src/chrome.css", "src/measures/measures.css",
  "../../welcome/src/welcome.css"];
const css = (path: string) => readFileSync(path, "utf8");

beforeAll(() => {
  const style = document.createElement("style");
  style.textContent = css("../../ui/kit/src/chrome.css") + css("src/measures/measures.css");
  document.head.appendChild(style);
});

/** WCAG 2 relative luminance and contrast ratio, for a `#RRGGBB` value. */
function luminance(hex: string): number {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255)
    .map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
}
const contrast = (a: string, b: string) => {
  const [x, y] = [luminance(a), luminance(b)].sort((p, q) => q - p);
  return (x! + 0.05) / (y! + 0.05);
};

/** A `:root` token's literal hex in theme.css, following one `var(--x)` hop. */
function token(name: string): string {
  const root = css("../../ui/kit/src/theme.css");
  const m = root.match(new RegExp(`--${name}:\\s*([^;]+);`));
  if (!m) throw new Error(`no --${name} in theme.css`);
  const v = m[1]!.trim();
  const ref = v.match(/^var\(--([\w-]+)\)$/);
  return ref ? token(ref[1]!) : v;
}

function mount(className: string, parent?: string): HTMLElement {
  const mw = document.createElement("div");
  mw.className = "mw";
  let host: HTMLElement = mw;
  if (parent) {
    host = document.createElement("div");
    host.className = parent;
    mw.appendChild(host);
  }
  const el = document.createElement("span");
  el.className = className;
  host.appendChild(el);
  document.body.appendChild(mw);
  return el;
}

describe("two text inks (APP-STYLE-GUIDE)", () => {
  it("has no third grey left in any sheet", () => {
    for (const path of SHEETS) expect(css(path), path).not.toMatch(/--t?ink-3\b/);
  });

  it("gives ink-2 at least 4.5:1 on every light ground", () => {
    const ink2 = token("ink-2");
    for (const ground of ["ground", "surface", "surface-2"]) {
      expect(contrast(ink2, token(ground)), `ink-2 on ${ground}`).toBeGreaterThanOrEqual(4.5);
    }
  });

  it("keeps faint off readable text: as a colour it marks only separators and disabled controls", () => {
    const rules = [...(css("../../ui/kit/src/chrome.css") + css("src/measures/measures.css")).matchAll(/([^{}]+)\{([^{}]*)\}/g)];
    const textUses = rules.filter(([, , body]) => /(?<![-\w])color:\s*var\(--tfaint\)/.test(body!))
      .map(([, sel]) => sel!.split("*/").pop()!.trim());
    expect(textUses.length).toBeGreaterThan(0);
    for (const sel of textUses) expect(sel).toMatch(/sep\b|-sep|:disabled|\.go\b/);
  });
});

describe("a role stands out by ink and weight (APP-STYLE-GUIDE)", () => {
  it("sets the pane title, Whole document, in ink at 600", () => {
    const s = getComputedStyle(mount("all", "mw-wb-scope"));
    expect(s.color).toBe("var(--tink)");
    expect(s.fontWeight).toBe("600");
  });

  it("sets a micro-label in ink, not grey", () => {
    expect(getComputedStyle(mount("mw-spec-eyebrow")).color).toBe("var(--tink)");
    const group = getComputedStyle(mount("hd", "mw-wb-group"));
    expect(group.color).toBe("var(--tink)");
    expect(Number(group.fontWeight)).toBeGreaterThanOrEqual(500);
  });

  it("sets meta in the one quiet grey", () => {
    expect(getComputedStyle(mount("mw-spec-meta")).color).toBe("var(--tink-2)");
  });
});
