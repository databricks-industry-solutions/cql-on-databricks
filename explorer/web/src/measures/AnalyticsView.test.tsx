// APP-ANALYTICS — the Analytics view renders the server's figures and asks the questions the page derived.
// Synthetic ExampleMeasure figures; the library client is mocked, so only the view is under test.

import { fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AnalyticsView, type AnalyticsSection } from "./AnalyticsView.tsx";
import { AnalyticsNav, analyticsSection } from "./AnalyticsNav.tsx";
import { closeTab, openTab } from "./journeyTabs.ts";
import { PatientJourney } from "./PatientJourney.tsx";
import { logicFacts } from "./analyticsLogic.ts";
import { daysLeft, percentile, rateChange, valueSetReads, type StandingDto } from "./analytics.ts";
import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import type { CohortFlowDto, FlowGateRequest } from "./specFlow.ts";
import type { SweepFrame } from "../run-client.ts";

const client = vi.hoisted(() => ({
  fetchStrata: vi.fn(),
  fetchComparison: vi.fn(),
  fetchMembers: vi.fn(),
  fetchMemberDetail: vi.fn(),
  fetchValueSetHits: vi.fn(),
  fetchMovement: vi.fn(),
  fetchTimeline: vi.fn(),
  fetchStanding: vi.fn(),
  fetchFitness: vi.fn(),
  fetchRateAtRisk: vi.fn(),
  fetchStratumCombinations: vi.fn(),
  fetchMemberWindows: vi.fn(),
}));
vi.mock("../library-client.ts", () => client);
afterEach(() => vi.clearAllMocks());

const M = "ExampleMeasure";
const entry = (name: string, returns = "Boolean") => ({
  key: `${M}::${name}`, name, kind: "define" as const, library: M, eliminated: false, domId: name,
  variants: [{ params: [], returns, body: "" }],
});
const MODEL = {
  root: M,
  populations: [entry("Initial Population"), entry("Denominator"), entry("Numerator")],
  libraries: [{ name: M, isRoot: true, resolved: true,
                entries: [entry("Example Criterion A"), entry("Example Criterion B"),
                          entry("Readings", "List<FHIR.Observation>"), entry("Latest Systolic", "Quantity")] }],
  names: new Set<string>(), liveNames: new Set<string>(), graph: {} as never,
} as unknown as SpecModel;
const SCOPE = { environment: "default", periodStart: "2026-01-01", periodEnd: "2026-12-31", draft: "d",
                resultSet: {} as never };
const GATES: FlowGateRequest[] = [{ stage: "Numerator", stageLibrary: M, base: "Denominator", baseLibrary: M,
  polarity: "all-of", criteria: [{ library: M, name: "Example Criterion A" }, { library: M, name: "Example Criterion B" }] }];
const FLOW: CohortFlowDto = { library: M, version: "1.0.0", provenance: "run", generated: "", gates: [{
  stage: "Numerator", library: M, base: "Denominator", polarity: "all-of", entered: 600, reached: 300, passed: 300,
  multiple: 100, criteria: [{ library: M, define: "Example Criterion A", decisive: 120, anyCause: 220 },
                            { library: M, define: "Example Criterion B", decisive: 80, anyCause: 180 }],
  combinations: [{ failed: [0], subjects: 120 }, { failed: [0, 1], subjects: 100 }, { failed: [1], subjects: 80 }] }] };
const FUNNEL = { total: 1000, readout: null, stages: [
  { name: "Initial Population", count: 600, pct: 60 }, { name: "Denominator", count: 600, pct: 60 },
  { name: "Numerator", count: 300, pct: 30 }] };
/** Synthetic ELM: `Readings` retrieves Observations looking back two years from the period's start, `Latest Systolic`
 *  is built from them, and `Example Criterion B` compares it with 140 mm[Hg]. */
