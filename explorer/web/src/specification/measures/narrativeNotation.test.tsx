// SPEC-NARRATIVE-NOTATION / SPEC-INLINE-CHART / SPEC-NARRATIVE-TAGS: what the client does with the narrative
// the server parsed: the root tags win over the Measure resource field by field, the new segments and blocks
// render, and a chart never shows a number the run did not produce.

import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { LibraryNarrative, NarratedText, SpecBlock, SpecificationOverlay } from "../library-client.ts";
import { axisOrder, HistogramChart, lineChip, Segments } from "./MeasureNarrative.tsx";
import { withRootTags } from "./specDocument.ts";
import type { MetricSet } from "./specMetrics.ts";

const prose = (text: string, tag: string, provenance: "authored" = "authored"): NarratedText =>
  ({ text, provenance, sourceTag: tag });

const resource = (): SpecificationOverlay => ({
  library: "Doc", version: "1.0.0", scoring: "proportion",
  overview: {
    description: { ...prose("From the resource.", "description"), author: "Example Steward" },
    intent: { statement: prose("Resource intent.", "intent"),
              clinicalRationale: prose("Resource rationale.", "clinicalRationale") },
    guidance: prose("Resource guidance.", "guidance"),
  },
  elements: {}, libraryOverviews: {},
});

const root = (overview: LibraryNarrative["overview"]): LibraryNarrative =>
  ({ library: "Doc", version: "1.0.0", overview, elements: {} });

describe("root-level tags reach the Overview (SPEC-NARRATIVE-TAGS)", () => {
  it("lets a tag win over the resource field it fills, field by field", () => {
    const merged = withRootTags(resource(), root({
      description: prose("From the tag.", "description"),
      scope: prose("Tag scope.", "scope"),
      nonGoals: [prose("Not a published measure.", "nonGoal")],
    }))!;
    expect(merged.overview.description?.text).toBe("From the tag.");
    // The resource's fields with no tag stay, so the fallback is per field.
    expect(merged.overview.intent?.statement?.text).toBe("Resource intent.");
    expect(merged.overview.intent?.clinicalRationale?.text).toBe("Resource rationale.");
    expect(merged.overview.guidance?.text).toBe("Resource guidance.");
    expect(merged.overview.scope?.inScope?.text).toBe("Tag scope.");
    expect(merged.overview.scope?.nonGoals?.map((n) => n.text)).toEqual(["Not a published measure."]);
    // Everything else on the overlay is the resource's.
    expect(merged.scoring).toBe("proportion");
  });

  it("keeps the resource as it is when the library has no root tags", () => {
    const r = resource();
    expect(withRootTags(r, root({}))).toBe(r);
    expect(withRootTags(r, null)).toBe(r);
  });

  it("builds an Overview from the tags alone when there is no Measure resource", () => {
    const merged = withRootTags(null, root({ howToRead: prose("Read the populations first.", "howToRead") }))!;
    expect(merged.library).toBe("Doc");
    expect(merged.overview.howToRead?.text).toBe("Read the populations first.");
    expect(merged.elements).toEqual({});
  });
});

describe("an embed's alt text stands in for a value the run did not produce (SPEC-METRIC-REF)", () => {
  it("shows the alt text in place of the absence mark for a figure and a chart", () => {
    const figure = { kind: "metric", library: "Doc", define: "Has Dx", grain: "subject", as: "count", alt: "not run yet" } as const;
    const chart = { kind: "chart", chart: "progress", library: "Doc", define: "Has Dx", grain: "subject", alt: "no bar yet" } as const;
    const { container } = render(<p><Segments segments={[figure, { kind: "text", text: " / " }, chart]} metrics={null} /></p>);
    expect(container.textContent).toBe("not run yet / no bar yet");
  });

  it("shows the alt text for a parameter with no value, and nothing without one", () => {
    const { container } = render(<p><Segments metrics={null}
      segments={[{ kind: "parameter", name: "Measurement Period", alt: "the chosen" }, { kind: "parameter", name: "Other" }]} /></p>);
    expect(container.textContent).toBe("the chosen");
  });
});

/** A metric set where `Has Dx` was met by 30 of the 120 patients it was counted among. */
function metrics(): MetricSet {
  return {
    provenance: "run", caveat: null, subjects: 120, scoring: "proportion", counts: {},
    byKey: new Map([["Doc::Has Dx", {
      subjects: 30, met: 30, elements: null, cohort: { name: "Denominator", subjects: 120 } }]]),
  } as unknown as MetricSet;
}

