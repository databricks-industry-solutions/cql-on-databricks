// APP-EXECUTION-PILL / APP-UPDATE-MODE / APP-COMPUTE-TARGET / APP-COMPUTE-ACTIVITY — a segmented control: the
// Refresh play button, then the trigger with the status label and caret. The trigger opens ONE dropdown of
// items, in order: Environment (a submenu), Compute (a submenu of SQL warehouses), Automatic (one checkable
// item; unchecked is Manual). The trigger's tooltip names the choices and the status.

import { render, screen, fireEvent, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ComputeMenu, figureStatus, type ExecStatus } from "./ComputeMenu.tsx";
import { runStatusText, runStatusWhen, type RunStatus } from "./model.ts";
import type { EnvironmentRecord, WarehouseRecord } from "../wire.ts";

const WAREHOUSES: WarehouseRecord[] = [
  { id: "wh-default", name: "Shared Serverless", state: "RUNNING" },
  { id: "wh-big", name: "Large", state: "STOPPED" },
];

function renderPill(over: Partial<Parameters<typeof ComputeMenu>[0]> = {}) {
  return render(
    <ComputeMenu mode="static" running={false} updateMode="paused" warehouses={WAREHOUSES}
      status={{ tone: "none", text: "Not computed. Press Refresh" }}
      defaultWarehouseId="wh-default" onModeChange={vi.fn()} onUpdateModeChange={vi.fn()} {...over} />,
  );
}

const trigger = () => screen.getByRole("button", { name: "Execution control" });

describe("ComputeMenu (APP-EXECUTION-PILL)", () => {
  it("is one segmented control: the Refresh play button, then the trigger", () => {
    renderPill();
    const group = screen.getByRole("group", { name: "Run" });
    const buttons = within(group).getAllByRole("button");
    expect(buttons.map((b) => b.getAttribute("aria-label"))).toEqual(["Refresh", "Execution control"]);
  });

  it("shows the status on the trigger, and names the choices and the status in its tooltip", () => {
    renderPill({ environments: [environment()], environment: "example" });
    expect(trigger()).toHaveTextContent("Not computed. Press Refresh");
    expect(trigger()).toHaveAttribute("title", "example · Shared Serverless · Manual\nNot computed. Press Refresh");
  });

  it("says None is one inseparable state when nothing is engaged", () => {
    renderPill();
    expect(trigger()).toHaveAttribute("title", "None — no computed data\nNot computed. Press Refresh");
  });

  it("is one menu of items with no section headings: Environment, Compute, then Automatic", () => {
    renderPill();
    fireEvent.click(trigger());
    expect(document.querySelectorAll(".mw-selpill-group")).toHaveLength(0);
    const items = [...document.querySelectorAll(".mw-selpill-list > *")];
    expect(items.map((i) => (i.textContent ?? "").trim())).toEqual([
      expect.stringMatching(/^Environment/), expect.stringMatching(/^Compute/), expect.stringMatching(/^Automatic/)]);
  });

  it("holds the environment behind one item that names it, and closes on a pick", () => {
    const onEnvironmentChange = vi.fn();
    renderPill({ environments: [environment()], onEnvironmentChange });
    fireEvent.click(trigger());
    const row = screen.getByRole("button", { name: /^Environment:/ });
    expect(row).toHaveAccessibleName("Environment: None");
    expect(screen.queryByRole("listbox", { name: "Environment" })).toBeNull();
    fireEvent.click(row);
    fireEvent.click(within(screen.getByRole("listbox", { name: "Environment" })).getByRole("option", { name: /example/ }));
    expect(onEnvironmentChange).toHaveBeenCalledWith("example");
    // Picking a state IS a decision, so it closes the pill.
    expect(screen.queryByRole("button", { name: /^Environment:/ })).toBeNull();
  });

  it("opens one submenu at a time", () => {
    renderPill({ environments: [environment()] });
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
    fireEvent.click(screen.getByRole("button", { name: /^Compute:/ }));
    expect(screen.queryByRole("listbox", { name: "Environment" })).toBeNull();
    expect(screen.getByRole("listbox", { name: "Compute" })).toBeInTheDocument();
  });
});