const FHIR = (t: string) => `{http://hl7.org/fhir}${t}`;
const MP = { type: "ParameterRef", name: "Measurement Period" };
const ELM = new Map<string, unknown>([[M, { library: { statements: { def: [
  { name: "Readings", expression: { type: "Query", source: [{ alias: "R", expression: { type: "Retrieve", dataType: FHIR("Observation") } }],
    where: { type: "IncludedIn", operand: [{ type: "Property", path: "effective" }, { type: "Interval",
      low: { type: "Subtract", operand: [{ type: "Start", operand: MP }, { type: "Quantity", value: 2, unit: "years" }] },
      high: { type: "End", operand: MP } }] } } },
  { name: "Latest Systolic", expression: { type: "First", source: { type: "ExpressionRef", name: "Readings" } } },
  { name: "Example Criterion B", expression: { type: "Less", operand: [{ type: "ExpressionRef", name: "Latest Systolic" },
    { type: "Quantity", value: 140, unit: "mm[Hg]" }] } },
] } } }]]);
const OBSERVATION: SpecRetrieve = { key: "Observation|BP", type: "Observation", profiles: [], valueSet: "Blood Pressure",
  code: null, codeProperty: "code", mustSupport: ["code", "value"], usedBy: [{ define: "Readings", library: M, span: null }] };

function view(section: AnalyticsSection, over: Partial<Parameters<typeof AnalyticsView>[0]> = {}) {
  const sweep = vi.fn().mockResolvedValue(undefined);
  render(<AnalyticsView library={M} version="1.0.0" unavailable={null} scope={SCOPE} environment="default"
    periodStart="2026-01-01" periodEnd="2026-12-31" scoring="proportion" model={MODEL} elmByLibrary={new Map()}
    funnel={FUNNEL} readout={{ kind: "rate", value: 0.5, numerator: 300, base: 600 }} flow={FLOW}
    gates={GATES} retrieves={[]} valueSets={[]} loading={false} running={false} section={section}
    lens={null} sweep={sweep} {...over} />);
  return { sweep };
}

describe("the Analytics view (APP-ANALYTICS, APP-ANALYTICS-NAV)", () => {
  it("reads the section from the URL token, defaulting to Overview", () => {
    expect(analyticsSection("journey")).toBe("journey");
    expect(analyticsSection(null)).toBe("overview");
    expect(analyticsSection("elsewhere")).toBe("overview");
  });

  it("lists the sections as roots with their cards under them, and a root or a card opens the section", () => {
    const onSection = vi.fn();
    render(<AnalyticsNav section="overview" onSection={onSection} size="normal" onSize={vi.fn()} />);
    const nav = screen.getByRole("navigation", { name: "Analytics sections" });
    expect(within(nav).getByRole("button", { name: "Overview" })).toHaveAttribute("aria-current", "page");
    fireEvent.click(within(nav).getByRole("button", { name: "Compare" }));
    expect(onSection).toHaveBeenLastCalledWith("compare");
    fireEvent.click(within(nav).getByRole("button", { name: "Records by month" }));
    expect(onSection).toHaveBeenLastCalledWith("fitness");
  });

  it("asks for a run in a section that reads results, and not in one that reads the data", () => {
    view("overview", { scope: null });
    expect(screen.getByText(/Refresh to run it in this environment/)).toBeInTheDocument();
  });

  it("leads the Overview with the rate and the open gaps, and lists the decisive criteria (APP-DECISIVE-COUNT)", () => {
    view("overview");
    expect(screen.getByRole("heading", { name: "Overview" })).toBeInTheDocument();
    expect(screen.getByText("50.0%")).toBeInTheDocument();
    expect(screen.getByText("Open gaps").parentElement).toHaveTextContent("300");
    const drops = screen.getByLabelText("Numerator: 300 of 600 did not pass");
    expect(within(drops).getByText(/Example Criterion A/).closest(".chip")).toHaveTextContent("120");
    expect(within(drops).getByText(/Two or more/)).toHaveTextContent("100");
  });
});

