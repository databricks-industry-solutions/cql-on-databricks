// APP-DATA-FITNESS, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING — what the Analytics view asks the data, read from the
// ELM by rule.
//
// No question here is written by hand or by a model. Each is a rule over the compiled ELM of the measure and every
// library it includes:
//
// - A DATE READ is a property read on a resource that the CQL treats as a date. The ELM does not type a property
//   read, so the rule reads the CQL's own use of it: a cast or type test to a date, a date-time or an interval of
//   them (`onset as DateTime`, `effective is Interval<DateTime>`), the `value` of a FHIR primitive the ELM types as
//   a date, or an operand of a timing operator (`period during "Measurement Period"`). The resource is the type of
//   the alias or function operand the property is read on.
// - HOW FAR BACK THE LOGIC LOOKS is the earliest date any `start of "Measurement Period" - n units` or
//   `end of "Measurement Period" - n units` reaches.
// - A define is RANKED when the ELM types its result as a number, a Quantity or a list.
// - A define HOLDS RECORDS when its result is a resource, or a list of them, of a type the measure retrieves.

import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import type { DefineRef } from "./analytics.ts";

export interface DateReadDto { path: string; types: string[]; }
export interface TypeReadDto { type: string; elements: string[]; dates: DateReadDto[]; }

const FHIR = "{http://hl7.org/fhir}";
const SYSTEM = "{urn:hl7-org:elm-types:r1}";
/** The timing operators whose operands are dates or intervals of them (HL7 CQL 1.5, Timing and Interval Operators). */
const TIMING = new Set(["In", "IncludedIn", "Includes", "ProperIn", "ProperIncludedIn", "ProperIncludes",
  "Overlaps", "OverlapsBefore", "OverlapsAfter", "Before", "After", "SameAs", "SameOrBefore", "SameOrAfter",
  "Meets", "MeetsBefore", "MeetsAfter", "Starts", "Ends", "Start", "End", "DurationBetween", "DifferenceBetween"]);

type Node = Record<string, unknown>;
const isNode = (v: unknown): v is Node => typeof v === "object" && v !== null && !Array.isArray(v);

/** The FHIR resource type a type specifier names: a named FHIR type, or a list or choice whose members all name one. */
function resourceOf(spec: unknown): string | null {
  if (typeof spec === "string") return spec.startsWith(FHIR) ? spec.slice(FHIR.length) : null;
  if (!isNode(spec)) return null;
  if (spec["type"] === "NamedTypeSpecifier") return resourceOf(spec["name"]);
  if (spec["type"] === "ListTypeSpecifier") return resourceOf(spec["elementType"]);
  if (spec["type"] === "ChoiceTypeSpecifier") {
    const all = new Set(((spec["choice"] as unknown[]) ?? []).map(resourceOf));
    return all.size === 1 ? [...all][0]! : null;
  }
  return null;
}

/** The FHIR types a cast's target names: a date or date-time, or an interval of them (a Period). */
function dateTypesOf(spec: unknown): string[] {
  if (typeof spec === "string") {
    return spec === `${SYSTEM}DateTime` ? ["dateTime", "instant"] : spec === `${SYSTEM}Date` ? ["date"] : [];
  }
  if (!isNode(spec)) return [];
  if (spec["type"] === "NamedTypeSpecifier") return dateTypesOf(spec["name"]);
  if (spec["type"] === "IntervalTypeSpecifier") return dateTypesOf(spec["pointType"]).length ? ["Period"] : [];
  return [];
}

/** The type of the resource a property is read on: its alias's query source, or the function operand it names. */
function sourceType(p: Node, aliases: Map<string, string | null>, operands: Map<string, string | null>): string | null {
  if (typeof p["scope"] === "string") return aliases.get(p["scope"]) ?? null;
  const src = p["source"];
  if (!isNode(src)) return null;
  const typed = resourceOf(src["resultTypeName"] ?? src["resultTypeSpecifier"]);
  if (typed) return typed;
  if (src["type"] === "AliasRef") return aliases.get(src["name"] as string) ?? null;
  if (src["type"] === "OperandRef") return operands.get(src["name"] as string) ?? null;
  return null;
}

/** The property a FHIRHelpers conversion wraps, or the property itself. The translator inserts the conversion where
 *  the CQL reads a FHIR element as a CQL value (`ToValue`, `ToDateTime`, `ToInterval`). */
