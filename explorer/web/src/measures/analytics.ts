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
export interface ValueSetSystemDto { system?: string; codes: number; records: number; }
export interface ValueSetHitsDto {
  name: string; id: string; version?: string; expansion: number; hits: CodeHitDto[]; zeroHit: number;
  /** The records on carried codes past those in `hits`, so the two add up to every hit. */
  otherRecords?: number;
  systems?: ValueSetSystemDto[];
}
export interface SystemShareDto { system?: string; records: number; bound: boolean; }
export interface ElementHitsDto {
  type: string; path: string; records: number; valueSets: ValueSetHitsDto[]; systems: SystemShareDto[]; error?: string;
}
export interface ValueSetHitsResponse { elements: ElementHitsDto[]; }

/** APP-ROLLING-WINDOWS — one window of a sweep: its period, its run's address, its score or why it has none. */
export interface WindowAddress { periodStart: string; periodEnd: string; draft: string; resultSet: unknown; }
export interface SweptWindow {
  periodStart: string; periodEnd: string;
  address?: WindowAddress;
  score?: MeasureScoreDto | null;
  error?: string;
}

/** APP-RATE-MOVEMENT — where a patient was in one window and in a later one. `absent`: not in that window's Initial
 *  Population. */
export type Place = Landing | "absent";
export interface TransitionDto { from: Place; to: Place; subjects: number; }
export interface MovementDto { transitions: TransitionDto[]; }

/** APP-RATE-MOVEMENT — the change in the Numerator and the Denominator between two windows, each split by why it
 *  changed. Built from the transitions, so each part is an exact count of patients. */
export interface RateChange {
  numerator: { before: number; after: number; left: number; nowFail: number; nowPass: number; joined: number };
  denominator: { before: number; after: number; left: number; joined: number; nowIn: number; nowOut: number };
}
export function rateChange(transitions: TransitionDto[]): RateChange {
  const n = { before: 0, after: 0, left: 0, nowFail: 0, nowPass: 0, joined: 0 };
  const d = { before: 0, after: 0, left: 0, joined: 0, nowIn: 0, nowOut: 0 };
  // The reported rate's base is the Denominator after exclusions, less exceptions outside the Numerator, as the
  // score's cascade has it (SPEC-POPULATION-CASCADE): a patient at `not-met` or `numerator`.
  const base = (p: Place) => p === "not-met" || p === "numerator";
  for (const t of transitions) {
    const [a, b, k] = [t.from, t.to, t.subjects];
    if (a === "numerator") n.before += k;
    if (b === "numerator") n.after += k;
    if (a === "numerator" && b !== "numerator") { if (base(b)) n.nowFail += k; else n.left += k; }
    if (b === "numerator" && a !== "numerator") { if (base(a)) n.nowPass += k; else n.joined += k; }
    if (base(a)) d.before += k;
    if (base(b)) d.after += k;
    if (base(a) && !base(b)) { if (b === "absent") d.left += k; else d.nowOut += k; }
    if (base(b) && !base(a)) { if (a === "absent") d.joined += k; else d.nowIn += k; }
  }
  return { numerator: n, denominator: d };
}

/** APP-DATA-FITNESS */
export interface ElementFillDto { path: string; filled: number; absent?: boolean; }
export interface TypeFitnessDto {
  type: string; records: number; datedBy: string[]; months: { month: string; records: number }[]; undated: number;
  earliest?: string; latest?: string; elements: ElementFillDto[]; error?: string;
}
export interface HistoryCheckDto { reaches: string; patients: number; covered: number; }
export interface FitnessDto { types: TypeFitnessDto[]; history?: HistoryCheckDto; }

/** APP-PATIENT-TIMELINE */
export interface TimelineRecordDto {
  type: string; id?: string; date?: string; end?: string;
  codes: { system?: string; code?: string; display?: string }[];
  valueSets: string[]; defines: DefineRef[];
  /** APP-PATIENT-CARE-PLAN — the requests the record says it fulfils, as `Type/id`. */
  basedOn?: string[];
}
export interface TypeRecordsDto { type: string; records: TimelineRecordDto[]; total: number; dated: boolean; error?: string; }
export interface TimelineDto { subject: string; types: TypeRecordsDto[]; }

/** APP-PATIENT-STANDING */
export interface StandingDefine { library: string; name: string; kind: "number" | "quantity" | "count"; }
export interface StandingDto {
  library: string; define: string; kind: StandingDefine["kind"]; value?: number; unit?: string;
  patients: number; below: number; equal: number; low?: number; high?: number; bins: number[];
}
export interface StandingsDto { subject: string; standings: StandingDto[]; }

/** APP-PATIENT-STANDING — the patient's percentile: the share below them plus half the share equal to them, the
 *  usual mid-rank definition, so ties sit in the middle of their run. */
export function percentile(s: StandingDto): number | null {
  if (s.value === undefined || s.patients === 0) return null;
  return (s.below + s.equal / 2) / s.patients;
}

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

/** APP-VALUESET-HITS — a code system by the name a clinician uses, else the last segment of its URL. */
const SYSTEM_NAMES: Record<string, string> = {
  "http://loinc.org": "LOINC", "http://snomed.info/sct": "SNOMED CT", "http://www.ama-assn.org/go/cpt": "CPT",
  "http://www.nlm.nih.gov/research/umls/rxnorm": "RxNorm", "http://hl7.org/fhir/sid/icd-10": "ICD-10",
  "http://hl7.org/fhir/sid/icd-10-cm": "ICD-10-CM", "http://hl7.org/fhir/sid/icd-9-cm": "ICD-9-CM",
  "http://hl7.org/fhir/sid/cvx": "CVX", "http://hl7.org/fhir/sid/ndc": "NDC",
};
export const systemName = (s?: string) => (s ? SYSTEM_NAMES[s] ?? s.split(/[/#]/).filter(Boolean).pop() ?? s : "No system");


/** APP-RATE-AT-RISK — the Numerator and the base the rate is scored from, and the not-met patients who could cross. */
export interface RateAtRiskDto { numerator: number; notMet: number; atRisk: number; base: number; }

/** APP-FAILURE-COMBINATIONS-BY-STRATUM — one bin's entered and its failure sets, by cut. */
export interface FailureComboDto { failed: number[]; subjects: number; }
export interface StratumCombinationsDto { bin: string; entered: number; combinations: FailureComboDto[]; }
export interface CombinationCutDto { id: string; label: string; note?: string; bins: StratumCombinationsDto[]; }
export interface StratumCombinationsResponse { cuts: CombinationCutDto[]; }

/** APP-PATIENT-WINDOWS — one patient's place in each swept window, oldest first. */
export interface MemberWindowsDto { subject: string; landings: Place[]; }