describe("the Compute submenu (APP-COMPUTE-TARGET)", () => {
  const computeRow = () => screen.getByRole("button", { name: /^Compute:/ });

  it("is one row naming the warehouse, the default when nothing is chosen", () => {
    renderPill();
    fireEvent.click(trigger());
    expect(computeRow()).toHaveAccessibleName("Compute: Shared Serverless");
    expect(screen.queryByRole("listbox", { name: "Compute" })).toBeNull();
    fireEvent.click(computeRow());
    expect(within(screen.getByRole("listbox", { name: "Compute" })).getByRole("option", { name: /Shared Serverless/ }))
      .toHaveTextContent("Default");
  });

  it("opens the warehouse list beside it, and reports a pick", () => {
    const onWarehouseChange = vi.fn();
    renderPill({ warehouseId: "wh-big", onWarehouseChange, environments: [environment()], environment: "example" });
    expect(trigger()).toHaveAttribute("title", "example · Large · Manual\nNot computed. Press Refresh");
    fireEvent.click(trigger());
    fireEvent.click(computeRow());
    const compute = screen.getByRole("listbox", { name: "Compute" });
    expect(within(compute).getByRole("option", { name: /Large/ })).toHaveAttribute("aria-selected", "true");
    fireEvent.click(within(compute).getByRole("option", { name: /Shared Serverless/ }));
    expect(onWarehouseChange).toHaveBeenCalledWith("wh-default");
    expect(screen.queryByRole("listbox", { name: "Compute" })).toBeNull();
  });

  it("says why the list is empty instead of showing nothing", () => {
    renderPill({ warehouses: [], warehouseError: "signed-in caller required" });
    fireEvent.click(trigger());
    fireEvent.click(computeRow());
    expect(screen.getByText("SQL warehouses unavailable: signed-in caller required")).toBeInTheDocument();
  });
});

// APP-UPDATE-MODE — the one act sits outside the menu, so running never costs opening it.
describe("the Refresh button (APP-UPDATE-MODE)", () => {
  const refresh = () => screen.getByRole("button", { name: "Refresh" });

  it("is the one act: a play button beside the trigger, pressed without opening the menu", () => {
    const onRefresh = vi.fn();
    renderPill({ onRefresh });
    expect(refresh().querySelector("svg")).not.toBeNull();
    // APP-VISUALIZER-URL — a run is the reader's own, on the data they can read.
    expect(refresh()).toHaveAttribute("title", "Recompute every define from the current data, as you: the figures come from the data you can read.");
    expect(screen.queryByRole("button", { name: /^Run/ })).toBeNull();
    fireEvent.click(refresh());
    expect(onRefresh).toHaveBeenCalledTimes(1);
    expect(trigger()).toHaveAttribute("aria-expanded", "false");
  });

  it("is not in the menu", () => {
    renderPill();
    fireEvent.click(trigger());
    expect(within(document.querySelector<HTMLElement>(".mw-selpill-list")!).queryByRole("button", { name: "Refresh" }))
      .toBeNull();
  });

  it("is disabled when nothing can run", () => {
    renderPill({ runDisabled: true });
    expect(refresh()).toBeDisabled();
  });
});