function propertyUnder(n: unknown): Node | null {
  if (!isNode(n)) return null;
  if (n["type"] === "Property") return n;
  const ops = n["operand"];
  if (n["type"] === "FunctionRef" && n["libraryName"] === "FHIRHelpers" && Array.isArray(ops) && ops.length === 1) {
    return propertyUnder(ops[0]);
  }
  return null;
}

/** The FHIR types a FHIRHelpers conversion reads its element as, by the conversion's name. */
const CONVERSION: Record<string, string[]> = { ToDateTime: ["dateTime", "instant"], ToDate: ["date"], ToInterval: ["Period"] };

/** APP-DATA-FITNESS — every date read in the libraries by FHIR type, and every element the CQL reads on each type.
 *  Only statements the model keeps (it drops what no population reaches) are read. */
export interface ElmReads { dates: Map<string, DateReadDto[]>; elements: Map<string, string[]>; }
export function elmReads(elmByLibrary: Map<string, unknown>, model: SpecModel | null): ElmReads {
  const live = new Set<string>();
  for (const lib of model?.libraries ?? []) for (const e of lib.entries) if (!e.eliminated) live.add(`${lib.name}::${e.name}`);
  const found = new Map<string, Map<string, Set<string>>>();
  const touched = new Map<string, Set<string>>();
  const add = (type: string | null, path: unknown, types: string[]) => {
    if (!type || typeof path !== "string" || !/^[A-Za-z][A-Za-z0-9]*$/.test(path)) return;
    const byPath = found.get(type) ?? new Map<string, Set<string>>();
    const set = byPath.get(path) ?? new Set<string>();
    for (const t of types) set.add(t);
    byPath.set(path, set);
    found.set(type, byPath);
  };
  for (const [library, elm] of elmByLibrary) {
    const defs = (((elm as Node)?.["library"] as Node)?.["statements"] as Node)?.["def"] as Node[] | undefined;
    for (const stmt of defs ?? []) {
      if (model && !live.has(`${library}::${stmt["name"] as string}`)) continue;
      const operands = new Map<string, string | null>();
      for (const o of (stmt["operand"] as Node[] | undefined) ?? []) {
        operands.set(o["name"] as string, resourceOf(o["operandTypeSpecifier"] ?? o["operandType"]));
      }
      const walk = (n: unknown, aliases: Map<string, string | null>) => {
        if (Array.isArray(n)) { for (const v of n) walk(v, aliases); return; }
        if (!isNode(n)) return;
        let scope = aliases;
        if (n["type"] === "Query") {
          scope = new Map(aliases);
          for (const s of [...((n["source"] as Node[]) ?? []), ...((n["relationship"] as Node[]) ?? [])]) {
            scope.set(s["alias"] as string, resourceOf(s["resultTypeSpecifier"]) ?? retrievedType(s["expression"]));
          }
        }
        const type = n["type"] as string;
        const cast = (type === "As" || type === "Is") ? propertyUnder(n["operand"]) : null;
        if (cast) {
          const types = dateTypesOf(n["asTypeSpecifier"] ?? n["isTypeSpecifier"] ?? n["asType"] ?? n["isType"]);
          if (types.length) add(sourceType(cast, scope, operands), cast["path"], types);
        }
        const converted = type === "FunctionRef" && n["libraryName"] === "FHIRHelpers" ? CONVERSION[n["name"] as string] : undefined;
        if (converted) {
          const p = propertyUnder(n);
          if (p) add(sourceType(p, scope, operands), p["path"], converted);
        }
        if (type === "Property" && typeof n["path"] === "string" && /^[A-Za-z][A-Za-z0-9]*$/.test(n["path"] as string)) {
          const on = sourceType(n, scope, operands);
          if (on) touched.set(on, (touched.get(on) ?? new Set<string>()).add(n["path"] as string));
        }
        if (TIMING.has(type)) {
          const ops = Array.isArray(n["operand"]) ? n["operand"] as unknown[] : [n["operand"], n["source"]];
          for (const op of ops) {
            const p = propertyUnder(op);
            if (p && p["path"] !== "value") add(sourceType(p, scope, operands), p["path"], ["dateTime", "Period"]);
          }
        }
        if (type === "Property" && n["path"] === "value" && isNode(n["source"])
            && (n["source"] as Node)["type"] === "Property" && dateTypesOf(n["resultTypeName"]).length) {
          const p = n["source"] as Node;
          add(sourceType(p, scope, operands), p["path"], dateTypesOf(n["resultTypeName"]).filter((t) => t !== "instant"));
        }
        for (const [k, v] of Object.entries(n)) {
          if (k !== "annotation" && k !== "resultTypeSpecifier") walk(v, scope);
        }
      };
      walk(stmt["expression"], new Map());
    }
  }
  const dates = new Map<string, DateReadDto[]>();
  for (const [type, byPath] of found) {
    dates.set(type, [...byPath].map(([path, types]) => ({ path, types: [...types].sort() })));
  }
  const elements = new Map<string, string[]>([...touched].map(([type, paths]) => [type, [...paths]]));
  return { dates, elements };
}