describe("Rate at risk (APP-RATE-AT-RISK)", () => {
  it("checks the types the Numerator's criteria read, and counts only the patients a thin month could move", async () => {
    // May 2026 has no record, against 40 in May 2025.
    const months = [2025, 2026].flatMap((y) => Array.from({ length: 12 }, (_, i) => ({
      month: `${y}-${String(i + 1).padStart(2, "0")}`, records: y === 2026 && i === 4 ? 0 : 40 })));
    client.fetchFitness.mockResolvedValue({ types: [{ type: "Observation", records: 440, datedBy: ["effective"], months,
      undated: 0, elements: [] }] });
    client.fetchRateAtRisk.mockResolvedValue({ numerator: 300, notMet: 300, atRisk: 30, base: 600 });
    view("overview", { retrieves: [OBSERVATION], elmByLibrary: ELM });
    expect(await screen.findByText("Up to 55.0%")).toBeInTheDocument();
    expect(client.fetchFitness.mock.calls[0]!.slice(3, 5)).toEqual(["2026-12-31", 24]);
    // Only Example Criterion B reads Observations, through Latest Systolic and Readings.
    expect(client.fetchRateAtRisk.mock.calls[0]![3]).toMatchObject({ risky: [1], polarity: "all-of" });
    expect(screen.getByText(/thin in May 2026/)).toBeInTheDocument();
  });

  it("states the reported rate stands when no type the Numerator reads has a thin month", async () => {
    client.fetchFitness.mockResolvedValue({ types: [{ type: "Observation", records: 480, datedBy: ["effective"],
      months: [{ month: "2026-01", records: 40 }], undated: 0, elements: [] }] });
    view("overview", { retrieves: [OBSERVATION], elmByLibrary: ELM });
    expect(await screen.findByText(/so the reported rate stands/)).toBeInTheDocument();
    expect(client.fetchRateAtRisk).not.toHaveBeenCalled();
  });
});

describe("Breakdowns (APP-RATE-BY-STRATUM, APP-FAILURE-COMBINATIONS)", () => {
  it("scores each stratum with its own base and draws each failure combination", async () => {
    client.fetchStrata.mockResolvedValue({ cuts: [{ id: "age", label: "Age band", bins: [
      { bin: "18–45", score: { scoring: "proportion", kind: "rate", value: 0.25, numerator: 1, base: 4, provenance: "run" } },
      { bin: "45–65", score: { scoring: "proportion", kind: "rate", numerator: 0, base: 0, provenance: "run" } }] }] });
    client.fetchStratumCombinations.mockResolvedValue({ cuts: [] });
    view("breakdowns");
    expect(await screen.findByText("Age band")).toBeInTheDocument();
    expect(client.fetchStrata).toHaveBeenCalledWith(M, "1.0.0", SCOPE, "proportion");
    expect(screen.getByText("25.0%")).toBeInTheDocument();
    expect(screen.getByText("No base")).toBeInTheDocument();
    expect(screen.getAllByLabelText("fails Example Criterion B")).toHaveLength(2);
  });
});

describe("Failure sets by group (APP-FAILURE-COMBINATIONS-BY-STRATUM)", () => {
  it("shades each group's share of a failure set against the gate's share, and leaves a small group unshaded", async () => {
    client.fetchStrata.mockResolvedValue({ cuts: [] });
    client.fetchStratumCombinations.mockResolvedValue({ cuts: [{ id: "sex", label: "Sex", bins: [
      { bin: "female", entered: 400, combinations: [{ failed: [0], subjects: 100 }, { failed: [1], subjects: 20 }] },
      { bin: "male", entered: 10, combinations: [{ failed: [0], subjects: 5 }] }] }] });
    view("breakdowns");
    const grid = await screen.findByRole("table", { name: "Failure sets by Sex" });
    expect(client.fetchStratumCombinations.mock.calls[0]![3]).toEqual(GATES[0]);
    // Overall, 120 of 600 failed A alone (20%). Among women 100 of 400 did (25%): above the overall share.
    expect(within(grid).getByText("25%")).toHaveClass("up");
    expect(within(grid).getByText("5%")).toHaveClass("down");
    expect(within(grid).getByText("50%")).toHaveClass("few");
  });
});

