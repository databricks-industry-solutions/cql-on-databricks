// APP-ANALYTICS — the Analytics view: what the data says through the measure.
//
// The Specification says what the measure means. This view shows the population through it: where patients stop
// and why, the rate over rolling windows and why it moved, how it differs by stratum, how two defines differ, one
// patient's journey, which codes carry each value set, and whether the data can carry the measure. It computes
// nothing itself. Every figure is the server's (`insights/`), read from the runs' own results and the environment's
// data, as the signed-in user. The view builds only the QUESTION, from what the page derived from the ELM
// (`analyticsReads.ts`, `specDocument.ts`, `specRetrieves.ts`), by rule.
//
// The sections are the left pane's tree (`AnalyticsNav.tsx`), and the section is in the URL. A section's filters are
// at its top. A define's name opens its lens (`SPEC-REF-LENS`).

import { Fragment, useMemo, useState, type ReactNode } from "react";
import { fetchComparison, fetchStrata, fetchValueSetHits, type ResultReadScope } from "../library-client.ts";
import type { SweepFrame } from "../run-client.ts";
import {
  analyticDefines, daysLeft, systemName, valueSetReads,
  type AnalyticDefine, type ComparisonDto, type DefineRef, type ElementHitsDto, type StrataDto, type StratifiedCutDto,
  type ValueSetHitsDto,
} from "./analytics.ts";
import { AnalyticsLensContext, Card, DefineName, Failed, fmt, pct, useRead, type AnalyticsLens } from "./analyticsKit.tsx";
import { ANALYTICS_SECTIONS, cardAnchor, type AnalyticsSection } from "./AnalyticsNav.tsx";
import { DataFitness } from "./AnalyticsFitness.tsx";
import { Trends, useSweep } from "./AnalyticsTrends.tsx";
import { earliestReach, elmReads, typeReads } from "./analyticsReads.ts";
import type { Funnel } from "./model.ts";
import { PatientJourney } from "./PatientJourney.tsx";
import type { JourneyTabs } from "./journeyTabs.ts";
import { partitions, rankedCriteria, type CohortFlowDto, type FlowGateDto, type FlowGateRequest } from "./specFlow.ts";
import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import type { Readout } from "./specScoring.ts";
import { PageWait, Spinner } from "./Wait.tsx";

export { ANALYTICS_SECTIONS, analyticsSection, type AnalyticsSection } from "./AnalyticsNav.tsx";

interface Props {
  library: string;
  version: string;
  /** Why there is no document to analyse yet (compiling, or the CQL does not compile); null when there is one. */
  unavailable: string | null;
  /** The run's complete selection; null when nothing has been computed in this environment and period. */
  scope: (ResultReadScope & { environment: string }) | null;
  /** DOC-ENVIRONMENT-PICKER, APP-COMPUTE-TARGET — what the sections that read the data alone read in. */
  environment: string | null;
  warehouseId?: string;
  periodStart?: string;
  periodEnd?: string;
  scoring: string | null;
  model: SpecModel | null;
  elmByLibrary: Map<string, unknown>;
  funnel: Funnel | null;
  readout: Readout;
  flow: CohortFlowDto | null;
  gates: FlowGateRequest[];
  retrieves: SpecRetrieve[];
  valueSets: { name: string; oid: string | null; version: string | null; library: string }[];
  /** The figures the page reads after a run are still arriving. */
  loading: boolean;
  running: boolean;
  section: AnalyticsSection;
  /** SPEC-REF-LENS — what a define's name opens. */
  lens: AnalyticsLens | null;
  /** APP-ROLLING-WINDOWS — run the open library over `windows` windows, as the page's own run would. */
  sweep: (windows: number, onFrame: (f: SweepFrame) => void) => Promise<void>;
}

/** The sections that read a run's results. Trends runs its own windows, and Terminology and Data Fitness read the
 *  environment's data, so they need no run. */
const NEEDS_RUN: ReadonlySet<AnalyticsSection> = new Set(["overview", "breakdowns", "compare", "journey"]);

