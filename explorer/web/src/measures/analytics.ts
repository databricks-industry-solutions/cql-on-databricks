// APP-ANALYTICS — the Analytics view's wire shapes and the questions it asks, built from what the page already holds.
//
// Every figure comes from the server (`insights/analytics.py`, `insights/score.py`, `insights/flow.py`). What is
// built here is the QUESTION: which defines, which gate's criteria, which value-set reads. The page derives those
// from the ELM already (`specDocument.ts`, `specRetrieves.ts`), so the server never re-derives them.

import type { MeasureScoreDto } from "./specScoring.ts";
import type { FlowGateRequest } from "./specFlow.ts";
import type { SpecEntry, SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";

export interface DefineRef { library: string; name: string; }

/** APP-RATE-BY-STRATUM — one bin of one cut, with the measure scored among its patients. */
export interface StratumScoreDto { bin: string; score: MeasureScoreDto; }
export interface StratifiedCutDto { id: string; label: string; note?: string; bins: StratumScoreDto[]; }
export interface StrataDto { cuts: StratifiedCutDto[]; }

/** APP-COMPARE-DEFINES */
export interface ComparisonDto { aOnly: number; both: number; bOnly: number; within?: number; }

/** APP-MEMBER-LIST — where a proportion measure's cascade puts a patient. */
export type Landing = "not-met" | "numerator" | "exception" | "excluded" | "initial-only";
export const LANDINGS: readonly Landing[] = ["not-met", "numerator", "exception", "excluded", "initial-only"];
export const LANDING_LABEL: Record<Landing, string> = {
  "not-met": "Not met", numerator: "Numerator", exception: "Exception", excluded: "Excluded",
  "initial-only": "Initial Population only",
};
export interface MemberDto { id: string; populations: string[]; criteria: boolean[]; landing?: Landing; }
export interface MemberPageDto { total: number; members: MemberDto[]; }

/** APP-MEMBER-DETAIL */
export interface MemberValueDto { library: string; define: string; met: boolean; value: unknown; elements?: number; }
export interface MemberDetailDto { subject: string; values: MemberValueDto[]; }

/** APP-VALUESET-HITS */
export interface ValueSetReadDto { type: string; path: string; name: string; id: string; version?: string; }
export interface CodeHitDto { system?: string; code?: string; display?: string; records: number; }
export interface ValueSetHitsDto {
  name: string; id: string; version?: string; expansion: number; hits: CodeHitDto[]; zeroHit: number;
}
export interface SystemShareDto { system?: string; records: number; bound: boolean; }
export interface ElementHitsDto {
  type: string; path: string; records: number; valueSets: ValueSetHitsDto[]; systems: SystemShareDto[]; error?: string;
}
export interface ValueSetHitsResponse { elements: ElementHitsDto[]; }

/** APP-MEMBER-LIST — the gate whose criteria the patient list shows: the Numerator's, where the gaps are. */
export function numeratorGate(gates: FlowGateRequest[]): FlowGateRequest | null {
  return gates.find((g) => g.stage === "Numerator") ?? null;
}

/** APP-COMPARE-DEFINES, APP-MEMBER-DETAIL — the defines a reader can pick or read for one patient: the
 *  populations, then each library's defines the measure reaches, in document order. Functions have no per-patient
 *  result, so they are left out. `returns` is the ELM result type. */
export interface AnalyticDefine extends DefineRef { returns: string | null; population: boolean; root: boolean; }

export function analyticDefines(model: SpecModel | null): AnalyticDefine[] {
  if (!model) return [];
  const out: AnalyticDefine[] = [];
  const seen = new Set<string>();
  const add = (e: SpecEntry, population: boolean) => {
    if (e.kind === "function" || e.eliminated || seen.has(e.key)) return;
    seen.add(e.key);
    out.push({ library: e.library, name: e.name, returns: e.variants[0]?.returns ?? null, population,
               root: e.library === model.root });
  };
  for (const p of model.populations) add(p, true);
  for (const lib of model.libraries) for (const e of lib.entries) add(e, false);
  return out;
}

/** APP-VALUESET-HITS — the reads the measure filters by a value set, with each value set's id and version from the
 *  library that declares the name the read uses. A read whose value set no library declares is left out. */
export function valueSetReads(retrieves: SpecRetrieve[],
                              declared: { name: string; oid: string | null; version?: string | null; library: string }[],
): ValueSetReadDto[] {
  const out: ValueSetReadDto[] = [];
  for (const r of retrieves) {
    if (!r.valueSet || !r.codeProperty) continue;
    const libraries = new Set(r.usedBy.map((u) => u.library));
    const decl = declared.find((v) => v.name === r.valueSet && libraries.has(v.library) && v.oid)
      ?? declared.find((v) => v.name === r.valueSet && v.oid);
    if (!decl?.oid) continue;
    out.push({ type: r.type, path: r.codeProperty, name: decl.name, id: decl.oid,
               ...(decl.version ? { version: decl.version } : {}) });
  }
  return out;
}

/** APP-ANALYTICS — days from today to the period's last day, or null once it has closed. */
export function daysLeft(periodEnd: string | undefined, today: Date = new Date()): number | null {
  const m = periodEnd ? /^(\d{4})-(\d{2})-(\d{2})/.exec(periodEnd) : null;
  if (!m) return null;
  const end = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
  const now = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate());
  const days = Math.round((end - now) / 86_400_000);
  return days < 0 ? null : days;
}
