// APP-RATE-AT-RISK, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING, APP-PATIENT-EVIDENCE, APP-ROLLING-WINDOWS — what each
// define is made of, read from the ELM by rule. The ELM is synthetic and minimal: the node shapes the CQL-to-ELM
// translator emits for each pattern.

import { describe, expect, it } from "vitest";
import { againstThreshold, agesOut, logicFacts, periodMonths, seasonal, thinMonths } from "./analyticsLogic.ts";

const FHIR = (t: string) => `{http://hl7.org/fhir}${t}`;
const MP = { type: "ParameterRef", name: "Measurement Period" };
const ref = (name: string, libraryName?: string) => ({ type: "ExpressionRef", name, ...(libraryName ? { libraryName } : {}) });
const retrieve = (t: string) => ({ type: "Retrieve", dataType: FHIR(t) });

/** `Example` includes `Shared` as `S`. `Readings` retrieves Observations; `Latest` is built from it; `Below 140` compares
 *  `Latest` with 140 mm[Hg]; `Screened` looks back nine years from the period's start; `Numerator` reads all of them. */
const EXAMPLE = { library: {
  includes: { def: [{ localIdentifier: "S", path: "Shared" }] },
  statements: { def: [
    { name: "Readings", expression: { type: "Query", source: [{ alias: "R", expression: retrieve("Observation") }] } },
    { name: "Latest", expression: { type: "First", source: ref("Readings") } },
    { name: "Below 140", expression: { type: "Less", operand: [ref("Latest"), { type: "Quantity", value: 140, unit: "mm[Hg]" }] } },
    { name: "Two Readings", expression: { type: "LessOrEqual", operand: [
      { type: "Literal", valueType: "{urn:hl7-org:elm-types:r1}Integer", value: "2" }, { type: "Count", source: ref("Readings") }] } },
    { name: "Screened", expression: { type: "Query", source: [{ alias: "P", expression: retrieve("Procedure") }],
      where: { type: "IncludedIn", operand: [{ type: "Property", path: "performed" }, { type: "Interval",
        low: { type: "Subtract", operand: [{ type: "Start", operand: MP }, { type: "Quantity", value: 9, unit: "years" }] },
        high: { type: "End", operand: MP } }] } } },
    { name: "Numerator", expression: { type: "And", operand: [ref("Below 140"), ref("Screened"), ref("Visits", "S")] } },
  ] } } };
const SHARED = { library: { statements: { def: [
  { name: "Visits", expression: retrieve("Encounter") },
] } } };
const facts = logicFacts(new Map<string, unknown>([["Example", EXAMPLE], ["Shared", SHARED]]));

describe("what each define is made of", () => {
  it("reads the types a define retrieves through everything it references, across an included library", () => {
    expect([...facts.readTypes("Example::Numerator")].sort()).toEqual(["Encounter", "Observation", "Procedure"]);
    expect([...facts.readTypes("Example::Below 140")]).toEqual(["Observation"]);
  });

  it("calls a define asserted when it retrieves records itself, and inferred when it is built from other defines", () => {
    expect(facts.asserted("Example::Readings")).toBe(true);
    expect(facts.asserted("Example::Latest")).toBe(false);
  });

  it("names the defines that reference a define", () => {
    expect(facts.feeds("Example::Readings").sort()).toEqual(["Example::Latest", "Example::Two Readings"]);
    expect(facts.feeds("Shared::Visits")).toEqual(["Example::Numerator"]);
  });

  it("reads a define's lookback from a subtraction from the period's bound, through what references it", () => {
    expect(facts.lookback("Example::Screened")).toEqual({ bound: "Start", value: 9, unit: "years" });
    expect(facts.lookback("Example::Numerator")).toEqual({ bound: "Start", value: 9, unit: "years" });
    expect(facts.lookback("Example::Readings")).toBeNull();
  });

  it("reads a threshold from a comparison with a constant, either way round, of a value or a count", () => {
    expect(facts.thresholds("Example::Latest")).toEqual([
      { in: "Example::Below 140", op: "<", value: 140, unit: "mm[Hg]", via: "value" }]);
    expect(facts.thresholds("Example::Readings")).toEqual([
      { in: "Example::Two Readings", op: ">=", value: 2, unit: null, via: "count" }]);
  });
});

describe("how a patient stands against those facts", () => {
  it("says whether a value holds against a threshold and how far it is, and nothing across units", () => {
    const t = facts.thresholds("Example::Latest")[0]!;
    expect(againstThreshold(152, "mm[Hg]", t)).toEqual({ holds: false, distance: 12 });
    expect(againstThreshold(130, "mm[Hg]", t)).toEqual({ holds: true, distance: 10 });
    expect(againstThreshold(20, "kPa", t)).toBeNull();
  });

  it("ages a record out of a lookback on the day the lookback no longer reaches it", () => {
    expect(agesOut("2018-04-02", { bound: "Start", value: 9, unit: "years" })).toBe("2027-04-02");
  });
});

describe("thin months and seasons", () => {
  it("marks an ended month under half the median and under half the same month a year earlier", () => {
    const months = [{ month: "2025-01", records: 30 }, { month: "2025-03", records: 40 }, { month: "2025-04", records: 4 },
                    { month: "2026-01", records: 40 }, { month: "2026-02", records: 44 }, { month: "2026-03", records: 10 },
                    { month: "2026-04", records: 3 }, { month: "2026-05", records: 0 }];
    const today = new Date(2026, 4, 15);
    // March fell from 40 a year earlier: thin. April is low every year: a season. February has no year-earlier month,
    // but is not low. May has not ended.
    expect(thinMonths(months, "2026-01-01", "2026-12-31", today)).toEqual({ thin: ["2026-03"], unjudged: [] });
    expect(thinMonths([{ month: "2026-01", records: 40 }, { month: "2026-02", records: 2 }, { month: "2026-03", records: 38 }],
                      "2026-01-01", "2026-12-31", today)).toEqual({ thin: [], unjudged: ["2026-02"] });
  });

  it("calls a period shorter than a year a season", () => {
    expect(periodMonths("2026-10-01", "2027-03-31")).toBe(6);
    expect(seasonal("2026-10-01", "2027-03-31")).toBe(true);
    expect(seasonal("2026-01-01", "2026-12-31")).toBe(false);
  });
});