export function AnalyticsView(props: Props) {
  const { scope, section, running, unavailable, environment, lens, model, elmByLibrary, retrieves } = props;
  const label = ANALYTICS_SECTIONS.find((s) => s.id === section)?.label ?? "";
  // Kept here, above the sections, so moving between sections keeps the windows and the open patients.
  const sweepKey = JSON.stringify([props.library, props.version, environment, props.periodStart, props.periodEnd,
                                   props.warehouseId]);
  const { state: sweep, run: startSweep } = useSweep(sweepKey, props.sweep);
  const [tabs, setTabs] = useState<{ key: string; tabs: JourneyTabs }>({ key: "", tabs: { open: [], active: null } });
  const tabKey = JSON.stringify([props.library, props.version, scope?.environment, scope?.periodStart]);
  const journeyTabs = tabs.key === tabKey ? tabs.tabs : { open: [], active: null };
  const read = useMemo(() => elmReads(elmByLibrary, model), [elmByLibrary, model]);
  const dates = read.dates;
  const reaches = useMemo(() => earliestReach(elmByLibrary, props.periodStart, props.periodEnd),
                          [elmByLibrary, props.periodStart, props.periodEnd]);
  const types = useMemo(() => typeReads(retrieves, read), [retrieves, read]);
  let body: ReactNode;
  if (unavailable) {
    body = unavailable === "Compiling…" ? <PageWait>Compiling…</PageWait> : <div className="mw-empty">{unavailable}</div>;
  } else if (NEEDS_RUN.has(section) && !scope) {
    body = running ? <PageWait>Running the measure…</PageWait>
      : <div className="mw-empty">This section reads the measure's results. Refresh to run it in this environment and
          period.</div>;
  } else if (!environment) {
    body = <div className="mw-empty">Pick an environment to read its data.</div>;
  } else if (section === "overview") body = <Overview {...props} scope={scope!} />;
  else if (section === "trends") {
    body = <Trends library={props.library} version={props.version} environment={environment}
      warehouseId={props.warehouseId} scoring={props.scoring} sweep={sweep} onSweep={startSweep} />;
  } else if (section === "breakdowns") body = <Breakdowns {...props} scope={scope!} />;
  else if (section === "compare") body = <Compare {...props} scope={scope!} />;
  else if (section === "journey") {
    body = <PatientJourney library={props.library} version={props.version} scope={scope!} scoring={props.scoring}
      gates={props.gates} model={model} retrieves={retrieves} valueSets={props.valueSets} dates={dates}
      reaches={reaches} tabs={journeyTabs} onTabs={(t) => setTabs({ key: tabKey, tabs: t })} />;
  } else if (section === "terminology") {
    body = <Terminology environment={environment} warehouseId={props.warehouseId} retrieves={retrieves}
      valueSets={props.valueSets} />;
  } else {
    body = <DataFitness environment={environment} warehouseId={props.warehouseId} reads={types}
      periodEnd={props.periodEnd} reaches={reaches} />;
  }
  return (
    <AnalyticsLensContext.Provider value={lens}>
      <div className="mw-an">
        <h2 className="mw-an-title">{label}</h2>
        {body}
      </div>
    </AnalyticsLensContext.Provider>
  );
}

type Scoped = Props & { scope: ResultReadScope & { environment: string } };

// ── Overview: SPEC-REPORTED-RESULT, APP-DECISIVE-COUNT ──────────────────────────────────────────────────────────

