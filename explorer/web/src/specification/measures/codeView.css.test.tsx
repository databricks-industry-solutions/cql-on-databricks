// APP-LOGIC-VIEW: a CASCADE test over the Code view's cards.
//
// jsdom does no layout, so this asks which DECLARATIONS won. The Code view has ONE vertical scroll, the pane's: a
// card's source and its problem list never scroll on their own, and the code does not soft-wrap.

import { readFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";

beforeAll(() => {
  const style = document.createElement("style");
  style.textContent = (readFileSync("src/kit/chrome.css", "utf8") + readFileSync("src/specification/measures/measures.css", "utf8"));
  document.head.appendChild(style);
});

function codeCard(): { pre: HTMLElement; diags: HTMLElement } {
  const mw = document.createElement("div");
  mw.className = "mw";
  mw.innerHTML = `<section class="mw-code-lib"><div class="mw-code-body"><pre class="mw-cql mw-code-src"></pre></div>
    <ul class="mw-cql-diags"></ul></section>`;
  document.body.appendChild(mw);
  return { pre: mw.querySelector("pre")!, diags: mw.querySelector("ul")! };
}

describe("a Code view card is its full height (APP-LOGIC-VIEW)", () => {
  it("never scrolls its source vertically, and does not soft-wrap", () => {
    const s = getComputedStyle(codeCard().pre);
    expect(s.maxHeight).toBe("none");
    expect(s.overflowY).toBe("visible");
    expect(s.whiteSpace).toBe("pre");
    expect(s.maxWidth).toBe("none");
  });

  it("never scrolls its problem list", () => {
    const s = getComputedStyle(codeCard().diags);
    expect(s.maxHeight).toBe("none");
    expect(s.overflowY).toBe("visible");
  });
});

describe("the view switch costs the canvas no height (APP-PANE-TABS)", () => {
  function viewSwitch(): HTMLElement[] {
    const mw = document.createElement("div");
    mw.className = "mw";
    const group = document.createElement("div");
    group.className = "mw-view-switch";
    const tabs = ["Specification", "Code"].map((label, i) => {
      const b = document.createElement("button");
      b.setAttribute("role", "tab");
      b.setAttribute("aria-selected", String(i === 0));
      b.textContent = label;
      group.appendChild(b);
      return b;
    });
    mw.appendChild(group);
    document.body.appendChild(mw);
    return [group, ...tabs];
  }

  it("is the height of the bar's other controls", () => {
    const [group] = viewSwitch();
    expect(getComputedStyle(group!).height).toBe("30px");
  });

  it("gives both segments one width and one weight, selected or not", () => {
    const [, spec, code] = viewSwitch();
    const a = getComputedStyle(spec!), b = getComputedStyle(code!);
    expect(a.minWidth).toBe("104px");
    expect(b.minWidth).toBe(a.minWidth);
    expect(b.fontWeight).toBe(a.fontWeight);
  });
});
