// APP-EXEC-PARAMS / PIPE-MEASUREMENT-PERIOD — the parameter bar renders a LIST as dropdowns: each shows its
// current value and lists the options the parameter offers. These pin three things: the value a reader
// sees, the options a reader can pick, and that the options are only the periods the data covers.
//
// The bar is written against the list, so a second parameter must reach it without the bar learning what
// it is. `extraParam` stands in for the ones a measure package will declare.

import { render, screen, fireEvent, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ExecParamBar } from "./ExecParamBar.tsx";
import { PERIOD_YEAR_COUNT, periodLabel, periodParam, periodYears, type ExecParam } from "./model.ts";

/** A second parameter, standing in for the ones a measure package will declare. */
function extraParam(over: Partial<ExecParam> = {}): ExecParam {
  return {
    id: "ageBand", label: "Age band", value: "adult",
    options: [{ id: "peds", label: "0–17" }, { id: "adult", label: "18–64" }, { id: "senior", label: "65+" }],
    onChange: vi.fn(),
    ...over,
  };
}

/** The measurement period's dropdown: its group, then its trigger, which names the value. */
const period = () => screen.getByRole("group", { name: "Measurement period" });
const periodTrigger = () => screen.getByRole("button", { name: "Measurement period: CY 2024" });

describe("ExecParamBar (APP-EXEC-PARAMS)", () => {
  it("shows the current value of every parameter it is given", () => {
    render(<ExecParamBar params={[periodParam(2024, vi.fn()), extraParam()]} />);
    expect(periodTrigger()).toHaveTextContent("CY 2024");
    expect(screen.getByRole("button", { name: "Age band: 18–64" })).toHaveTextContent("18–64");
  });

  it("gives each parameter one dropdown, whatever the parameter is", () => {
    render(<ExecParamBar params={[periodParam(2024, vi.fn()), extraParam()]} />);
    const groups = screen.getAllByRole("group");
    expect(groups.map((g) => g.getAttribute("aria-label"))).toEqual(["Measurement period", "Age band"]);
  });

  it("names the parameter on the trigger, and does not print the name beside the value", () => {
    render(<ExecParamBar params={[periodParam(2024, vi.fn())]} />);
    expect(periodTrigger()).toHaveAttribute("title", "Measurement period: CY 2024");
    expect(period()).not.toHaveTextContent("Measurement period");
  });

  it("lists the options the parameter offers when the trigger opens it", () => {
    render(<ExecParamBar params={[periodParam(2024, vi.fn())]} />);
    fireEvent.click(periodTrigger());
    const list = screen.getByRole("listbox", { name: "Measurement period" });
    const offered = within(list).getAllByRole("option").map((o) => o.textContent);
    expect(offered).toEqual(periodYears().map(periodLabel));
  });

  it("marks the current value as selected in the list", () => {
    render(<ExecParamBar params={[periodParam(2024, vi.fn())]} />);
    fireEvent.click(periodTrigger());
    expect(screen.getByRole("option", { name: "CY 2024" })).toHaveAttribute("aria-selected", "true");
    expect(screen.getByRole("option", { name: "CY 2025" })).toHaveAttribute("aria-selected", "false");
  });

  it("sets the period to the year picked, as a number, and closes", () => {
    const onChange = vi.fn();
    render(<ExecParamBar params={[periodParam(2024, onChange)]} />);
    fireEvent.click(periodTrigger());
    fireEvent.click(screen.getByRole("option", { name: "CY 2022" }));
    expect(onChange).toHaveBeenCalledWith(2022);
    expect(screen.queryByRole("listbox", { name: "Measurement period" })).toBeNull();
  });

  it("sets any other parameter through its own setter", () => {
    const onChange = vi.fn();
    render(<ExecParamBar params={[extraParam({ onChange })]} />);
    fireEvent.click(screen.getByRole("button", { name: "Age band: 18–64" }));
    fireEvent.click(screen.getByRole("option", { name: "65+" }));
    expect(onChange).toHaveBeenCalledWith("senior");
  });

  it("offers only the periods the data covers: the current year and the four before it", () => {
    // PIPE-MEASUREMENT-PERIOD — the rule the stepper it replaced kept: no future period, and no period
    // further back than the window the bar offers. A year outside it is not an option at all.
    const years = periodYears();
    expect(years).toHaveLength(PERIOD_YEAR_COUNT);
    expect(years[0]).toBe(new Date().getFullYear());
    expect(years[years.length - 1]).toBe(new Date().getFullYear() - PERIOD_YEAR_COUNT + 1);

    const param = periodParam(years[0]!, vi.fn());
    expect(param.options.map((o) => o.id)).toEqual(years.map(String));
  });
});