describe("Compare (APP-COMPARE-DEFINES)", () => {
  it("puts its pickers at the top and compares the two picked defines", async () => {
    client.fetchComparison.mockResolvedValue({ aOnly: 708, both: 560, bOnly: 0 });
    view("compare");
    const filters = screen.getByRole("group", { name: "Defines to compare" });
    const [a, b] = within(filters).getAllByRole("combobox");
    fireEvent.change(a!, { target: { value: `${M}::Example Criterion A` } });
    fireEvent.change(b!, { target: { value: `${M}::Example Criterion B` } });
    expect(await screen.findByText("1,268 meet Example Criterion A. 560 meet Example Criterion B.", { exact: false }))
      .toBeInTheDocument();
    expect(client.fetchComparison).toHaveBeenCalledWith(M, "1.0.0", SCOPE, { library: M, name: "Example Criterion A" },
                                                        { library: M, name: "Example Criterion B" }, null);
  });
});

describe("Trends (APP-ROLLING-WINDOWS, APP-RATE-MOVEMENT)", () => {
  it("runs the windows on request, draws each window's rate, and splits the move between the last two", async () => {
    client.fetchMovement.mockResolvedValue({ transitions: [
      { from: "numerator", to: "numerator", subjects: 50 }, { from: "not-met", to: "numerator", subjects: 7 },
      { from: "numerator", to: "not-met", subjects: 3 }, { from: "absent", to: "numerator", subjects: 4 },
      { from: "numerator", to: "absent", subjects: 2 }] });
    const rate = (v: number) => ({ scoring: "proportion", kind: "rate", value: v, numerator: 10, base: 20 });
    const sweep = vi.fn(async (_n: number, _step: "month" | "year", onFrame: (f: SweepFrame) => void) => {
      onFrame({ stage: "planned", windows: [{ periodStart: "2025-12-01", periodEnd: "2026-11-30" },
                                            { periodStart: "2026-01-01", periodEnd: "2026-12-31" }] });
      onFrame({ stage: "window", window: 0, draft: "d0", resultSet: { a: 0 } as never, score: rate(0.4) });
      onFrame({ stage: "window", window: 1, draft: "d1", resultSet: { a: 1 } as never, score: rate(0.5) });
      onFrame({ stage: "done" });
    });
    view("trends", { sweep });
    fireEvent.click(screen.getByRole("button", { name: "Compute windows" }));
    expect(sweep.mock.calls[0]!.slice(0, 2)).toEqual([12, "month"]);
    expect(await screen.findByRole("img", { name: "The measure's rate in each window" })).toBeInTheDocument();
    expect(await screen.findByText("Still in the base, now met")).toBeInTheDocument();
    // Who moved: a Sankey band per move, with the matrix under it.
    const sankey = screen.getByRole("img", { name: /Who moved from the window ending nov 2026 to the window ending dec 2026/i });
    expect(sankey.querySelectorAll("path.band")).toHaveLength(5);
    expect(within(sankey).getByText("Not met to Numerator: 7 patients")).toBeInTheDocument();
    expect(sankey.querySelector("path.band.numerator.stay")).not.toBeNull();
    expect(client.fetchMovement.mock.calls[0]![5]).toEqual(
      { periodStart: "2025-12-01", periodEnd: "2026-11-30", draft: "d0", resultSet: { a: 0 } });
  });

  it("steps a period shorter than a year a year at a time, so each window is the same season", () => {
    const { sweep } = view("trends", { periodStart: "2026-10-01", periodEnd: "2027-03-31" });
    expect(screen.getByRole("combobox", { name: "Step" })).toHaveValue("year");
    fireEvent.click(screen.getByRole("button", { name: "Compute windows" }));
    expect(sweep.mock.calls[0]!.slice(0, 2)).toEqual([5, "year"]);
  });

  it("splits the change in the Numerator into exact counts of patients", () => {
    const change = rateChange([
      { from: "numerator", to: "numerator", subjects: 50 }, { from: "not-met", to: "numerator", subjects: 7 },
      { from: "numerator", to: "not-met", subjects: 3 }, { from: "absent", to: "numerator", subjects: 4 },
      { from: "numerator", to: "excluded", subjects: 2 }, { from: "not-met", to: "not-met", subjects: 30 }]);
    expect(change.numerator).toEqual({ before: 55, after: 61, left: 2, nowFail: 3, nowPass: 7, joined: 4 });
    const n = change.numerator;
    expect(n.before - n.left - n.nowFail + n.nowPass + n.joined).toBe(n.after);
  });
});