/** A query source's type when the ELM gives none: a retrieve's, or a union's whose operands all retrieve one type. */
function retrievedType(expr: unknown): string | null {
  if (!isNode(expr)) return null;
  if (expr["type"] === "Retrieve") return resourceOf(expr["dataType"]);
  if (expr["type"] === "Union") {
    const all = new Set(((expr["operand"] as unknown[]) ?? []).map(retrievedType));
    return all.size === 1 ? [...all][0]! : null;
  }
  return null;
}

/** APP-DATA-FITNESS — each type the measure retrieves, with the elements it reads (its retrieves' code filters, its
 *  data requirements' `mustSupport` and every property the CQL reads on the type) and its date reads. */
export function typeReads(retrieves: SpecRetrieve[], reads: ElmReads): TypeReadDto[] {
  const { dates } = reads;
  const byType = new Map<string, Set<string>>();
  for (const r of retrieves) {
    const set = byType.get(r.type) ?? new Set<string>();
    if (r.codeProperty) set.add(r.codeProperty);
    for (const m of r.mustSupport) set.add(m);
    for (const e of reads.elements.get(r.type) ?? []) set.add(e);
    byType.set(r.type, set);
  }
  return [...byType].map(([type, elements]) => ({ type, elements: [...elements].filter((e) => /^[A-Za-z][A-Za-z0-9.]*$/.test(e)),
                                                  dates: dates.get(type) ?? [] }));
}

/** APP-DATA-FITNESS — the earliest date the logic reaches: each `start of "Measurement Period" - n` or
 *  `end of "Measurement Period" - n`, from the period's own bounds. Null when none reaches before the period. */
export function earliestReach(elmByLibrary: Map<string, unknown>, periodStart: string | undefined,
                              periodEnd: string | undefined): string | null {
  if (!periodStart || !periodEnd) return null;
  let earliest: string | null = null;
  const consider = (bound: "Start" | "End", value: number, unit: string) => {
    const at = shift(bound === "Start" ? periodStart : periodEnd, -value, unit);
    if (at && at < periodStart.slice(0, 10) && (!earliest || at < earliest)) earliest = at;
  };
  const boundOf = (n: unknown): "Start" | "End" | null => {
    if (!isNode(n)) return null;
    if ((n["type"] === "Start" || n["type"] === "End") && isNode(n["operand"])
        && (n["operand"] as Node)["type"] === "ParameterRef" && (n["operand"] as Node)["name"] === "Measurement Period") {
      return n["type"] as "Start" | "End";
    }
    // `day of start of "Measurement Period"` and the like keep the bound.
    for (const k of ["operand", "source"]) {
      const inner = n[k];
      if (isNode(inner)) { const b = boundOf(inner); if (b) return b; }
    }
    return null;
  };
  const walk = (n: unknown) => {
    if (Array.isArray(n)) { n.forEach(walk); return; }
    if (!isNode(n)) return;
    if (n["type"] === "Subtract" && Array.isArray(n["operand"])) {
      const [a, b] = n["operand"] as unknown[];
      const bound = boundOf(a);
      if (bound && isNode(b) && b["type"] === "Quantity" && typeof b["value"] === "number") {
        consider(bound, b["value"] as number, String(b["unit"] ?? ""));
      }
    }
    for (const [k, v] of Object.entries(n)) if (k !== "annotation") walk(v);
  };
  for (const elm of elmByLibrary.values()) walk(elm);
  return earliest;
}