function Overview({ funnel, readout, flow, scope, loading }: Scoped) {
  if (loading && !funnel) return <PageWait>Reading the figures…</PageWait>;
  const count = (name: string) => funnel?.stages.find((s) => s.name === name)?.count ?? null;
  const left = daysLeft(scope.periodEnd);
  const gaps = readout?.kind === "rate" ? readout.base - readout.numerator : null;
  return (
    <div className="mw-an-grid">
      <div className="mw-an-tiles wide" id={cardAnchor("overview", "headline")}>
        <Tile label="Performance rate" value={readout?.kind === "rate" ? pct(readout.value) : "—"}
          detail={readout?.kind === "rate" ? <><b>{fmt(readout.numerator)}</b> of <b>{fmt(readout.base)}</b> after
            removals</> : "The measure's scoring states no rate"} hero />
        <Tile label="Open gaps" value={gaps === null ? "—" : fmt(gaps)} detail="In the denominator, not yet met" />
        <Tile label="Initial Population" value={count("Initial Population") === null ? "—" : fmt(count("Initial Population")!)}
          detail={funnel ? <>of <b>{fmt(funnel.total)}</b> patients evaluated</> : null} />
        <Tile label="Exclusions" value={count("Denominator Exclusions") === null ? "—" : fmt(count("Denominator Exclusions")!)}
          detail="Counted as written, before the cascade" />
        <Tile label="Days left" value={left === null ? "Closed" : fmt(left)}
          detail={left === null ? "The measurement period has ended" : "In the measurement period"} />
      </div>
      <Card wide id={cardAnchor("overview", "cascade")} title="Where patients stop"
        sub={<>Each bar is a population, counted as written. Under each gate, the criterion that alone stopped a patient
          leads, and patients stopped by two or more are counted together. Those parts add up to everyone who
          entered. A decisive count is about its own gate: those patients would pass there, which does not mean they
          would reach the Numerator.</>}>
        {funnel ? <Cascade funnel={funnel} flow={flow} /> : <p className="mw-an-none">No population figures for this run.</p>}
      </Card>
    </div>
  );
}

function Tile({ label, value, detail, hero }: { label: string; value: string; detail?: ReactNode; hero?: boolean }) {
  return (
    <div className={"mw-an-tile" + (hero ? " hero" : "")}>
      <div className="k">{label}</div>
      <div className="v tnum">{value}</div>
      {detail && <div className="d">{detail}</div>}
    </div>
  );
}

function Cascade({ funnel, flow }: { funnel: Funnel; flow: CohortFlowDto | null }) {
  const max = Math.max(funnel.total, 1);
  const gateOf = (stage: string) => flow?.gates.find((g) => g.stage === stage) ?? null;
  return (
    <div className="mw-an-cascade">
      {funnel.stages.map((s) => {
        const gate = gateOf(s.name);
        return (
          <div key={s.name} className="stage">
            <div className="row">
              <span className="nm">{gate ? <DefineName library={gate.library} name={s.name} /> : s.name}</span>
              <span className="track">
                <span className={"fill" + (s.name === "Numerator" ? " good" : s.name.includes("Exclu") ? " fail" : "")}
                  style={{ width: `${(s.count / max) * 100}%` }}
                  data-tip={`${s.name}: ${fmt(s.count)} patients, ${pct(s.count / max)} of the ${fmt(funnel.total)} evaluated`} />
              </span>
              <span className="n tnum">{fmt(s.count)}</span>
            </div>
            {gate && <Departures gate={gate} />}
          </div>
        );
      })}
      {flow?.omitted?.length ? <p className="mw-an-none">Not decomposed: {flow.omitted.join(", ")}.</p> : null}
    </div>
  );
}

