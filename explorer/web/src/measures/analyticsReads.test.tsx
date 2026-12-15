// APP-DATA-FITNESS, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING — the questions Analytics reads from the ELM, by rule.
// The ELM below is synthetic and minimal: the node shapes the CQL-to-ELM translator emits for each pattern.

import { describe, expect, it } from "vitest";
import { elmReads, earliestReach, holdsRecords, recordReads, shift, standingKind, typeReads } from "./analyticsReads.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";

const FHIR = (t: string) => `{http://hl7.org/fhir}${t}`;
const SYS = (t: string) => `{urn:hl7-org:elm-types:r1}${t}`;
const named = (name: string) => ({ type: "NamedTypeSpecifier", name });
const list = (t: string) => ({ type: "ListTypeSpecifier", elementType: named(FHIR(t)) });
const prop = (path: string, source: object) => ({ type: "Property", path, source });
const toValue = (p: object) => ({ type: "FunctionRef", libraryName: "FHIRHelpers", name: "ToValue", operand: [p] });
const MP = { type: "ParameterRef", name: "Measurement Period" };

/** `define fluent function latest(o Observation): o.effective as DateTime` and
 *  `define Visits: [Encounter] V where V.period during "Measurement Period"`, and a `Subtract` nine years back. */
const ELM = { library: { statements: { def: [
  { type: "FunctionDef", name: "latest", operand: [{ name: "o", operandTypeSpecifier: named(FHIR("Observation")) }],
    expression: { type: "As", asTypeSpecifier: named(SYS("DateTime")),
                  operand: toValue(prop("effective", { type: "OperandRef", name: "o" })) } },
  { name: "Visits", expression: { type: "Query",
    source: [{ alias: "V", resultTypeSpecifier: list("Encounter"), expression: { type: "Retrieve", dataType: FHIR("Encounter") } }],
    where: { type: "IncludedIn", operand: [
      { type: "FunctionRef", libraryName: "FHIRHelpers", name: "ToInterval", operand: [prop("period", { type: "AliasRef", name: "V" })] },
      MP] } } },
  { name: "Recorded", expression: { type: "Query",
    source: [{ alias: "C", expression: { type: "Union", operand: [
      { type: "Retrieve", dataType: FHIR("Condition") }, { type: "Retrieve", dataType: FHIR("Condition") }] } }],
    where: { type: "Before", operand: [
      { type: "Property", path: "value", resultTypeName: SYS("DateTime"), source: prop("recordedDate", { type: "AliasRef", name: "C" }) },
      { type: "End", operand: MP }] } } },
  { name: "Within 10 Years", expression: { type: "Interval",
    low: { type: "Subtract", operand: [{ type: "Start", operand: MP }, { type: "Quantity", value: 9, unit: "years" }] },
    high: { type: "End", operand: MP } } },
  { name: "Not A Date", expression: prop("status", { type: "AliasRef", name: "V" }) },
] } } };

describe("date reads, from the CQL's own use of each property (APP-DATA-FITNESS)", () => {
  const read = elmReads(new Map([["Example", ELM]]), null);
  const got = read.dates;

  it("reads a cast's type through the FHIRHelpers conversion, on the function operand's resource", () => {
    expect(got.get("Observation")).toEqual([{ path: "effective", types: ["dateTime", "instant"] }]);
  });

  it("reads a property a timing operator compares as a date, on the alias's resource", () => {
    expect(got.get("Encounter")).toEqual([{ path: "period", types: ["Period", "dateTime"] }]);
  });

  it("reads a primitive's value the ELM types as a date, on a union of one type's retrieves", () => {
    expect(got.get("Condition")).toEqual([{ path: "recordedDate", types: ["dateTime"] }]);
  });

  it("reads nothing the CQL does not treat as a date, and keeps every element it reads on each type", () => {
    expect([...got.values()].flat().some((d) => d.path === "status")).toBe(false);
    expect(read.elements.get("Encounter")).toEqual(["period"]);
    expect(read.elements.get("Observation")).toEqual(["effective"]);
  });
});

describe("how far back the logic looks", () => {
  it("is the earliest date a subtraction from the period's bounds reaches", () => {
    expect(earliestReach(new Map([["Example", ELM]]), "2026-01-01", "2026-12-31")).toBe("2017-01-01");
  });

  it("is nothing when no subtraction reaches before the period", () => {
    expect(earliestReach(new Map(), "2026-01-01", "2026-12-31")).toBeNull();
    expect(shift("2026-03-31", -1, "month")).toBe("2026-02-28");
    expect(shift("2024-02-29", 1, "year")).toBe("2025-02-28");
    expect(shift("2026-01-01", -2, "weeks")).toBe("2025-12-18");
    expect(shift("2026-01-01", 1, "hour")).toBeNull();
  });
});

describe("what each type asks, and which defines are ranked or hold records", () => {
  const read: SpecRetrieve = { key: "k", type: "Observation", profiles: [], valueSet: "BP", code: null,
    codeProperty: "code", mustSupport: ["code", "value"], usedBy: [{ define: "Readings", library: "Example", span: null }] };
  const dates = new Map([["Observation", [{ path: "effective", types: ["dateTime"] }]]]);

  it("asks of each type the elements its data requirements name and its date reads", () => {
    expect(typeReads([read], { dates, elements: new Map([["Observation", ["status"]]]) })).toEqual([{
      type: "Observation", elements: ["code", "value", "status"],
                                                dates: [{ path: "effective", types: ["dateTime"] }] }]);
    expect(recordReads([read], dates, [{ name: "BP", oid: "http://example.org/vs/bp", version: null, library: "Example" }]))
      .toEqual([{ type: "Observation", dates: [{ path: "effective", types: ["dateTime"] }], codePath: "code",
                  valueSets: [{ type: "Observation", path: "code", name: "BP", id: "http://example.org/vs/bp" }] }]);
  });

  it("ranks numbers, quantities and lists, and marks records with resource-valued defines of a read type", () => {
    expect(["Integer", "Decimal", "Quantity", "List<FHIR.Observation>", "Boolean", null].map(standingKind))
      .toEqual(["number", "number", "quantity", "count", null, null]);
    const types = new Set(["Observation"]);
    expect(holdsRecords("List<FHIR.Observation>", types)).toBe(true);
    expect(holdsRecords("FHIR.Observation", types)).toBe(true);
    expect(holdsRecords("List<FHIR.Encounter>", types)).toBe(false);
    expect(holdsRecords("Boolean", types)).toBe(false);
  });
});