/** `iso` moved by `amount` of a CQL calendar unit, as `YYYY-MM-DD`; null for a unit finer than a day.
 *
 *  HL7 CQL 1.5, Date and Time Arithmetic (Add, Subtract): adding years or months keeps the day, and a day the
 *  resulting month does not have becomes that month's last day, so March 31 less one month is February 28. */
export function shift(iso: string, amount: number, unit: string): string | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso);
  if (!m) return null;
  const [y, mo, day] = [Number(m[1]), Number(m[2]) - 1, Number(m[3])];
  const d = new Date(Date.UTC(y, mo, day));
  const u = unit.replace(/s$/, "");
  const months = u === "year" ? 12 * amount : u === "month" ? amount : null;
  if (months !== null) {
    const total = y * 12 + mo + months;
    const ty = Math.floor(total / 12), tm = total - ty * 12;
    const last = new Date(Date.UTC(ty, tm + 1, 0)).getUTCDate();
    return new Date(Date.UTC(ty, tm, Math.min(day, last))).toISOString().slice(0, 10);
  }
  if (u === "week") d.setUTCDate(d.getUTCDate() + 7 * amount);
  else if (u === "day") d.setUTCDate(d.getUTCDate() + amount);
  else return null;
  return d.toISOString().slice(0, 10);
}

/** APP-PATIENT-STANDING — how a define's result is ranked, from its ELM type; null when it is not ranked. */
export function standingKind(returns: string | null): "number" | "quantity" | "count" | null {
  if (!returns) return null;
  if (returns === "Integer" || returns === "Decimal" || returns === "Long") return "number";
  if (returns === "Quantity") return "quantity";
  if (returns.startsWith("List<")) return "count";
  return null;
}

/** APP-PATIENT-TIMELINE — whether a define's result is a resource, or a list of them, of a type the measure reads. */
export function holdsRecords(returns: string | null, types: Set<string>): boolean {
  const m = returns ? /^(?:List<)?FHIR\.([A-Za-z]+)>?$/.exec(returns) : null;
  return !!m && types.has(m[1]!);
}

export interface RecordReadDto {
  type: string; dates: DateReadDto[]; codePath: string | null;
  valueSets: { type: string; path: string; name: string; id: string; version?: string }[];
}

/** APP-PATIENT-TIMELINE — each type the measure retrieves, with its date reads, its coded element and the value sets
 *  its retrieves filter it by, each with the id and version its declaring library gives it. */
export function recordReads(retrieves: SpecRetrieve[], dates: Map<string, DateReadDto[]>,
                            declared: { name: string; oid: string | null; version?: string | null; library: string }[],
): RecordReadDto[] {
  const byType = new Map<string, RecordReadDto>();
  for (const r of retrieves) {
    const read = byType.get(r.type) ?? { type: r.type, dates: dates.get(r.type) ?? [], codePath: null, valueSets: [] };
    if (r.codeProperty && !read.codePath) read.codePath = r.codeProperty;
    const libraries = new Set(r.usedBy.map((u) => u.library));
    const decl = r.valueSet ? (declared.find((v) => v.name === r.valueSet && libraries.has(v.library) && v.oid)
      ?? declared.find((v) => v.name === r.valueSet && v.oid)) : undefined;
    if (decl?.oid && r.codeProperty === read.codePath
        && !read.valueSets.some((v) => v.id === decl.oid && v.version === (decl.version ?? undefined))) {
      read.valueSets.push({ type: r.type, path: r.codeProperty!, name: decl.name, id: decl.oid,
                            ...(decl.version ? { version: decl.version } : {}) });
    }
    byType.set(r.type, read);
  }
  return [...byType.values()];
}

/** The defines a patient's timeline marks records with. */
export function recordDefines(model: SpecModel | null, types: Set<string>): DefineRef[] {
  const out: DefineRef[] = [];
  for (const lib of model?.libraries ?? []) {
    for (const e of lib.entries) {
      if (e.kind !== "function" && !e.eliminated && holdsRecords(e.variants[0]?.returns ?? null, types)) {
        out.push({ library: lib.name, name: e.name });
      }
    }
  }
  return out;
}