function Departures({ gate }: { gate: FlowGateDto }) {
  const left = gate.entered - gate.passed;
  if (left <= 0) return null;
  // The detail sits under the population's own bar, so it names that population: which criteria kept patients out of
  // it, or, for an exclusion, which criteria put them in it.
  const verb = gate.polarity === "any-of" ? `In ${gate.stage} by` : `Kept out of ${gate.stage} by`;
  return (
    <div className="drops" aria-label={`${gate.stage}: ${fmt(left)} of ${fmt(gate.entered)} did not pass`}>
      <span className="lead">{verb}</span>
      {rankedCriteria(gate).filter((c) => c.decisive > 0).map((c) => (
        <span key={`${c.library}::${c.define}`} className="chip"
          data-tip={`${c.define}: decisive for ${fmt(c.decisive)}, failed by ${fmt(c.anyCause)} in all`}>
          <DefineName library={c.library} name={c.define} /> <b className="tnum">{fmt(c.decisive)}</b>
        </span>
      ))}
      {gate.multiple > 0 && (
        <span className="chip" data-tip="Failed two or more of these criteria">Two or more <b className="tnum">{fmt(gate.multiple)}</b></span>
      )}
      {!partitions(gate) && <span className="warn">These parts do not add up to {fmt(gate.entered)}.</span>}
      {gate.polarity === "any-of" ? (
        gate.reached !== left && (
          <span className="note">{fmt(gate.reached)} are in {gate.stage}, and {fmt(left)} meet at least one criterion
            listed.</span>)
      ) : gate.reached !== gate.passed && (
        <span className="note">{fmt(gate.reached)} reached {gate.stage}, and {fmt(gate.passed)} met every criterion
          listed.</span>
      )}
    </div>
  );
}

// ── Breakdowns: APP-RATE-BY-STRATUM, APP-FAILURE-COMBINATIONS ────────────────────────────────────────────────────

function Breakdowns({ library, version, scope, scoring, flow, readout }: Scoped) {
  const stratifiable = scoring === "proportion" || scoring === "ratio" || scoring === "cohort";
  const key = stratifiable ? JSON.stringify(["strata", library, version, scope, scoring]) : null;
  const strata = useRead<StrataDto>(key, () => fetchStrata(library, version, scope, scoring!));
  const gates = (flow?.gates ?? []).filter((g) => (g.combinations?.length ?? 0) > 1);
  const overall = readout?.kind === "rate" ? readout.value : null;
  return (
    <div className="mw-an-grid">
      <Card wide id={cardAnchor("breakdowns", "strata")} title="Rate by stratum"
        sub={<>The measure scored among each group's patients only, with the same cascade as the reported rate. Each
          group shows its own denominator, so a small group reads as small.</>}>
        {!stratifiable ? <p className="mw-an-none">This measure's scoring is not stratified.</p>
          : strata.loading ? <p className="mw-an-wait"><Spinner /> Scoring each stratum…</p>
          : strata.error ? <Failed error={strata.error} />
          : strata.data ? <Cuts cuts={strata.data.cuts} overall={overall} />
          : <p className="mw-an-none">No strata for this run.</p>}
      </Card>
      <Card wide id={cardAnchor("breakdowns", "combinations")} title="Which criteria fail together"
        sub={<>For each gate, the exact set of criteria each patient failed. The sets do not overlap, so they add up to
          everyone the gate stopped.</>}>
        {gates.length === 0 ? <p className="mw-an-none">No gate has more than one way to fail in this run.</p>
          : gates.map((g) => <Combinations key={g.stage} gate={g} />)}
      </Card>
    </div>
  );
}

/** A cut every patient is `Unknown` in says nothing about the rate, only that the field is not recorded, so those
 *  cuts are named on one line rather than drawn. */
function Cuts({ cuts, overall }: { cuts: StratifiedCutDto[]; overall: number | null }) {
  const blank = (c: StratifiedCutDto) => c.bins.every((b) => b.bin === "Unknown");
  const drawn = cuts.filter((c) => !blank(c));
  const unrecorded = cuts.filter(blank);
  return (
    <>
      <div className="mw-an-cuts">{drawn.map((c) => <CutChart key={c.id} cut={c} overall={overall} />)}</div>
      {unrecorded.length > 0 && (
        <p className="note">Not recorded for any patient in the denominator: {unrecorded.map((c) => c.label).join(", ")}.</p>
      )}
    </>
  );
}

