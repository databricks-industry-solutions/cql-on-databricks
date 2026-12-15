// APP-RATE-AT-RISK, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING, APP-PATIENT-EVIDENCE — what each define of the measure
// is made of, read from the ELM by rule.
//
// No fact here is written by hand or by a model. Each is a rule over the compiled ELM of the measure and every library
// it includes, keyed `library::name`:
//
// - A define's REFERENCES are the defines and functions its expression names (`ExpressionRef`, `FunctionRef`), with
//   an included library's alias resolved to the library's name.
// - The TYPES A DEFINE READS are the data types of the retrieves in its expression and in everything it references.
// - A define is ASSERTED when its own expression retrieves records, and INFERRED when it is built from other defines
//   only. These are the HL7 CPG's asserted and inferred case features.
// - A define FEEDS the defines whose expression references it.
// - A define's LOOKBACK is the earliest `start of` or `end of` the measurement period less a quantity, in its own
//   expression or the defines it references.
// - A THRESHOLD is a comparison (`<`, `<=`, `>`, `>=`) of a define, its `value` or its `Count`, with a number or a
//   quantity written in the CQL.

import { shift } from "./analyticsReads.ts";

type Node = Record<string, unknown>;
const isNode = (v: unknown): v is Node => typeof v === "object" && v !== null && !Array.isArray(v);
const FHIR = "{http://hl7.org/fhir}";

export type Bound = "Start" | "End";
export interface Lookback { bound: Bound; value: number; unit: string; }
export interface Threshold {
  /** The define the comparison is written in. */
  in: string;
  op: "<" | "<=" | ">" | ">=";
  value: number;
  unit: string | null;
  /** Whether the comparison reads the define's value or its count of elements. */
  via: "value" | "count";
}

export interface DefineFacts {
  refs: Set<string>;
  /** The data types its own expression retrieves. */
  retrieves: Set<string>;
  lookback: Lookback | null;
}

export interface LogicFacts {
  defines: Map<string, DefineFacts>;
  /** The types a define reads, through everything it references. */
  readTypes: (key: string) => Set<string>;
  asserted: (key: string) => boolean;
  /** The defines that reference this one. */
  feeds: (key: string) => string[];
  /** The earliest lookback a define reaches, through what it references. */
  lookback: (key: string) => Lookback | null;
  thresholds: (key: string) => Threshold[];
}

export const keyOf = (library: string, name: string) => `${library}::${name}`;
export const nameOf = (key: string) => key.slice(key.indexOf("::") + 2);

/** APP-RATE-AT-RISK, APP-PATIENT-TIMELINE — each define's facts, over every library's ELM. */
export function logicFacts(elmByLibrary: Map<string, unknown>): LogicFacts {
  const defines = new Map<string, DefineFacts>();
  const thresholds = new Map<string, Threshold[]>();
  for (const [library, elm] of elmByLibrary) {
    const lib = (elm as Node)?.["library"] as Node | undefined;
    const aliases = new Map<string, string>();
    for (const inc of ((lib?.["includes"] as Node)?.["def"] as Node[] | undefined) ?? []) {
      if (typeof inc["localIdentifier"] === "string" && typeof inc["path"] === "string") {
        aliases.set(inc["localIdentifier"], inc["path"]);
      }
    }
    const refKey = (n: Node) => keyOf(typeof n["libraryName"] === "string"
      ? aliases.get(n["libraryName"]) ?? n["libraryName"] : library, n["name"] as string);
    for (const stmt of ((lib?.["statements"] as Node)?.["def"] as Node[] | undefined) ?? []) {
      if (typeof stmt["name"] !== "string") continue;
      const self = keyOf(library, stmt["name"]);
      const facts = defines.get(self) ?? { refs: new Set<string>(), retrieves: new Set<string>(), lookback: null };
      const walk = (n: unknown) => {
        if (Array.isArray(n)) { n.forEach(walk); return; }
        if (!isNode(n)) return;
        const type = n["type"];
        if ((type === "ExpressionRef" || type === "FunctionRef") && typeof n["name"] === "string") {
          facts.refs.add(refKey(n));
        }
        if (type === "Retrieve" && typeof n["dataType"] === "string" && n["dataType"].startsWith(FHIR)) {
          facts.retrieves.add(n["dataType"].slice(FHIR.length));
        }
        const back = lookbackOf(n);
        if (back && (!facts.lookback || reachesFurther(back, facts.lookback))) facts.lookback = back;
        const compared = thresholdOf(n, refKey, self);
        if (compared) thresholds.set(compared.key, [...(thresholds.get(compared.key) ?? []), compared.threshold]);
        for (const [k, v] of Object.entries(n)) if (k !== "annotation") walk(v);
      };
      walk(stmt["expression"]);
      defines.set(self, facts);
    }
  }
  const dependents = new Map<string, string[]>();
  for (const [key, f] of defines) for (const r of f.refs) dependents.set(r, [...(dependents.get(r) ?? []), key]);

  const typesMemo = new Map<string, Set<string>>();
  const readTypes = (key: string, seen = new Set<string>()): Set<string> => {
    const known = typesMemo.get(key);
    if (known) return known;
    if (seen.has(key)) return new Set();
    seen.add(key);
    const f = defines.get(key);
    const out = new Set(f?.retrieves ?? []);
    for (const r of f?.refs ?? []) for (const t of readTypes(r, seen)) out.add(t);
    typesMemo.set(key, out);
    return out;
  };
  const lookback = (key: string, seen = new Set<string>()): Lookback | null => {
    if (seen.has(key)) return null;
    seen.add(key);
    const f = defines.get(key);
    let best = f?.lookback ?? null;
    for (const r of f?.refs ?? []) {
      const got = lookback(r, seen);
      if (got && (!best || reachesFurther(got, best))) best = got;
    }
    return best;
  };
  return {
    defines,
    readTypes: (key) => readTypes(key),
    asserted: (key) => (defines.get(key)?.retrieves.size ?? 0) > 0,
    feeds: (key) => dependents.get(key) ?? [],
    lookback: (key) => lookback(key),
    thresholds: (key) => thresholds.get(key) ?? [],
  };
}