// APP-UPDATE-MODE / APP-COMPUTE-ACTIVITY — the status is on the trigger, read without opening the menu.
describe("the status label (APP-UPDATE-MODE, APP-COMPUTE-ACTIVITY)", () => {
  it("is announced without opening the menu", () => {
    renderPill();
    expect(screen.getByRole("status")).toHaveTextContent("Not computed. Press Refresh");
    expect(trigger()).toHaveAttribute("aria-expanded", "false");
  });

  it("shows the step under a head while running, and says both", () => {
    renderPill({ running: true, progress: 0.5, status: { tone: "running", head: "Running", text: "computing 3/12" } });
    const label = document.querySelector(".mw-exec-status")!;
    expect(label).toHaveAttribute("data-tone", "running");
    expect(label.querySelector(".hd")).toHaveTextContent("Running");
    expect(label.querySelector(".val")).toHaveTextContent("computing 3/12");
    expect(screen.getByRole("status")).toHaveTextContent("Running: computing 3/12");
  });

  it("fills the hairline with a fraction and sweeps it for work with none", () => {
    const { unmount } = renderPill({ running: true, progress: 0.5,
      status: { tone: "running", head: "Running", text: "computing 3/12" } });
    expect(trigger().style.getPropertyValue("--run-pct")).toBe("50%");
    expect(trigger()).not.toHaveAttribute("data-progress");
    unmount();
    renderPill({ running: true, progress: "indeterminate", status: { tone: "running", text: "Loading figures…" } });
    expect(trigger()).toHaveAttribute("data-running");
    expect(trigger()).toHaveAttribute("data-progress", "indeterminate");
    expect(trigger().style.getPropertyValue("--run-pct")).toBe("");
    expect(screen.getByRole("status")).toHaveTextContent("Loading figures…");
  });

  it("keeps the label's text out of the trigger's accessible name", () => {
    renderPill();
    expect(trigger()).toHaveAccessibleName("Execution control");
  });
});

describe("runStatusText (APP-UPDATE-MODE)", () => {
  it("says why nothing is shown, and never says Idle", () => {
    const texts = ([
      { kind: "not-computed" }, { kind: "changed" }, { kind: "running", done: 2, total: 5 },
      { kind: "running" }, { kind: "failed" }, { kind: "shown" }, { kind: "checking" }, { kind: "no-environment" },
    ] as RunStatus[]).map(runStatusText);
    expect(texts.slice(0, 6)).toEqual(["Not computed. Press Refresh", "Calculation changed since last run",
      "Running 2/5", "Running…", "Failed. Retry", "Last Data Refresh"]);
    expect(texts.join(" ")).not.toMatch(/idle/i);
  });

  it("states when the shown results were computed, as a second line", () => {
    const shown: RunStatus = { kind: "shown", computedAt: "2026-10-10T14:56:00" };
    expect(runStatusText(shown)).toBe("Last Data Refresh");
    expect(runStatusWhen(shown)).toMatch(/Oct 10.*2:56/);
    expect(runStatusWhen({ kind: "shown" })).toBe("Time not recorded");
    expect(runStatusWhen({ kind: "changed" })).toBeUndefined();
  });
});

// APP-UPDATE-MODE — one checkable item. Unchecked is Manual; there is no Manual item to pick.
describe("the Automatic item (APP-UPDATE-MODE)", () => {
  const automatic = () => screen.getByRole("menuitemcheckbox", { name: /Automatic/ });

  it("is unchecked in Manual, a plain row with no tick and no form control, and offers no Manual item", () => {
    renderPill({ updateMode: "paused" });
    fireEvent.click(trigger());
    expect(automatic()).toHaveAttribute("aria-checked", "false");
    expect(automatic()).not.toHaveClass("on");
    expect(automatic().querySelector(".tick, .box, .dot, input")).toBeNull();
    expect(screen.queryByText("Manual")).toBeNull();
  });

  it("is checked, with the accent wash and the tick, in Automatic", () => {
    renderPill({ updateMode: "live", environments: [environment()], environment: "example" });
    expect(trigger()).toHaveAttribute("title", "example · Shared Serverless · Automatic\nNot computed. Press Refresh");
    fireEvent.click(trigger());
    expect(automatic()).toHaveAttribute("aria-checked", "true");
    expect(automatic()).toHaveClass("on");
    expect(automatic().querySelector(".tick")).not.toBeNull();
  });

  it("toggles between Automatic and Manual", () => {
    const onUpdateModeChange = vi.fn();
    const { unmount } = renderPill({ onUpdateModeChange });
    fireEvent.click(trigger());
    fireEvent.click(automatic());
    expect(onUpdateModeChange).toHaveBeenCalledWith("live");
    unmount();
    renderPill({ updateMode: "live", onUpdateModeChange });
    fireEvent.click(trigger());
    fireEvent.click(automatic());
    expect(onUpdateModeChange).toHaveBeenLastCalledWith("paused");
  });
});