function CutChart({ cut, overall }: { cut: StratifiedCutDto; overall: number | null }) {
  const bins = cut.bins.filter((b) => b.score.base !== undefined);
  const rated = bins.filter((b) => b.score.value !== undefined);
  return (
    <div className="mw-an-cut">
      <h4>{cut.label}</h4>
      {cut.note && <p className="note">{cut.note}</p>}
      <div className="dots">
        {bins.map((b) => (
          <div key={b.bin} className="drow">
            <span className="nm">{b.bin}</span>
            <span className="axis">
              {overall !== null && <span className="ref" style={{ left: `${overall * 100}%` }} aria-hidden="true" />}
              {b.score.value !== undefined && (
                <span className="dot" style={{ left: `${b.score.value * 100}%` }}
                  data-tip={`${b.bin}: ${pct(b.score.value)}, ${fmt(b.score.numerator ?? 0)} of ${fmt(b.score.base ?? 0)}`} />
              )}
            </span>
            <span className="v tnum">{b.score.value !== undefined ? pct(b.score.value) : "No base"}
              <span className="base"> · n={fmt(b.score.base ?? 0)}</span></span>
          </div>
        ))}
      </div>
      {overall !== null && <p className="note">Dashed line: the overall rate, {pct(overall)}.</p>}
      {rated.length === 0 && <p className="mw-an-none">No group in this cut has a denominator.</p>}
    </div>
  );
}

function Combinations({ gate }: { gate: FlowGateDto }) {
  const combos = gate.combinations ?? [];
  const max = Math.max(...combos.map((c) => c.subjects), 1);
  return (
    <div className="mw-an-combos">
      <h4>{gate.stage} <span className="sub">{fmt(gate.entered - gate.passed)} of {fmt(gate.entered)} did not pass</span></h4>
      <div className="mw-an-upset" style={{ gridTemplateColumns: `minmax(140px, 220px) repeat(${combos.length}, minmax(44px, 1fr))` }}>
        <span />
        {combos.map((c, i) => (
          <span key={i} className="col">
            <span className="n tnum">{fmt(c.subjects)}</span>
            <span className="bar" style={{ height: `${(c.subjects / max) * 96}px` }}
              data-tip={`Failed ${c.failed.map((f) => gate.criteria[f]?.define).join(" and ")}: ${fmt(c.subjects)} patients`} />
          </span>
        ))}
        {gate.criteria.map((crit, ci) => (
          <Fragment key={`${crit.library}::${crit.define}`}>
            <span className="crit"><DefineName library={crit.library} name={crit.define} /></span>
            {combos.map((c, i) => (
              <span key={i} className={"cell" + (c.failed.includes(ci) ? " on" : "")}
                aria-label={c.failed.includes(ci) ? `fails ${crit.define}` : undefined} />
            ))}
          </Fragment>
        ))}
      </div>
    </div>
  );
}

// ── Compare: APP-COMPARE-DEFINES ─────────────────────────────────────────────────────────────────────────────────

function Compare({ library, version, scope, model }: Scoped) {
  const defines = useMemo(() => analyticDefines(model), [model]);
  const populations = defines.filter((d) => d.population);
  const [a, setA] = useState<string>("");
  const [b, setB] = useState<string>("");
  const [within, setWithin] = useState<string>("");
  const ref = (k: string) => defines.find((d) => keyOf(d) === k) ?? null;
  const ra = ref(a), rb = ref(b), rw = within ? ref(within) : null;
  const key = ra && rb ? JSON.stringify(["compare", library, version, scope, keyOf(ra), keyOf(rb), within]) : null;
  const got = useRead<ComparisonDto>(key, () => fetchComparison(library, version, scope, pick(ra!), pick(rb!),
                                                                rw ? pick(rw) : null));
  return (
    <>
      <div className="mw-an-filters mw-an-pick" role="group" aria-label="Defines to compare">
        <DefinePicker label="A" value={a} onChange={setA} defines={defines} />
        <DefinePicker label="B" value={b} onChange={setB} defines={defines} />
        <label>
          <span className="k">Within</span>
          <select value={within} onChange={(e) => setWithin(e.target.value)}>
            <option value="">Every evaluated patient</option>
            {populations.map((d) => <option key={keyOf(d)} value={keyOf(d)}>{d.name}</option>)}
          </select>
        </label>
      </div>
      <div className="mw-an-grid">
        <Card wide title="Compare two definitions"
          sub={<>Who meets one define only, both, or the other only. Use it for an original and a rebuilt feature, two
            candidate criteria, or a criterion against a population.</>}>
          {!key ? <p className="mw-an-none">Pick two defines.</p>
            : got.loading ? <p className="mw-an-wait"><Spinner /> Comparing…</p>
            : got.error ? <Failed error={got.error} />
            : got.data ? <ComparisonBar data={got.data} a={ra!} b={rb!} within={rw} />
            : <p className="mw-an-none">No result to compare in this run.</p>}
        </Card>
      </div>
    </>
  );
}