/** Whether `a` reaches further back than `b`, read from the same day. */
function reachesFurther(a: Lookback, b: Lookback): boolean {
  const from = "2000-01-01";
  const at = (l: Lookback) => shift(from, -l.value, l.unit) ?? from;
  return at(a) < at(b) || (at(a) === at(b) && a.bound === "Start" && b.bound === "End");
}

/** `start of "Measurement Period" - n units`, or the same from its end, with `day of` and the like kept. */
function lookbackOf(n: Node): Lookback | null {
  if (n["type"] !== "Subtract" || !Array.isArray(n["operand"])) return null;
  const [a, b] = n["operand"] as unknown[];
  const bound = boundOf(a);
  if (!bound || !isNode(b) || b["type"] !== "Quantity" || typeof b["value"] !== "number") return null;
  return { bound, value: b["value"] as number, unit: String(b["unit"] ?? "") };
}

function boundOf(n: unknown): Bound | null {
  if (!isNode(n)) return null;
  if ((n["type"] === "Start" || n["type"] === "End") && isNode(n["operand"])
      && (n["operand"] as Node)["type"] === "ParameterRef" && (n["operand"] as Node)["name"] === "Measurement Period") {
    return n["type"] as Bound;
  }
  for (const k of ["operand", "source"]) {
    const inner = n[k];
    if (isNode(inner)) { const b = boundOf(inner); if (b) return b; }
  }
  return null;
}

const COMPARISON: Record<string, Threshold["op"]> = { Less: "<", LessOrEqual: "<=", Greater: ">", GreaterOrEqual: ">=" };
const FLIP: Record<Threshold["op"], Threshold["op"]> = { "<": ">", "<=": ">=", ">": "<", ">=": "<=" };

/** A comparison of a define with a constant, as the define's key and the threshold, else null. */
function thresholdOf(n: Node, refKey: (n: Node) => string, self: string):
    { key: string; threshold: Threshold } | null {
  const op = COMPARISON[n["type"] as string];
  if (!op || !Array.isArray(n["operand"]) || n["operand"].length !== 2) return null;
  const [a, b] = n["operand"] as unknown[];
  for (const [ref, constant, o] of [[a, b, op], [b, a, FLIP[op]]] as const) {
    const r = defineUnder(ref, refKey);
    const c = constantOf(constant);
    if (r && c) return { key: r.key, threshold: { in: self, op: o, value: c.value, unit: c.unit, via: r.via } };
  }
  return null;
}