describe("Patient Journey (APP-MEMBER-LIST, APP-PATIENT-TABS, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING)", () => {
  const members = { total: 2, members: [
    { id: "pt-1", populations: ["Initial Population", "Denominator"], criteria: [true, false], landing: "not-met" },
    { id: "pt-2", populations: ["Initial Population", "Denominator", "Numerator"], criteria: [true, true], landing: "numerator" }] };

  it("keeps the list beside the open patient, opens each one in a tab, and reads their case", async () => {
    client.fetchMembers.mockResolvedValue(members);
    client.fetchMemberDetail.mockResolvedValue({ subject: "pt-1", values: [
      { library: M, define: "Numerator", met: false, value: false },
      { library: M, define: "Example Criterion A", met: true, value: true },
      { library: M, define: "Example Criterion B", met: false, value: false },
      { library: M, define: "Readings", met: true, value: [{}], elements: 3 }] });
    client.fetchTimeline.mockResolvedValue({ subject: "pt-1", types: [{ type: "Observation", total: 1, dated: true, records: [
      { type: "Observation", id: "o1", date: "2026-03-02", codes: [], valueSets: ["Blood Pressure"],
        defines: [{ library: M, name: "Readings" }] }] }] });
    client.fetchStanding.mockResolvedValue({ subject: "pt-1", standings: [{ library: M, define: "Latest Systolic",
      kind: "quantity", value: 150, unit: "mm[Hg]", patients: 10, below: 7, equal: 1, low: 100, high: 180, bins: [1, 2, 3] }] });
    view("journey", { retrieves: [OBSERVATION] });
    fireEvent.click(await screen.findByRole("button", { name: "pt-1" }));
    expect(client.fetchMembers).toHaveBeenCalledWith(M, "1.0.0", SCOPE, expect.objectContaining({
      landing: "not-met", limit: 25, criteria: [{ library: M, name: "Example Criterion A" }, { library: M, name: "Example Criterion B" }] }));
    expect(await screen.findByRole("tab", { name: "pt-1" })).toHaveAttribute("aria-selected", "true");
    expect(await screen.findByText("3 records")).toBeInTheDocument();
    // The Numerator gate names the criterion that kept the patient out.
    expect(await screen.findByText(/kept out by/)).toHaveTextContent("Example Criterion B");
    expect(await screen.findByRole("img", { name: "Timeline of 1 records" })).toBeInTheDocument();
    expect(await screen.findByText("75th percentile")).toBeInTheDocument();
    // The timeline asks for the records the measure reads, marked by the defines that hold them.
    expect(client.fetchTimeline.mock.calls[0]![5]).toEqual([{ library: M, name: "Readings" }]);
    expect(client.fetchStanding.mock.calls[0]![4]).toEqual([{ library: M, name: "Readings", kind: "count" },
                                                            { library: M, name: "Latest Systolic", kind: "quantity" }]);
    // APP-PATIENT-PEERS — the gate's crosstab: 80 patients fail Example Criterion B alone.
    expect(screen.getByText(/80 patients, this one included, fail exactly this set/)).toBeInTheDocument();
    // The list stays: a second patient opens beside the first.
    fireEvent.click(screen.getByRole("button", { name: "pt-2" }));
    expect(await screen.findByRole("tab", { name: "pt-2" })).toHaveAttribute("aria-selected", "true");
    expect(screen.getByRole("tab", { name: "pt-1" })).toHaveAttribute("aria-selected", "false");
  });

  it("reads the case by the ELM's rules: thresholds, asserted and inferred features, evidence, requests, windows", async () => {
    client.fetchMemberDetail.mockResolvedValue({ subject: "pt-1", values: [] });
    client.fetchTimeline.mockResolvedValue({ subject: "pt-1", types: [
      { type: "Observation", total: 1, dated: true, records: [
        { type: "Observation", id: "o1", date: "2026-03-02", codes: [], valueSets: [], basedOn: ["ServiceRequest/sr1"],
          defines: [{ library: M, name: "Readings" }] }] },
      { type: "ServiceRequest", total: 2, dated: true, records: [
        { type: "ServiceRequest", id: "sr1", date: "2026-02-20", codes: [], valueSets: [], defines: [] },
        { type: "ServiceRequest", id: "sr2", date: "2026-05-01", codes: [], valueSets: [], defines: [] }] }] });
    client.fetchStanding.mockResolvedValue({ subject: "pt-1", standings: [{ library: M, define: "Latest Systolic",
      kind: "quantity", value: 152, unit: "mm[Hg]", patients: 10, below: 9, equal: 1, low: 100, high: 160, bins: [1] }] });
    client.fetchMemberWindows.mockResolvedValue({ subject: "pt-1", landings: ["absent", "not-met"] });
    const windows = ["2025-12-31", "2026-12-31"].map((end) => ({ periodStart: "x", periodEnd: end,
      address: { periodStart: "x", periodEnd: end, draft: "d", resultSet: {} } }));
    const readings = { ...OBSERVATION, key: "o" };
    const request: SpecRetrieve = { ...OBSERVATION, key: "s", type: "ServiceRequest", valueSet: null, codeProperty: null };
    render(<PatientJourney library={M} version="1.0.0" scope={SCOPE} scoring="proportion" gates={GATES} model={MODEL}
      retrieves={[readings, request]} valueSets={[]} dates={new Map()} reaches={null}
      tabs={{ open: ["pt-1"], active: "pt-1" }} onTabs={vi.fn()}
      context={{ facts: logicFacts(ELM), flow: FLOW, windows }} />);
    // APP-PATIENT-STANDING — the threshold Example Criterion B compares Latest Systolic with.
    expect(await screen.findByText(/asks < 140 mm\[Hg\]/)).toHaveTextContent("12 mm[Hg] above it, so it does not hold");
    // APP-PATIENT-WINDOWS — absent from the first window, not met in the second.
    expect(await screen.findByRole("listitem", { name: /2026-12-31: Not met/ })).toBeInTheDocument();
    expect(client.fetchMemberWindows.mock.calls[0]![5]).toBe("pt-1");
    // APP-PATIENT-CARE-PLAN — one request has a record based on it, one has none.
    expect(await screen.findByText("Care plan")).toBeInTheDocument();
    expect(screen.getByText("Request no record is based on")).toBeInTheDocument();
    // APP-PATIENT-EVIDENCE — Readings looks back two years from the period's start.
    expect(screen.getByText("starts on or before 2028-03-02")).toBeInTheDocument();
    // APP-PATIENT-TIMELINE — Readings retrieves its own records, so it is asserted; picking it names what it feeds.
    fireEvent.click(screen.getByRole("button", { name: "Readings, asserted: show its records" }));
    expect(screen.getByText(/feeds/).closest("p")).toHaveTextContent("Readings feeds Latest Systolic.");
  });

  it("keeps at most eight tabs, closing the oldest that is not shown, and a closed tab hands over to its neighbour", () => {
    let tabs = { open: [] as string[], active: null as string | null };
    for (let i = 1; i <= 9; i++) tabs = openTab(tabs, `p${i}`);
    expect(tabs.open).toEqual(["p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9"]);
    expect(openTab(tabs, "p4").active).toBe("p4");
    expect(closeTab({ open: ["a", "b", "c"], active: "b" }, "b")).toEqual({ open: ["a", "c"], active: "c" });
  });

  it("counts half of a tie in a percentile", () => {
    const s = { patients: 10, below: 7, equal: 1, value: 1 } as StandingDto;
    expect(percentile(s)).toBe(0.75);
    expect(percentile({ ...s, value: undefined })).toBeNull();
  });
});