const keyOf = (d: DefineRef) => `${d.library}::${d.name}`;
const pick = (d: AnalyticDefine): DefineRef => ({ library: d.library, name: d.name });

function DefinePicker({ label, value, onChange, defines }: {
  label: string; value: string; onChange: (v: string) => void; defines: AnalyticDefine[];
}) {
  const libraries = [...new Set(defines.map((d) => d.library))];
  return (
    <label>
      <span className="k">{label}</span>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">Pick a define</option>
        {libraries.map((lib) => (
          <optgroup key={lib} label={lib}>
            {defines.filter((d) => d.library === lib).map((d) => (
              <option key={keyOf(d)} value={keyOf(d)}>{d.name}{d.returns ? ` · ${d.returns}` : ""}</option>
            ))}
          </optgroup>
        ))}
      </select>
    </label>
  );
}

function ComparisonBar({ data, a, b, within }: { data: ComparisonDto; a: AnalyticDefine; b: AnalyticDefine;
                                                within: AnalyticDefine | null }) {
  const total = data.aOnly + data.both + data.bOnly;
  const parts = [
    { k: "a", label: <><DefineName library={a.library} name={a.name} /> only</>, text: `${a.name} only`, n: data.aOnly },
    { k: "both", label: <>Both</>, text: "Both", n: data.both },
    { k: "b", label: <><DefineName library={b.library} name={b.name} /> only</>, text: `${b.name} only`, n: data.bOnly },
  ];
  return (
    <div className="mw-an-compare">
      {total === 0 ? <p className="mw-an-none">Neither define names any patient{within ? ` in ${within.name}` : ""}.</p> : (
        <div className="stack">
          {parts.filter((p) => p.n > 0).map((p) => (
            <span key={p.k} className={`seg ${p.k}`} style={{ flexGrow: p.n }}
              data-tip={`${p.text}: ${fmt(p.n)} patients, ${pct(p.n / total)}`}>{fmt(p.n)}</span>
          ))}
        </div>
      )}
      <div className="legend">
        {parts.map((p) => <span key={p.k}><i className={p.k} />{p.label} · <b className="tnum">{fmt(p.n)}</b></span>)}
      </div>
      <p className="note">
        {fmt(data.aOnly + data.both)} meet {a.name}. {fmt(data.bOnly + data.both)} meet {b.name}.
        {within !== null && data.within !== undefined ? ` Counted within ${within.name}, ${fmt(data.within)} patients.` : ""}
      </p>
    </div>
  );
}

// ── Terminology: APP-VALUESET-HITS ───────────────────────────────────────────────────────────────────────────────

/** Each code system its slot in the categorical order, by first appearance across the page, so one system keeps one
 *  colour on every bar. A sixth and later system shares the last, grey, slot, and its label still names it. */
function systemSlots(elements: ElementHitsDto[]): Map<string, number> {
  const out = new Map<string, number>();
  for (const e of elements) for (const v of e.valueSets) for (const s of v.systems ?? []) {
    const k = s.system ?? "";
    if (!out.has(k)) out.set(k, Math.min(out.size, 5));
  }
  return out;
}