/** The define a comparison operand reads: the define itself, its `value`, its `Count`, through FHIRHelpers and casts. */
function defineUnder(n: unknown, refKey: (n: Node) => string, via: Threshold["via"] = "value"):
    { key: string; via: Threshold["via"] } | null {
  if (!isNode(n)) return null;
  if (n["type"] === "ExpressionRef" && typeof n["name"] === "string") return { key: refKey(n), via };
  if (n["type"] === "Count") return defineUnder(n["source"], refKey, "count");
  if (n["type"] === "Property" && n["path"] === "value") return defineUnder(n["source"], refKey, via);
  if (n["type"] === "As" || n["type"] === "ToDecimal" || n["type"] === "ToQuantity") return defineUnder(n["operand"], refKey, via);
  const ops = n["operand"];
  if (n["type"] === "FunctionRef" && n["libraryName"] === "FHIRHelpers" && Array.isArray(ops) && ops.length === 1) {
    return defineUnder(ops[0], refKey, via);
  }
  return null;
}

function constantOf(n: unknown): { value: number; unit: string | null } | null {
  if (!isNode(n)) return null;
  if (n["type"] === "Quantity" && typeof n["value"] === "number") {
    return { value: n["value"] as number, unit: typeof n["unit"] === "string" && n["unit"] !== "1" ? n["unit"] : null };
  }
  if (n["type"] === "Literal" && /(Integer|Decimal|Long)$/.test(String(n["valueType"] ?? ""))) {
    const v = Number(n["value"]);
    return Number.isFinite(v) ? { value: v, unit: null } : null;
  }
  if (n["type"] === "ToDecimal" || n["type"] === "ToQuantity") return constantOf(n["operand"]);
  return null;
}

/** APP-PATIENT-EVIDENCE — the last day a record dated `date` stays inside a lookback: it counts while the period's
 *  bound is on or before this day (HL7 CQL 1.5, Date and Time Arithmetic). */
export function agesOut(date: string, back: Lookback): string | null {
  return shift(date.slice(0, 10), back.value, back.unit);
}

/** APP-PATIENT-STANDING — how a patient's value stands against a threshold: whether it holds, and how far it is. */
export function againstThreshold(value: number, unit: string | null | undefined, t: Threshold):
    { holds: boolean; distance: number } | null {
  if (t.unit && unit && t.unit !== unit) return null;
  const holds = t.op === "<" ? value < t.value : t.op === "<=" ? value <= t.value
    : t.op === ">" ? value > t.value : value >= t.value;
  return { holds, distance: Math.abs(value - t.value) };
}

/** APP-RATE-AT-RISK — the months of the period in which a type's data is thin, and those that cannot be judged.
 *
 *  Only months that have ended by `today` are read: a month still to come is not a gap. A month is thin when its
 *  records are under half the type's median month in the period, and under half the same month a year earlier, so a
 *  season (fewer immunizations each summer) is not a gap. A month whose year-earlier month holds no record has no
 *  season to compare with, so it is not judged; it is named when it is under half the median. */
export function thinMonths(months: { month: string; records: number }[], periodStart: string, periodEnd: string,
                           today: Date = new Date()): { thin: string[]; unjudged: string[] } {
  const now = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}`;
  const inside = months.filter((m) => m.month >= periodStart.slice(0, 7) && m.month <= periodEnd.slice(0, 7) && m.month < now);
  if (inside.length === 0) return { thin: [], unjudged: [] };
  const sorted = inside.map((m) => m.records).sort((a, b) => a - b);
  const mid = sorted.length / 2;
  const median = sorted.length % 2 ? sorted[Math.floor(mid)]! : (sorted[mid - 1]! + sorted[mid]!) / 2;
  const byMonth = new Map(months.map((m) => [m.month, m.records]));
  const thin: string[] = [], unjudged: string[] = [];
  for (const m of inside) {
    if (!(m.records === 0 || m.records < median / 2)) continue;
    const prior = byMonth.get(yearBefore(m.month)) ?? 0;
    if (prior === 0) unjudged.push(m.month);
    else if (m.records < prior / 2) thin.push(m.month);
  }
  return { thin, unjudged };
}

const yearBefore = (ym: string) => `${Number(ym.slice(0, 4)) - 1}${ym.slice(4)}`;

/** The whole months from the period's first month to its last, at least 1. */
export function periodMonths(periodStart: string, periodEnd: string): number {
  const [ys, ms] = periodStart.split("-").map(Number);
  const [ye, me] = periodEnd.split("-").map(Number);
  return Math.max(1, (ye! - ys!) * 12 + (me! - ms!) + 1);
}

/** APP-ROLLING-WINDOWS — a period shorter than a year is a season, so its windows step a year at a time. */
export function seasonal(periodStart: string | undefined, periodEnd: string | undefined): boolean {
  return !!periodStart && !!periodEnd && periodMonths(periodStart, periodEnd) < 12;
}
