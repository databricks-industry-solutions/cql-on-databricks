// APP-ANALYTICS — the Analytics view renders the server's figures and asks the questions the page derived.
// Synthetic ExampleMeasure figures; the library client is mocked, so only the view is under test.

import { fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AnalyticsView, analyticsSection, type AnalyticsSection } from "./AnalyticsView.tsx";
import { daysLeft, valueSetReads } from "./analytics.ts";
import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import type { CohortFlowDto, FlowGateRequest } from "./specFlow.ts";

const client = vi.hoisted(() => ({
  fetchStrata: vi.fn(),
  fetchComparison: vi.fn(),
  fetchMembers: vi.fn(),
  fetchMemberDetail: vi.fn(),
  fetchValueSetHits: vi.fn(),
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
                entries: [entry("Example Criterion A"), entry("Example Criterion B"), entry("Readings", "List<Observation>")] }],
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

function view(section: AnalyticsSection, over: Partial<Parameters<typeof AnalyticsView>[0]> = {}) {
  const onSection = vi.fn();
  render(<AnalyticsView library={M} version="1.0.0" unavailable={null} scope={SCOPE} scoring="proportion"
    model={MODEL} funnel={FUNNEL} readout={{ kind: "rate", value: 0.5, numerator: 300, base: 600 }} flow={FLOW}
    gates={GATES} retrieves={[]} valueSets={[]} loading={false} running={false} section={section}
    onSection={onSection} onOpenDefine={vi.fn()} {...over} />);
  return { onSection };
}

describe("the Analytics view (APP-ANALYTICS)", () => {
  it("reads the section from the URL token, defaulting to Overview", () => {
    expect(analyticsSection("patients")).toBe("patients");
    expect(analyticsSection(null)).toBe("overview");
    expect(analyticsSection("elsewhere")).toBe("overview");
  });

  it("asks for a run when nothing is computed, and names the section strip", () => {
    const { onSection } = view("overview", { scope: null });
    expect(screen.getByText(/Refresh to run it in this environment/)).toBeInTheDocument();
    fireEvent.click(within(screen.getByRole("tablist", { name: "Analytics sections" })).getByRole("tab", { name: "Compare" }));
    expect(onSection).toHaveBeenCalledWith("compare");
  });

  it("leads the Overview with the rate and the open gaps, and lists the decisive criteria (APP-DECISIVE-COUNT)", () => {
    view("overview");
    expect(screen.getByText("50.0%")).toBeInTheDocument();
    expect(screen.getByText("Open gaps").parentElement).toHaveTextContent("300");
    const drops = screen.getByLabelText("Numerator: 300 of 600 did not pass");
    expect(within(drops).getByText(/Example Criterion A/)).toHaveTextContent("120");
    expect(within(drops).getByText(/Two or more/)).toHaveTextContent("100");
  });
});

describe("Breakdowns (APP-RATE-BY-STRATUM, APP-FAILURE-COMBINATIONS)", () => {
  it("scores each stratum with its own base and draws each failure combination", async () => {
    client.fetchStrata.mockResolvedValue({ cuts: [{ id: "age", label: "Age band", bins: [
      { bin: "18–45", score: { scoring: "proportion", kind: "rate", value: 0.25, numerator: 1, base: 4, provenance: "run" } },
      { bin: "45–65", score: { scoring: "proportion", kind: "rate", numerator: 0, base: 0, provenance: "run" } }] }] });
    view("breakdowns");
    expect(await screen.findByText("Age band")).toBeInTheDocument();
    expect(client.fetchStrata).toHaveBeenCalledWith(M, "1.0.0", SCOPE, "proportion");
    expect(screen.getByText("25.0%")).toBeInTheDocument();
    expect(screen.getByText("No base")).toBeInTheDocument();
    expect(screen.getAllByLabelText("fails Example Criterion B")).toHaveLength(2);
  });
});

describe("Compare (APP-COMPARE-DEFINES)", () => {
  it("compares the two picked defines and states each side", async () => {
    client.fetchComparison.mockResolvedValue({ aOnly: 708, both: 560, bOnly: 0 });
    view("compare");
    const [a, b] = screen.getAllByRole("combobox");
    fireEvent.change(a!, { target: { value: `${M}::Example Criterion A` } });
    fireEvent.change(b!, { target: { value: `${M}::Example Criterion B` } });
    expect(await screen.findByText("1,268 meet Example Criterion A. 560 meet Example Criterion B.", { exact: false }))
      .toBeInTheDocument();
    expect(client.fetchComparison).toHaveBeenCalledWith(M, "1.0.0", SCOPE, { library: M, name: "Example Criterion A" },
                                                        { library: M, name: "Example Criterion B" }, null);
  });
});

describe("Patients (APP-MEMBER-LIST, APP-MEMBER-DETAIL)", () => {
  it("lists the open gaps first with the Numerator's criteria, and opens one patient's results", async () => {
    client.fetchMembers.mockResolvedValue({ total: 1, members: [
      { id: "pt-1", populations: ["Initial Population", "Denominator"], criteria: [true, false], landing: "not-met" }] });
    client.fetchMemberDetail.mockResolvedValue({ subject: "pt-1", values: [
      { library: M, define: "Numerator", met: false, value: false },
      { library: M, define: "Readings", met: true, value: [{}], elements: 3 }] });
    view("patients");
    expect(await screen.findByRole("button", { name: "pt-1" })).toBeInTheDocument();
    expect(client.fetchMembers).toHaveBeenCalledWith(M, "1.0.0", SCOPE, expect.objectContaining({
      landing: "not-met", criteria: [{ library: M, name: "Example Criterion A" }, { library: M, name: "Example Criterion B" }] }));
    fireEvent.click(screen.getByRole("button", { name: "pt-1" }));
    expect(await screen.findByText("3 records")).toBeInTheDocument();
    expect(client.fetchMemberDetail.mock.calls[0]![3]).toBe("pt-1");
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

  it("marks a code system no value set uses, and counts the codes no record carries", async () => {
    client.fetchValueSetHits.mockResolvedValue({ elements: [{ type: "Condition", path: "code", records: 50,
      systems: [{ system: "http://hl7.org/fhir/sid/icd-10-cm", records: 40, bound: true },
                { system: "http://example.org/local", records: 10, bound: false }],
      valueSets: [{ name: "Essential Hypertension", id: "x", expansion: 3, zeroHit: 2,
                    hits: [{ system: "http://hl7.org/fhir/sid/icd-10-cm", code: "I10", records: 40 }] }] }] });
    view("terminology", { retrieves: [retrieve("Essential Hypertension", "code")],
                          valueSets: [{ name: "Essential Hypertension", oid: "x", version: null, library: M }] });
    expect(await screen.findByText("In no value set here")).toBeInTheDocument();
    expect(screen.getByText("2 codes in the expansion appear on no record.")).toBeInTheDocument();
  });
});

describe("days left in the period", () => {
  it("counts to the period's last day and says nothing once it has passed", () => {
    expect(daysLeft("2026-12-31", new Date(2026, 11, 14))).toBe(17);
    expect(daysLeft("2026-12-31", new Date(2027, 0, 1))).toBeNull();
    expect(daysLeft(undefined)).toBeNull();
  });
});
