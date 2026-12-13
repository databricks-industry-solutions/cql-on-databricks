// APP-LOGIC-VIEW: a CASCADE test over the Code view's source block.
//
// jsdom does no layout, so this asks which DECLARATIONS won. The Code view's `<pre>` carries both
// `mw-spec-logic` (the define block's style) and `mw-embed-src` (the whole-library view). The define
// block caps at 68ch with an accent edge. When that cap won, the code filled a third of the card and the
// empty rest read as a second column.

import { readFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";

beforeAll(() => {
  const style = document.createElement("style");
  style.textContent = readFileSync("src/measures/measures.css", "utf8");
  document.head.appendChild(style);
});

function codeViewSource(): HTMLElement {
  const mw = document.createElement("div");
  mw.className = "mw";
  const embed = document.createElement("div");
  embed.className = "mw-embed";
  const pre = document.createElement("pre");
  pre.className = "mw-cql mw-spec-logic mw-embed-src";
  embed.appendChild(pre);
  mw.appendChild(embed);
  document.body.appendChild(mw);
  return pre;
}

describe("the Code view's source fills its card (APP-LOGIC-VIEW)", () => {
  it("has no reading-measure cap", () => {
    expect(getComputedStyle(codeViewSource()).maxWidth).toBe("none");
  });

  it("drops the define block's accent edge and corner", () => {
    const s = getComputedStyle(codeViewSource());
    expect(Number.parseFloat(s.borderLeftWidth)).toBe(0);
    expect(Number.parseFloat(s.borderTopRightRadius)).toBe(0);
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
