// APP-ANALYTICS — the Analytics view: what the data says through the measure.
//
// The Specification says what the measure means. This view shows the population through it: where patients stop
// and why, how the rate differs by stratum, how two defines differ, one patient's results, and which codes carry
// each value set. It computes nothing itself. Every figure is the server's (`insights/analytics.py`), read from the
// run's own results and the environment's data, as the signed-in user. The view only builds the QUESTION from what
// the page already derived from the ELM.
//
// Five sections, one strip (`APP-PANE-TABS`): Overview, Breakdowns, Compare, Patients, Terminology. The section is
// in the URL (`?section=`), so a link opens the same section (`APP-URL-ROUTING`).

import { Fragment, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { fetchComparison, fetchMemberDetail, fetchMembers, fetchStrata, fetchValueSetHits,
         type ResultReadScope } from "../library-client.ts";
import { Search } from "@cql-databricks/ui-kit/icons.tsx";
import {
  LANDING_LABEL, LANDINGS, analyticDefines, daysLeft, numeratorGate, valueSetReads,
  type AnalyticDefine, type ComparisonDto, type DefineRef, type ElementHitsDto, type Landing, type MemberDetailDto,
  type MemberPageDto, type StrataDto, type StratifiedCutDto,
} from "./analytics.ts";
import { summarizeValue } from "./defineValue.ts";
import type { Funnel } from "./model.ts";
import { partitions, rankedCriteria, type CohortFlowDto, type FlowGateDto, type FlowGateRequest } from "./specFlow.ts";
import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import type { Readout } from "./specScoring.ts";
import { PageWait, Spinner } from "./Wait.tsx";

export type AnalyticsSection = "overview" | "breakdowns" | "compare" | "patients" | "terminology";
export const ANALYTICS_SECTIONS: { id: AnalyticsSection; label: string }[] = [
  { id: "overview", label: "Overview" },
  { id: "breakdowns", label: "Breakdowns" },
  { id: "compare", label: "Compare" },
  { id: "patients", label: "Patients" },
  { id: "terminology", label: "Terminology" },
];
export function analyticsSection(token: string | null): AnalyticsSection {
  return ANALYTICS_SECTIONS.some((s) => s.id === token) ? token as AnalyticsSection : "overview";
}

interface Props {
  library: string;
  version: string;
  /** Why there is no document to analyse yet (compiling, or the CQL does not compile); null when there is one. */
  unavailable: string | null;
  /** The run's complete selection; null when nothing has been computed in this environment and period. */
  scope: (ResultReadScope & { environment: string }) | null;
  scoring: string | null;
  model: SpecModel | null;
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
  onSection: (s: AnalyticsSection) => void;
  /** Open a define in the Specification. */
  onOpenDefine: (name: string) => void;
}

const fmt = (n: number) => n.toLocaleString("en-US");
const pct = (v: number, digits = 1) => `${(v * 100).toFixed(digits)}%`;

export function AnalyticsView(props: Props) {
  const { scope, section, onSection, running, loading, unavailable } = props;
  return (
    <div className="mw-an">
      <div className="mw-an-tabs" role="tablist" aria-label="Analytics sections">
        {ANALYTICS_SECTIONS.map((s) => (
          <button key={s.id} role="tab" aria-selected={section === s.id} onClick={() => onSection(s.id)}>
            {s.label}
          </button>
        ))}
      </div>
      {unavailable ? (
        unavailable === "Compiling…" ? <PageWait>Compiling…</PageWait> : <div className="mw-empty">{unavailable}</div>
      ) : !scope ? (
        running ? <PageWait>Running the measure…</PageWait>
          : <div className="mw-empty">Analytics reads the measure's results. Refresh to run it in this environment
              and period.</div>
      ) : section === "overview" ? <Overview {...props} scope={scope} loading={loading} />
        : section === "breakdowns" ? <Breakdowns {...props} scope={scope} />
        : section === "compare" ? <Compare {...props} scope={scope} />
        : section === "patients" ? <Patients {...props} scope={scope} />
        : <Terminology {...props} scope={scope} />}
    </div>
  );
}

type Scoped = Props & { scope: ResultReadScope & { environment: string } };

/** One async read, keyed by its question, with its state. A 409 (`null`) is an answer: there is nothing to show. */
function useRead<T>(key: string | null, read: () => Promise<T | null>): { data: T | null; error: string | null;
                                                                         loading: boolean } {
  const [state, setState] = useState<{ key: string; data: T | null; error: string | null } | null>(null);
  useEffect(() => {
    if (key === null) return;
    let live = true;
    read().then((data) => { if (live) setState({ key, data, error: null }); })
      .catch((e: unknown) => { if (live) setState({ key, data: null, error: e instanceof Error ? e.message : String(e) }); });
    return () => { live = false; };
  }, [key]); // eslint-disable-line react-hooks/exhaustive-deps
  if (key === null) return { data: null, error: null, loading: false };
  return state?.key === key ? { ...state, loading: false } : { data: null, error: null, loading: true };
}

function Card({ title, sub, children, wide, cardRef }: {
  title: string; sub?: ReactNode; children: ReactNode; wide?: boolean; cardRef?: React.Ref<HTMLElement>;
}) {
  return (
    <section ref={cardRef} className={"mw-an-card" + (wide ? " wide" : "")}>
      <h3>{title}</h3>
      {sub && <p className="sub">{sub}</p>}
      {children}
    </section>
  );
}

function Failed({ error }: { error: string }) {
  return <p className="mw-an-err" role="alert">{error}</p>;
}

// ── Overview: APP-ANALYTICS headline, SPEC-REPORTED-RESULT, APP-DECISIVE-COUNT ───────────────────────────────────

function Overview({ funnel, readout, flow, scope, loading }: Scoped) {
  if (loading && !funnel) return <PageWait>Reading the figures…</PageWait>;
  const count = (name: string) => funnel?.stages.find((s) => s.name === name)?.count ?? null;
  const left = daysLeft(scope.periodEnd);
  const gaps = readout?.kind === "rate" ? readout.base - readout.numerator : null;
  return (
    <div className="mw-an-grid">
      <div className="mw-an-tiles wide">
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
      <Card wide title="Where patients stop"
        sub={<>Each bar is a population, counted as written. Under each gate, the criterion that alone stopped a patient
          leads, and patients stopped by two or more are counted together. Those parts add up to everyone who
          entered (<span className="mono">APP-DECISIVE-COUNT</span>). A decisive count is about its own gate: those
          patients would pass there, which does not mean they would reach the Numerator.</>}>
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
              <span className="nm">{s.name}</span>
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
          {c.define} <b className="tnum">{fmt(c.decisive)}</b>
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
      <Card wide title="Rate by stratum"
        sub={<>The measure scored among each group's patients only, with the same cascade as the reported rate. Each
          group shows its own denominator, so a small group reads as small.</>}>
        {!stratifiable ? <p className="mw-an-none">This measure's scoring is not stratified.</p>
          : strata.loading ? <p className="mw-an-wait"><Spinner /> Scoring each stratum…</p>
          : strata.error ? <Failed error={strata.error} />
          : strata.data ? <Cuts cuts={strata.data.cuts} overall={overall} />
          : <p className="mw-an-none">No strata for this run.</p>}
      </Card>
      <Card wide title="Which criteria fail together"
        sub={<>For each gate, the exact set of criteria each patient failed. The sets do not overlap, so they add up to
          everyone the gate stopped (<span className="mono">APP-FAILURE-COMBINATIONS</span>).</>}>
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
            <span className="crit">{crit.define}</span>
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
    <div className="mw-an-grid">
      <Card wide title="Compare two definitions"
        sub={<>Who meets one define only, both, or the other only. Use it for an original and a rebuilt feature, two
          candidate criteria, or a criterion against a population.</>}>
        <div className="mw-an-pick">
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
        {!key ? <p className="mw-an-none">Pick two defines.</p>
          : got.loading ? <p className="mw-an-wait"><Spinner /> Comparing…</p>
          : got.error ? <Failed error={got.error} />
          : got.data ? <ComparisonBar data={got.data} a={ra!.name} b={rb!.name} within={rw?.name ?? null} />
          : <p className="mw-an-none">No result to compare in this run.</p>}
      </Card>
    </div>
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

function ComparisonBar({ data, a, b, within }: { data: ComparisonDto; a: string; b: string; within: string | null }) {
  const total = data.aOnly + data.both + data.bOnly;
  const parts = [
    { k: "a", label: `${a} only`, n: data.aOnly },
    { k: "both", label: "Both", n: data.both },
    { k: "b", label: `${b} only`, n: data.bOnly },
  ];
  return (
    <div className="mw-an-compare">
      {total === 0 ? <p className="mw-an-none">Neither define names any patient{within ? ` in ${within}` : ""}.</p> : (
        <div className="stack">
          {parts.filter((p) => p.n > 0).map((p) => (
            <span key={p.k} className={`seg ${p.k}`} style={{ flexGrow: p.n }}
              data-tip={`${p.label}: ${fmt(p.n)} patients, ${pct(p.n / total)}`}>{fmt(p.n)}</span>
          ))}
        </div>
      )}
      <div className="legend">
        {parts.map((p) => <span key={p.k}><i className={p.k} />{p.label} · <b className="tnum">{fmt(p.n)}</b></span>)}
      </div>
      <p className="note">
        {fmt(data.aOnly + data.both)} meet {a}. {fmt(data.bOnly + data.both)} meet {b}.
        {within !== null && data.within !== undefined ? ` Counted within ${within}, ${fmt(data.within)} patients.` : ""}
      </p>
    </div>
  );
}

// ── Patients: APP-MEMBER-LIST, APP-MEMBER-DETAIL ─────────────────────────────────────────────────────────────

const PAGE = 50;

function Patients({ library, version, scope, scoring, gates, model, onOpenDefine }: Scoped) {
  const gate = numeratorGate(gates);
  const criteria = useMemo(() => (gate?.criteria ?? []).map((c) => ({ library: c.library, name: c.name })), [gate]);
  const [landing, setLanding] = useState<Landing | null>(scoring === "proportion" ? "not-met" : null);
  const [search, setSearch] = useState("");
  const [query, setQuery] = useState("");
  const [offset, setOffset] = useState(0);
  const [open, setOpen] = useState<string | null>(null);
  useEffect(() => { const t = setTimeout(() => { setQuery(search.trim()); setOffset(0); }, 300); return () => clearTimeout(t); }, [search]);
  const key = scoring ? JSON.stringify(["members", library, version, scope, scoring, criteria, landing, query, offset]) : null;
  const page = useRead<MemberPageDto>(key, () => fetchMembers(library, version, scope, {
    scoring: scoring!, criteria, landing, search: query || null, limit: PAGE, offset }));
  if (!scoring) return <div className="mw-empty">The measure declares no scoring, so its patients have no landing.</div>;
  return (
    <div className="mw-an-grid">
      <Card wide title="Patients in the Initial Population"
        sub={<>Where the score's cascade puts each patient, and which Numerator criteria they meet. Open a patient to see
          their result at every define. Patient rows are read as you, under your grants.</>}>
        <div className="mw-an-filter">
          {scoring === "proportion" && (
            <div className="chips" role="group" aria-label="Landing">
              <button aria-pressed={landing === null} onClick={() => { setLanding(null); setOffset(0); }}>All</button>
              {LANDINGS.map((l) => (
                <button key={l} aria-pressed={landing === l} onClick={() => { setLanding(l); setOffset(0); }}>
                  {LANDING_LABEL[l]}
                </button>
              ))}
            </div>
          )}
          <label className="search">
            <Search size={14} aria-hidden="true" />
            <input type="search" placeholder="Patient id contains…" value={search} aria-label="Search patient ids"
              onChange={(e) => setSearch(e.target.value)} />
          </label>
        </div>
        {page.loading ? <p className="mw-an-wait"><Spinner /> Reading patients…</p>
          : page.error ? <Failed error={page.error} />
          : page.data ? (
            <>
              <table className="mw-an-table">
                <thead><tr>
                  <th>Patient</th>{scoring === "proportion" && <th>Landing</th>}
                  {criteria.map((c) => <th key={keyOf(c)} className="c" title={c.name}>{c.name}</th>)}
                </tr></thead>
                <tbody>
                  {page.data.members.map((m) => (
                    <tr key={m.id} className={open === m.id ? "open" : ""} onClick={() => setOpen(open === m.id ? null : m.id)}>
                      <td className="mono"><button className="link" aria-expanded={open === m.id}>{m.id}</button></td>
                      {scoring === "proportion" && <td>{m.landing && <span className={`land ${m.landing}`}>{LANDING_LABEL[m.landing]}</span>}</td>}
                      {m.criteria.map((met, i) => (
                        <td key={i} className="c" aria-label={met ? "meets" : "does not meet"}>
                          <span className={"tick" + (met ? " met" : "")} />
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
              <div className="mw-an-pager">
                <span className="tnum">{page.data.total === 0 ? "No patients" : `${fmt(offset + 1)}–${fmt(Math.min(offset + PAGE, page.data.total))} of ${fmt(page.data.total)}`}</span>
                <button disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>Previous</button>
                <button disabled={offset + PAGE >= page.data.total} onClick={() => setOffset(offset + PAGE)}>Next</button>
              </div>
            </>
          ) : <p className="mw-an-none">No patient results for this run.</p>}
      </Card>
      {open && <PatientDetail key={open} library={library} version={version} scope={scope} subject={open} model={model}
        onClose={() => setOpen(null)} onOpenDefine={onOpenDefine} />}
    </div>
  );
}

function PatientDetail({ library, version, scope, subject, model, onClose, onOpenDefine }: {
  library: string; version: string; scope: ResultReadScope; subject: string; model: SpecModel | null;
  onClose: () => void; onOpenDefine: (name: string) => void;
}) {
  const defines = useMemo(() => analyticDefines(model), [model]);
  // The list is long, so an opened patient would sit below it out of sight. It scrolls into view as it opens.
  const card = useRef<HTMLElement>(null);
  useEffect(() => { card.current?.scrollIntoView?.({ behavior: "smooth", block: "start" }); }, []);
  const key = JSON.stringify(["member", library, version, scope, subject, defines.map(keyOf)]);
  const got = useRead<MemberDetailDto>(key, () => fetchMemberDetail(library, version, scope, subject, defines.map(pick)));
  const byKey = new Map<string, MemberDetailDto["values"][number]>(
    (got.data?.values ?? []).map((v) => [`${v.library}::${v.define}`, v]));
  const groups: { title: string; rows: AnalyticDefine[] }[] = [
    { title: "Populations", rows: defines.filter((d) => d.population) },
    ...[...new Set(defines.filter((d) => !d.population).map((d) => d.library))].map((lib) => ({
      title: lib, rows: defines.filter((d) => !d.population && d.library === lib) })),
  ];
  return (
    <Card wide cardRef={card} title={`Patient ${subject}`} sub="Their result at every define this run computed. A define the run holds no result for is left out.">
      <button className="mw-an-close" onClick={onClose} aria-label="Close the patient">Close</button>
      {got.loading ? <p className="mw-an-wait"><Spinner /> Reading this patient's results…</p>
        : got.error ? <Failed error={got.error} />
        : got.data ? groups.map((g) => {
          const rows = g.rows.filter((d) => byKey.has(keyOf(d)));
          if (rows.length === 0) return null;
          return (
            <div key={g.title} className="mw-an-detail">
              <h4>{g.title}</h4>
              {rows.map((d) => {
                const v = byKey.get(keyOf(d))!;
                return (
                  <div key={keyOf(d)} className="drow">
                    <span className={"tick" + (v.met ? " met" : "")} aria-label={v.met ? "met" : "not met"} />
                    {d.root ? <button className="link nm" onClick={() => onOpenDefine(d.name)}>{d.name}</button>
                      : <span className="nm">{d.name}</span>}
                    <span className="val">{v.elements !== undefined ? `${fmt(v.elements)} record${v.elements === 1 ? "" : "s"}`
                      : summarizeValue(v.value) || "—"}</span>
                  </div>
                );
              })}
            </div>
          );
        }) : <p className="mw-an-none">No results for this patient in this run.</p>}
    </Card>
  );
}

// ── Terminology: APP-VALUESET-HITS ───────────────────────────────────────────────────────────────────────────────

function Terminology({ scope, retrieves, valueSets }: Scoped) {
  const reads = useMemo(() => valueSetReads(retrieves, valueSets), [retrieves, valueSets]);
  const key = reads.length ? JSON.stringify(["valueset-hits", scope.environment, scope.warehouseId, reads]) : null;
  const got = useRead<{ elements: ElementHitsDto[] }>(key, () => fetchValueSetHits(scope.environment, scope.warehouseId, reads));
  return (
    <div className="mw-an-grid">
      {reads.length === 0 ? <div className="mw-empty">This measure reads no data through a value set.</div>
        : got.loading ? <PageWait>Counting codes in the environment's data…</PageWait>
        : got.error ? <Failed error={got.error} />
        : got.data ? got.data.elements.map((e) => <ElementCard key={`${e.type}.${e.path}`} element={e} />)
        : <p className="mw-an-none">No terminology figures for this environment.</p>}
    </div>
  );
}

function ElementCard({ element }: { element: ElementHitsDto }) {
  const total = Math.max(element.records, 1);
  return (
    <Card wide title={`${element.type}.${element.path}`}
      sub={element.error ? undefined : <>{fmt(element.records)} coded values on {element.type} records in this environment.
        A code system no value set read here uses can mean a local code that needs mapping.</>}>
      {element.error ? <Failed error={element.error} /> : (
        <>
          {element.systems.length > 0 && (
            <div className="mw-an-systems">
              {element.systems.map((s) => (
                <div key={s.system ?? "none"} className="srow">
                  <span className="nm mono">{s.system ?? "No system"}</span>
                  <span className="track"><span className={"fill" + (s.bound ? "" : " unbound")}
                    style={{ width: `${(s.records / total) * 100}%` }}
                    data-tip={`${s.system ?? "No system"}: ${fmt(s.records)} values, ${pct(s.records / total)}`} /></span>
                  <span className="v tnum">{pct(s.records / total)}</span>
                  <span className={"flag" + (s.bound ? "" : " unbound")}>{s.bound ? "In a value set" : "In no value set here"}</span>
                </div>
              ))}
            </div>
          )}
          {element.valueSets.map((v) => <ValueSetCodes key={`${v.id}|${v.version ?? ""}`} vs={v} />)}
        </>
      )}
    </Card>
  );
}

function ValueSetCodes({ vs }: { vs: ElementHitsDto["valueSets"][number] }) {
  const max = Math.max(...vs.hits.map((h) => h.records), 1);
  const carried = vs.expansion - vs.zeroHit;
  return (
    <div className="mw-an-vs">
      <h4>{vs.name} <span className="sub tnum">{fmt(carried)} of {fmt(vs.expansion)} codes carried
        {vs.version ? ` · version ${vs.version}` : ""}</span></h4>
      {vs.hits.length === 0 ? <p className="mw-an-none">No record in this environment carries a code of this value set.</p> : (
        <div className="codes">
          {vs.hits.map((h) => (
            <div key={`${h.system}|${h.code}`} className="crow">
              <span className="code mono">{h.code}</span>
              <span className="disp" title={h.display}>{h.display ?? ""}</span>
              <span className="track"><span className="fill" style={{ width: `${(h.records / max) * 100}%` }}
                data-tip={`${h.code} (${h.system}): ${fmt(h.records)} records`} /></span>
              <span className="v tnum">{fmt(h.records)}</span>
            </div>
          ))}
        </div>
      )}
      {vs.zeroHit > 0 && <p className="note">{fmt(vs.zeroHit)} code{vs.zeroHit === 1 ? "" : "s"} in the expansion appear on no record.</p>}
    </div>
  );
}