describe("Terminology (APP-VALUESET-HITS)", () => {
  const retrieve = (valueSet: string | null, codeProperty: string | null): SpecRetrieve => ({
    key: `Condition|${valueSet}`, type: "Condition", profiles: [], valueSet, code: null, codeProperty, mustSupport: [],
    usedBy: [{ define: "Has Hypertension", library: M, span: null }] });

  it("asks only about reads filtered by a declared value set, with its id and pinned version", () => {
    const reads = valueSetReads(
      [retrieve("Essential Hypertension", "code"), retrieve(null, null), retrieve("Undeclared", "code")],
      [{ name: "Essential Hypertension", oid: "http://example.org/vs/htn", version: "2026", library: M }]);
    expect(reads).toEqual([{ type: "Condition", path: "code", name: "Essential Hypertension",
                             id: "http://example.org/vs/htn", version: "2026" }]);
  });

  it("stacks each value set's hits by code system and charts the chosen one's hits by code", async () => {
    client.fetchValueSetHits.mockResolvedValue({ elements: [{ type: "Condition", path: "code", records: 50,
      systems: [{ system: "http://hl7.org/fhir/sid/icd-10-cm", records: 40, bound: true },
                { system: "http://example.org/local", records: 10, bound: false }],
      valueSets: [{ name: "Essential Hypertension", id: "x", expansion: 3, zeroHit: 2, otherRecords: 0,
                    systems: [{ system: "http://hl7.org/fhir/sid/icd-10-cm", codes: 2, records: 40 },
                              { system: "http://snomed.info/sct", codes: 1, records: 0 }],
                    hits: [{ system: "http://hl7.org/fhir/sid/icd-10-cm", code: "I10", records: 40 }] }] }] });
    view("terminology", { scope: null, retrieves: [retrieve("Essential Hypertension", "code")],
                          valueSets: [{ name: "Essential Hypertension", oid: "x", version: null, library: M }] });
    expect(await screen.findByLabelText("Essential Hypertension: hits by code system")).toHaveTextContent("ICD-10-CM 100%");
    expect(screen.getByText(/In no value set read here: local/)).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Hits by code: Essential Hypertension on Condition.code" })).toBeInTheDocument();
    expect(screen.getByText("2 codes in the expansion appear on no record.", { exact: false })).toBeInTheDocument();
  });
});