// DOC-ENVIRONMENT-PICKER — an environment row's subtitle says whether it is the default and which rules its tags
// break. Nothing else is printed there: the catalog names describe the record, not the data.
function environment(over: Partial<EnvironmentRecord> = {}): EnvironmentRecord {
  return { name: "example", default: false, catalogs: ["acme_example"], ...over };
}

describe("DOC-ENVIRONMENT-PICKER environment subtitles", () => {
  it("prints the default mark under the environment's name", () => {
    renderPill({ environments: [environment({ default: true })] });
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
    const row = screen.getByRole("option", { name: /example/ });
    expect(row).toHaveTextContent("Default");
  });

  it("says which rules an environment breaks (CLIENT-ENVIRONMENT)", () => {
    renderPill({ environments: [environment({ problems: ["no data table", "no schema has cql_databricks_role = draft"] })] });
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
    const row = screen.getByRole("option", { name: /example/ });
    expect(row).toHaveTextContent("Cannot be used: no data table; no schema has cql_databricks_role = draft");
  });

  it("says nothing rather than describing the catalogs when there is nothing to say", () => {
    renderPill({ environments: [environment()] });
    fireEvent.click(trigger());
    fireEvent.click(screen.getByRole("button", { name: /^Environment:/ }));
    const row = screen.getByRole("option", { name: /example/ });
    expect(row.querySelector(".bl")).toBeNull();
    expect(row).not.toHaveTextContent("acme_example");
  });
});

// APP-COMPUTE-ACTIVITY — the trigger reports how far a run has got, so the reader does not have to open the
// pill to find out whether waiting is worth it. The hairline is painted from
// `--run-pct`, so these assert the property rather than a rendered pixel.
describe("run hairline on the collapsed trigger (APP-COMPUTE-ACTIVITY)", () => {
  const pct = () => trigger().style.getPropertyValue("--run-pct");

  it("states the progress it was given while running", () => {
    renderPill({ running: true, progress: 0.42 });
    expect(pct()).toBe("42%");
  });

  it("paints nothing when nothing is running", () => {
    renderPill({ running: false, progress: 0.42 });
    expect(pct()).toBe("");
  });

  it("states ABSENCE rather than zero when a run carries no figure", () => {
    // SPEC-METRIC — an unset property leaves the track empty; `0%` would be the claim "no progress yet",
    // which is a different assertion from "this stage has no count to report".
    renderPill({ running: true, progress: null });
    expect(pct()).toBe("");
  });
});

describe("figureStatus (APP-COMPUTE-ACTIVITY)", () => {
  const shown: ExecStatus = { tone: "good", head: "Last Data Refresh", text: "Dec 13, 2:14 PM" };
  const step: ExecStatus = { tone: "running", head: "Running", text: "counting results…" };

  it("keeps working while the figures load, and says shown only once they have", () => {
    expect(figureStatus(shown, { running: false, loading: true, error: null }))
      .toEqual({ tone: "running", text: "Loading figures…" });
    expect(figureStatus(shown, { running: false, loading: false, error: null })).toBe(shown);
  });

  it("is a failed status when a figure read fails", () => {
    expect(figureStatus(shown, { running: false, loading: false, error: "warehouse unavailable" }))
      .toEqual({ tone: "failed", text: "Figures failed to load" });
  });

  it("leaves a run's own step alone while it runs", () => {
    expect(figureStatus(step, { running: true, loading: true, error: "old failure" })).toBe(step);
  });
});
