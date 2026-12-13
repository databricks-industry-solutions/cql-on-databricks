// VISUALIZER-TOP-BAR — ONE bar, three zones. These pin the parts of that promise a refactor could quietly
// undo: one bar (no second strip, no wordmark, no module label, no File menu), the artifact selector leads
// on the left, execution context sits in the CENTRE, and welcome / appearance are two buttons at the right end
// which SHOW their state (never rows behind an avatar). There is no Settings control.

import { render, screen, fireEvent } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it, vi } from "vitest";
import type { Definition } from "../catalog.ts";
import { OpenControl } from "./OpenPalette.tsx";
import { TopBar, type TopBarChrome } from "./TopBar.tsx";

function chrome(over: Partial<TopBarChrome> = {}): TopBarChrome {
  return {
    onToggleWelcome: vi.fn(),
    welcomeOpen: false,
    theme: "system",
    onThemeChange: vi.fn(),
    ...over,
  };
}

describe("the module slot (APP-GENIE-PANEL)", () => {
  it("renders a module's own controls OUTSIDE the app-toggle cluster", () => {
    // The cluster's whole claim is that it holds the controls about the APP and nothing else
    // (design-system section 6). The Genie panel is about the measure, so putting its button inside would make
    // that claim false — and the claim is what earns those two their place at the bar's end.
    renderBar({ moduleTools: <button aria-label="Genie" /> });
    const genie = screen.getByLabelText("Genie");
    expect(genie).toBeInTheDocument();
    expect(genie.closest(".mw-bar-tools")).toBeNull();
    expect(screen.getByLabelText("Welcome").closest(".mw-bar-tools")).not.toBeNull();
  });
});

const DEFINITION: Definition = {
  id: "ExampleMeasure@0.0.006", name: "ExampleMeasure", version: "0.0.006", location: "store:k.measures",
  title: "Example Measure",
  cat: "measure", src: "v0.0.006", status: "pub", stat: "Ready to run", statk: "",
  mine: true, meta: "", desc: "",
};

function renderBar(props: Partial<Parameters<typeof TopBar>[0]> = {}, over: Partial<TopBarChrome> = {}) {
  const c = chrome(over);
  const utils = render(<MemoryRouter><TopBar {...c} {...props} /></MemoryRouter>);
  return { ...utils, chrome: c };
}

describe("TopBar (VISUALIZER-TOP-BAR)", () => {
  it("is one bar: the artifact selector and the bar tools, with no chrome strip", () => {
    const { container } = renderBar();
    expect(container.querySelectorAll(".mw-bar")).toHaveLength(1);
    // No chrome strip and none of its contents.
    expect(container.querySelector(".mw-chrome")).toBeNull();
    expect(container.querySelector(".mw-brand")).toBeNull();
    expect(screen.queryByText("File")).toBeNull();
    // No wordmark.
    expect(screen.queryByText("CqlDatabricks")).toBeNull();
    // ...and so is the account menu: no avatar, no profile name, no popover to open for a toggle.
    expect(container.querySelector(".mw-avatar")).toBeNull();
    expect(screen.queryByRole("button", { name: /account and preferences/i })).toBeNull();
  });

  it("carries no module label: the left zone is the artifact selector alone", () => {
    // VISUALIZER-ONE-MODULE — with one module, a module mark names nothing.
    const { container } = renderBar();
    expect(container.querySelector(".mw-crumb-btn")).toBeNull();
    expect(screen.queryByText("Visualizer")).toBeNull();
    expect(screen.queryByTitle("Switch module")).toBeNull();
  });

  it("puts the welcome page and appearance in the bar, one press each, and no Settings", () => {
    const { container, chrome: c } = renderBar();
    expect(container.querySelectorAll(".mw-bar-tools .mw-icon-btn")).toHaveLength(2);
    expect(screen.queryByRole("button", { name: "Settings" })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "Welcome" }));
    expect(c.onToggleWelcome).toHaveBeenCalled();
  });

  it("shows the welcome toggle's state, which is what a menu could not do", () => {
    renderBar({}, { welcomeOpen: true });
    expect(screen.getByRole("button", { name: "Welcome" }).getAttribute("aria-pressed")).toBe("true");
  });

  it("cycles appearance System → Light → Dark → System, so 'follow the OS' stays reachable", () => {
    // Three states, not two: a light/dark toggle cannot express "follow the OS", which is the default the
    // workspace ships — a reader who flipped it once could never get back.
    const cases: [TopBarChrome["theme"], string, string][] = [
      ["system", "Appearance: System", "light"],
      ["light", "Appearance: Light", "dark"],
      ["dark", "Appearance: Dark", "system"],
    ];
    for (const [theme, label, next] of cases) {
      const { chrome: c, unmount } = renderBar({}, { theme });
      fireEvent.click(screen.getByRole("button", { name: label }));
      expect(c.onThemeChange).toHaveBeenCalledWith(next);
      unmount();
    }
  });

  it("leads the left zone with the Open button, then the open measure (APP-HOME)", () => {
    const { container } = renderBar({
      crumb: <OpenControl definition={DEFINITION} definitions={[]} at={null} environment={null} onOpen={() => {}} onOpenPage={() => {}} />,
    });
    const left = container.querySelector(".mw-bz-left nav")!;
    expect(left.firstElementChild).toBe(screen.getByRole("button", { name: "Open" }));
    expect(screen.getByText("Example Measure")).toBeTruthy();
  });

  it("puts execution context in the CENTRE zone and the app's toggles alone on the right", () => {
    // The zones answer one question each: what you are reading · how it is computed · the app itself.
    // Execution context sits in the centre where it belongs, not competing for right-edge space with
    // single-touch controls.
    const { container } = renderBar({ context: <button>Explain</button> });
    expect(container.querySelector(".mw-bz-center")?.textContent).toBe("Explain");
    expect(container.querySelector(".mw-bz-right")?.textContent).toBe("");
    expect(container.querySelector(".mw-bz-right .mw-bar-tools")).toBeTruthy();
  });
});
