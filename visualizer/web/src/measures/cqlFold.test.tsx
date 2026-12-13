// SPEC-CQL-FOLD-ALL, SPEC-CQL-VIEW — the Specification's Expand / Collapse all CQL: every block at once, kept in a cookie per
// user, with a block's own toggle and a citation still winning.
import { fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import {
  CQL_FOLD_COOKIE, CqlFoldButton, cqlBlockOpen, readCqlFold, useCqlFoldState, writeCqlFold,
} from "./cqlFold.tsx";

const clearCookie = () => { document.cookie = `${CQL_FOLD_COOKIE}=; Max-Age=0; Path=/`; };
afterEach(clearCookie);

describe("the fold cookie (SPEC-CQL-FOLD-ALL)", () => {
  it("reads only its own two values", () => {
    expect(readCqlFold("")).toBeNull();
    expect(readCqlFold(`other=1; ${CQL_FOLD_COOKIE}=expanded`)).toBe("expanded");
    expect(readCqlFold(`${CQL_FOLD_COOKIE}=collapsed`)).toBe("collapsed");
    expect(readCqlFold(`${CQL_FOLD_COOKIE}=sideways`)).toBeNull();
  });

  it("writes the browser cookie and reads it back", () => {
    writeCqlFold("expanded");
    expect(readCqlFold()).toBe("expanded");
    writeCqlFold("collapsed");
    expect(readCqlFold()).toBe("collapsed");
  });
});

describe("whether a block is open (SPEC-CQL-FOLD-ALL, SPEC-CQL-VIEW)", () => {
  const base = { cited: false, toggled: null, fold: null, hasProse: true } as const;

  it("follows SPEC-CQL-VIEW until the reader sets a fold", () => {
    expect(cqlBlockOpen(base)).toBe(false);
    expect(cqlBlockOpen({ ...base, hasProse: false })).toBe(true);
  });

  it("follows the fold over the prose rule", () => {
    expect(cqlBlockOpen({ ...base, fold: "expanded" })).toBe(true);
    expect(cqlBlockOpen({ ...base, hasProse: false, fold: "collapsed" })).toBe(false);
  });

  it("lets the block's own toggle, then a citation, win over the fold", () => {
    expect(cqlBlockOpen({ ...base, fold: "expanded", toggled: false })).toBe(false);
    expect(cqlBlockOpen({ ...base, fold: "collapsed", toggled: false, cited: true })).toBe(true);
  });
});

function Harness() {
  const { state, toggle } = useCqlFoldState();
  return <><CqlFoldButton fold={state.fold} onToggle={toggle} /><output>{`${state.fold}:${state.epoch}`}</output></>;
}

describe("the bar's button (SPEC-CQL-FOLD-ALL)", () => {
  it("starts from the cookie, says what a press does, and saves each press", () => {
    writeCqlFold("expanded");
    render(<Harness />);
    const button = screen.getByRole("button", { name: "Collapse all CQL" });
    expect(button).toHaveAttribute("aria-pressed", "true");
    fireEvent.click(button);
    expect(screen.getByRole("button", { name: "Expand all CQL" })).toHaveAttribute("aria-pressed", "false");
    expect(readCqlFold()).toBe("collapsed");
    expect(screen.getByRole("status").textContent).toBe("collapsed:1");
  });

  it("offers Expand all when the reader has set nothing", () => {
    render(<Harness />);
    expect(screen.getByRole("button", { name: "Expand all CQL" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Expand all CQL" }));
    expect(readCqlFold()).toBe("expanded");
  });

  it("keeps its place when disabled, says why, and ignores a press", () => {
    render(<CqlFoldButton fold={null} onToggle={() => { throw new Error("pressed"); }} disabled />);
    const button = screen.getByRole("button", { name: "Expand all CQL" });
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute("title", "Expand all CQL: in the Specification view");
    fireEvent.click(button);
    expect(readCqlFold()).toBeNull();
  });
});