describe("Data Fitness (APP-DATA-FITNESS)", () => {
  it("reads the types the measure retrieves without a run, and shows months, fill and the history check", async () => {
    client.fetchFitness.mockResolvedValue({ types: [{ type: "Observation", records: 100, datedBy: ["effective"],
      months: [{ month: "2026-11", records: 40 }, { month: "2026-12", records: 0 }], undated: 0,
      earliest: "2019-01-01", latest: "2026-11-30", elements: [{ path: "code", filled: 100 }, { path: "value", filled: 30 }] }],
      history: { reaches: "2017-01-01", patients: 20, covered: 5 } });
    view("fitness", { scope: null, retrieves: [OBSERVATION] });
    expect(await screen.findByText("Records by month")).toBeInTheDocument();
    expect(client.fetchFitness.mock.calls[0]![2]).toEqual([{ type: "Observation", elements: ["code", "value"], dates: [] }]);
    expect(screen.getByText("30%")).toBeInTheDocument();
    expect(screen.getByText("25.0%")).toBeInTheDocument();
  });
});

describe("days left in the period", () => {
  it("counts to the period's last day and says nothing once it has passed", () => {
    expect(daysLeft("2026-12-31", new Date(2026, 11, 14))).toBe(17);
    expect(daysLeft("2026-12-31", new Date(2027, 0, 1))).toBeNull();
    expect(daysLeft(undefined)).toBeNull();
  });
});