function Terminology({ environment, warehouseId, retrieves, valueSets }: {
  environment: string; warehouseId?: string; retrieves: SpecRetrieve[];
  valueSets: { name: string; oid: string | null; version: string | null; library: string }[];
}) {
  const reads = useMemo(() => valueSetReads(retrieves, valueSets), [retrieves, valueSets]);
  const key = reads.length ? JSON.stringify(["valueset-hits", environment, warehouseId, reads]) : null;
  const got = useRead<{ elements: ElementHitsDto[] }>(key, () => fetchValueSetHits(environment, warehouseId, reads));
  const pairs = useMemo(() => (got.data?.elements ?? []).flatMap((e) => e.valueSets.map((v) => ({ e, v }))), [got.data]);
  const [chosen, setChosen] = useState<string>("");
  const pairKey = (e: ElementHitsDto, v: ValueSetHitsDto) => `${e.type}.${e.path}|${v.id}|${v.version ?? ""}`;
  const current = pairs.find((p) => pairKey(p.e, p.v) === chosen) ?? pairs[0];
  const slots = useMemo(() => systemSlots(got.data?.elements ?? []), [got.data]);
  if (reads.length === 0) return <div className="mw-empty">This measure reads no data through a value set.</div>;
  return (
    <>
      <div className="mw-an-filters" role="group" aria-label="Terminology options">
        <label>
          <span className="k">Value set</span>
          <select value={current ? pairKey(current.e, current.v) : ""} onChange={(e) => setChosen(e.target.value)}
            disabled={!pairs.length}>
            {pairs.map(({ e, v }) => (
              <option key={pairKey(e, v)} value={pairKey(e, v)}>{v.name} on {e.type}.{e.path}</option>
            ))}
          </select>
        </label>
        <span className="note">Counts are records in this environment, not patients of the measure.</span>
      </div>
      {got.loading ? <PageWait>Counting codes in the environment's data…</PageWait>
        : got.error ? <Failed error={got.error} />
        : got.data ? (
          <div className="mw-an-grid">
            <Card wide id={cardAnchor("terminology", "mix")} title="Code system mix"
              sub={<>For each value set at each element it filters, the share of its hits from each code system, over the
                share of its codes each system holds. A value set the data feeds from one of its systems only can mean
                a missing feed. A system no value set read there uses can mean a local code that needs mapping.</>}>
              <SystemMix elements={got.data.elements} slots={slots} />
            </Card>
            <Card wide id={cardAnchor("terminology", "codes")}
              title={current ? `Hits by code: ${current.v.name} on ${current.e.type}.${current.e.path}` : "Hits by code"}
              sub="Records per code of the value set, most first, with the running share of all its hits.">
              {current ? <CodePareto vs={current.v} /> : <p className="mw-an-none">No value set is read here.</p>}
            </Card>
          </div>
        ) : <p className="mw-an-none">No terminology figures for this environment.</p>}
    </>
  );
}

function SystemMix({ elements, slots }: { elements: ElementHitsDto[]; slots: Map<string, number> }) {
  const used = [...slots.entries()];
  return (
    <div className="mw-an-mix">
      <ul className="mw-an-legend">
        {used.map(([s, i]) => <li key={s}><i className={`sys s${i}`} />{systemName(s || undefined)}</li>)}
      </ul>
      {elements.map((e) => (
        <div key={`${e.type}.${e.path}`} className="melem">
          <h4>{e.type}.{e.path} <span className="sub tnum">{fmt(e.records)} coded values</span></h4>
          {e.error ? <Failed error={e.error} /> : (
            <>
              {e.valueSets.map((v) => <MixRow key={`${v.id}|${v.version ?? ""}`} v={v} slots={slots} />)}
              {e.systems.filter((s) => !s.bound).length > 0 && (
                <p className="note">In no value set read here: {e.systems.filter((s) => !s.bound).map((s) =>
                  `${systemName(s.system)} (${pct(s.records / Math.max(e.records, 1))} of values)`).join(", ")}.</p>
              )}
            </>
          )}
        </div>
      ))}
    </div>
  );
}

