// EXPLORER-TOP-BAR, APP-HOME — the Specification Explorer's left zone in the shared bar: the Open button, then the open measure.

import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";
import { TopBar } from "@cql-databricks/ui-kit/TopBar.tsx";
import type { Definition } from "../catalog.ts";
import { OpenControl } from "./OpenPalette.tsx";

const DEFINITION: Definition = {
  id: "ExampleMeasure@0.0.006", name: "ExampleMeasure", version: "0.0.006", location: "store:k.measures",
  title: "Example Measure",
  cat: "measure", src: "v0.0.006", status: "pub", stat: "Ready to run", statk: "",
  mine: true, meta: "", desc: "",
};

function renderBar(props: Partial<Parameters<typeof TopBar>[0]> = {}) {
  return render(<MemoryRouter><TopBar theme="system" onThemeChange={() => {}} {...props} /></MemoryRouter>);
}

describe("the Specification Explorer in the bar (EXPLORER-TOP-BAR)", () => {
  it("leads the left zone with the Open button, then the open measure (APP-HOME)", () => {
    const { container } = renderBar({
      crumb: <OpenControl definition={DEFINITION} definitions={[]} at={null} environment={null} onOpen={() => {}} onOpenPage={() => {}} />,
    });
    const left = container.querySelector(".mw-bz-left nav")!;
    expect(left.firstElementChild).toBe(screen.getByRole("button", { name: "Open" }));
    expect(screen.getByText("Example Measure")).toBeTruthy();
  });

});
