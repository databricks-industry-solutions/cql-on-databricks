// SPEC-NARRATIVE-NOTATION / SPEC-INLINE-CHART / SPEC-NARRATIVE-TAGS: what the client does with the narrative
// the server parsed: the root tags win over the Measure resource field by field, the new segments and blocks
// render, and a chart never shows a number the run did not produce.

import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { LibraryNarrative, NarratedText, SpecBlock, SpecificationOverlay } from "../library-client.ts";
import { listLabel, Segments } from "./MeasureNarrative.tsx";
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

describe("list markers state kind and quantifier (SPEC-NARRATIVE-NOTATION)", () => {
  it("labels each marker in the reader's words", () => {
    expect(listLabel({ kind: "include", quantifier: "all" })).toBe("Include: all of these");
    expect(listLabel({ kind: "exclude", quantifier: "any" })).toBe("Exclude: any one of these");
    expect(listLabel({ kind: "plain", quantifier: "any" })).toBe("Any one of these");
    expect(listLabel({ kind: "plain" })).toBe("");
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
    const bar = screen.getByRole("img", { name: /Has Dx: 25(\.0)?% of its base/ });
    expect(bar.querySelector(".fill")?.getAttribute("style")).toContain("width: 25%");
  });

  it("shows the absence mark, never a bar, with no run", () => {
    const { container } = render(<p><Segments segments={[progress]} metrics={null} /></p>);
    expect(container.querySelector(".mw-chart-progress")).toBeNull();
    expect(container.textContent).toBe("—");
  });

  it("shows the absence mark for a histogram with no profile scope", () => {
    const hist = { ...progress, chart: "histogram", by: "age" } as const;
    const { container } = render(<p><Segments segments={[hist]} metrics={metrics()} /></p>);
    expect(container.querySelector(".mw-chart-hist")).toBeNull();
    expect(container.textContent).toBe("—");
  });
});

describe("line links keep their words (SPEC-INLINE-ANCHOR)", () => {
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
  { block: "list", kind: "include", quantifier: "all", items: [{ text: "one" }] },
];
void _blocks;