function MixRow({ v, slots }: { v: ValueSetHitsDto; slots: Map<string, number> }) {
  const systems = v.systems ?? [];
  const hits = systems.reduce((n, s) => n + s.records, 0);
  const codes = systems.reduce((n, s) => n + s.codes, 0);
  const bar = (field: "records" | "codes", total: number, label: string) => (
    <span className={"mbar " + field} aria-label={label}>
      {systems.filter((s) => s[field] > 0).map((s) => (
        <span key={s.system ?? ""} className={`seg s${slots.get(s.system ?? "") ?? 5}`} style={{ flexGrow: s[field] }}
          data-tip={`${systemName(s.system)}: ${fmt(s[field])} ${field === "records" ? "records" : "codes"}, ${pct(s[field] / Math.max(total, 1))}`}>
          {field === "records" && s[field] / Math.max(total, 1) >= 0.12 ? `${systemName(s.system)} ${pct(s[field] / Math.max(total, 1), 0)}` : ""}
        </span>
      ))}
    </span>
  );
  return (
    <div className="mrow">
      <span className="nm">{v.name}<span className="sub tnum">{fmt(v.expansion - v.zeroHit)} of {fmt(v.expansion)} codes carried</span></span>
      <span className="bars">
        {hits > 0 ? bar("records", hits, `${v.name}: hits by code system`) : <span className="mw-an-none">No hits</span>}
        {bar("codes", codes, `${v.name}: codes held by code system`)}
      </span>
      <span className="v tnum">{fmt(hits)}<span className="base"> hits</span></span>
    </div>
  );
}

function CodePareto({ vs }: { vs: ValueSetHitsDto }) {
  const total = vs.hits.reduce((n, h) => n + h.records, 0) + (vs.otherRecords ?? 0);
  const max = Math.max(...vs.hits.map((h) => h.records), 1);
  let run = 0;
  if (vs.hits.length === 0) return <p className="mw-an-none">No record in this environment carries a code of this value set.</p>;
  return (
    <div className="mw-an-pareto">
      <div className="cols" style={{ gridTemplateColumns: `repeat(${vs.hits.length}, minmax(10px, 48px))` }}>
        {vs.hits.map((h) => {
          run += h.records;
          return (
            <span key={`${h.system}|${h.code}`} className="col"
              data-tip={`${h.code} ${h.display ?? ""} (${systemName(h.system)}): ${fmt(h.records)} records, ${pct(h.records / total)}; ${pct(run / total)} so far`}>
              <span className="bar" style={{ height: `${(h.records / max) * 100}%` }} />
              <span className="cum" style={{ bottom: `${(run / total) * 100}%` }} />
            </span>
          );
        })}
      </div>
      <table className="mw-an-codes">
        <thead><tr><th>Code</th><th>Display</th><th>System</th><th className="r">Records</th><th className="r">Share</th><th className="r">Running</th></tr></thead>
        <tbody>
          {(() => { let acc = 0; return vs.hits.map((h) => { acc += h.records; return (
            <tr key={`${h.system}|${h.code}`}><td className="mono">{h.code}</td><td>{h.display ?? ""}</td>
              <td>{systemName(h.system)}</td><td className="r tnum">{fmt(h.records)}</td>
              <td className="r tnum">{pct(h.records / total)}</td><td className="r tnum">{pct(acc / total)}</td></tr>); }); })()}
        </tbody>
      </table>
      <p className="note">
        {vs.otherRecords ? `${fmt(vs.otherRecords)} more records carry codes past the ${fmt(vs.hits.length)} shown. ` : ""}
        {vs.zeroHit > 0 ? `${fmt(vs.zeroHit)} code${vs.zeroHit === 1 ? "" : "s"} in the expansion appear on no record.` : ""}
        {vs.version ? ` Version ${vs.version}.` : ""}
      </p>
    </div>
  );
}