describe("inline charts are filled from the run (SPEC-INLINE-CHART)", () => {
  const progress = { kind: "chart", chart: "progress", library: "Doc", define: "Has Dx", grain: "subject" } as const;

  it("draws progress as the define's share of its base", () => {
    render(<p><Segments segments={[progress]} metrics={metrics()} /></p>);
    const bar = screen.getByRole("img", { name: /Has Dx: 25(\.0)?% of Denominator/ });
    expect(bar.querySelector(".fill")?.getAttribute("style")).toContain("width: 25%");
  });

  it("shows the absence mark, never a bar, with no run", () => {
    const { container } = render(<p><Segments segments={[progress]} metrics={null} /></p>);
    expect(container.querySelector(".mw-chart-progress")).toBeNull();
    expect(container.textContent).toBe("—");
  });

  it("draws progress on the scored Numerator as the reported rate, never its share of every patient", () => {
    // SPEC-REPORTED-RESULT — 7,380 counted of 100,000 is 7.4%, but the measure reports 4,643 of 7,263, 63.9%.
    const set = { ...metrics(), subjects: 100_000,
      readout: { kind: "rate", value: 4643 / 7263, numerator: 4643, base: 7263 },
      byKey: new Map([["Doc::Numerator", { subjects: 7380, met: 7380, elements: null, cohort: null }]]) } as unknown as MetricSet;
    const num = { ...progress, define: "Numerator" } as const;
    render(<p><Segments segments={[num]} metrics={set} /></p>);
    const bar = screen.getByRole("img", { name: "Numerator: 63.9% of the Denominator after removals" });
    expect(bar.querySelector(".fill")?.getAttribute("style")).toContain("width: 63.9");
    expect(bar.querySelector(".mw-chart-card")?.textContent).toContain("4,643 of 7,263 · the Denominator after removals");
    expect(bar).toHaveAttribute("tabindex", "0");
  });

  it("shows the absence mark for a histogram with no profile scope", () => {
    const hist = { ...progress, chart: "histogram", by: "age" } as const;
    const { container } = render(<p><Segments segments={[hist]} metrics={metrics()} /></p>);
    expect(container.querySelector(".mw-chart-hist")).toBeNull();
    expect(container.textContent).toBe("—");
  });
});

describe("a histogram reads in axis order (SPEC-INLINE-CHART)", () => {
  const bin = (label: string, count: number) => ({ label, count, share: count / 1000 });
  const cut = {
    id: "age", label: "Age band", grain: "subject", dimension: "age", unit: "patients",
    bins: [bin("45–65", 574), bin("65–75", 369), bin("18–45", 29), bin("0–18", 15), bin("75+", 13)],
  } as const;

  it("orders numeric bands low to high, and keeps any other cut as the profile gave it", () => {
    expect(axisOrder(cut.bins).map((b) => b.label)).toEqual(["0–18", "18–45", "45–65", "65–75", "75+"]);
    const sex = [bin("female", 1), bin("male", 2)];
    expect(axisOrder(sex).map((b) => b.label)).toEqual(["female", "male"]);
  });

  it("draws the bars in that order and lists every bin's count and share in its card", () => {
    const { container } = render(<p><HistogramChart define="Initial Population" cut={{ ...cut, bins: [...cut.bins] }} /></p>);
    const chart = screen.getByRole("img", { name: /^Initial Population, Age band: 0–18 1\.5%, 18–45 2\.9%/ });
    expect(chart).toHaveAttribute("tabindex", "0");
    const rows = [...container.querySelectorAll(".mw-chart-card .row")].map((r) => r.textContent);
    expect(rows[0]).toBe("0–18151.5%");
    expect(rows[2]).toBe("45–6557457.4%");
    expect(container.querySelector(".mw-chart-card .cap")?.textContent).toBe("1,000 patients");
  });
});

describe("line links keep their words (SPEC-INLINE-ANCHOR)", () => {
  it("labels a citation as a line chip", () => {
    expect(lineChip("3")).toBe("L3");
    expect(lineChip("2-5")).toBe("L2–5");
  });

  it("renders the phrase and hands its span to the section's citation", () => {
    const cited: string[] = [];
    render(<p><Segments metrics={null}
      segments={[{ kind: "text", text: "Readings " }, { kind: "span", text: "in the period", sourceSpan: "3-5" }]}
      cite={(span) => { if (span) cited.push(span); return <sup>{span}</sup>; }} /></p>);
    expect(screen.getByText(/Readings/).textContent).toBe("Readings in the period3-5");
    expect(cited).toEqual(["3-5"]);
  });
});

// Kept so a block kind added to the wire without a renderer fails to compile here first.
const _blocks: SpecBlock[] = [
  { block: "paragraph", segments: [{ kind: "text", text: "A later paragraph." }] },
  { block: "code", text: "Interval[18, 85]" },
  { block: "list", items: [{ text: "one" }] },
];
void _blocks;
