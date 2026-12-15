// APP-MEMBER-LIST, APP-MEMBER-DETAIL, APP-PATIENT-TABS, APP-PATIENT-TIMELINE, APP-PATIENT-STANDING — Patient Journey:
// a short list of patients beside the one open, each opened patient a tab, so a reader steps through patients and
// back without losing their place.
//
// The open patient reads as a case, in the bands of the HL7 CPG's knowledge architecture (CPG-12-00): the measure
// above (its period and how far back it looks), the case features below it (each define that keeps records, marked
// where its records fall) and the records under those (the patient's records of each type the measure reads). A
// record a define kept is filled; one the measure's value sets match but no define kept is hollow. A measure that
// reads requests gets a care-plan band, each request linked to the records based on it. Then where the patient's
// values sit among the Initial Population's, against the thresholds the CQL compares them with, and their result at
// every define. Every fact about a define comes from the ELM by rule (`analyticsLogic.ts`).

import { useMemo, useState } from "react";
import { Search, X } from "@cql-databricks/ui-kit/icons.tsx";
import { fetchMemberDetail, fetchMembers, fetchMemberWindows, fetchStanding, fetchTimeline,
         type ResultReadScope } from "../library-client.ts";
import {
  LANDING_LABEL, LANDINGS, analyticDefines, numeratorGate, percentile,
  type AnalyticDefine, type DefineRef, type Landing, type MemberDetailDto, type MemberPageDto, type MemberWindowsDto,
  type Place, type StandingDto, type StandingsDto, type SweptWindow, type TimelineDto, type TimelineRecordDto,
} from "./analytics.ts";
import { againstThreshold, agesOut, keyOf as factKey, nameOf, periodMonths, type LogicFacts, type Threshold,
         type Lookback } from "./analyticsLogic.ts";
import { Card, DefineName, Failed, fmt, useRead, useWidth } from "./analyticsKit.tsx";
import { closeTab, openTab, type JourneyTabs } from "./journeyTabs.ts";
import { cardAnchor } from "./AnalyticsNav.tsx";
import { recordDefines, recordReads, shift, standingKind, type DateReadDto } from "./analyticsReads.ts";
import { summarizeValue } from "./defineValue.ts";
import type { CohortFlowDto, FlowGateRequest } from "./specFlow.ts";
import type { SpecModel } from "./specModel.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import { Spinner } from "./Wait.tsx";

const PAGE = 25;
const MAX_STANDINGS = 12;

const keyOf = (d: DefineRef) => `${d.library}::${d.name}`;
const pick = (d: AnalyticDefine): DefineRef => ({ library: d.library, name: d.name });

/** What every open patient reads beside their own results: the ELM's facts, the run's flow and the swept windows. */
interface CaseContext {
  facts: LogicFacts;
  flow: CohortFlowDto | null;
  /** APP-PATIENT-WINDOWS — the windows Trends computed, oldest first, each with its run's address. */
  windows: SweptWindow[];
}

export function PatientJourney({ library, version, scope, scoring, gates, model, retrieves, valueSets, dates, reaches,
                                 tabs, onTabs, context }: {
  library: string; version: string; scope: ResultReadScope; scoring: string | null; gates: FlowGateRequest[];
  model: SpecModel | null; retrieves: SpecRetrieve[];
  valueSets: { name: string; oid: string | null; version: string | null; library: string }[];
  dates: Map<string, DateReadDto[]>; reaches: string | null; tabs: JourneyTabs; onTabs: (t: JourneyTabs) => void;
  context: CaseContext;
}) {
  const gate = numeratorGate(gates);
  const criteria = useMemo(() => (gate?.criteria ?? []).map((c) => ({ library: c.library, name: c.name })), [gate]);
  const [landing, setLanding] = useState<Landing | null>(scoring === "proportion" ? "not-met" : null);
  const [search, setSearch] = useState("");
  const [offset, setOffset] = useState(0);
  const query = search.trim();
  const key = scoring ? JSON.stringify(["members", library, version, scope, scoring, criteria, landing, query, offset]) : null;
  const page = useRead<MemberPageDto>(key, () => fetchMembers(library, version, scope, {
    scoring: scoring!, criteria, landing, search: query || null, limit: PAGE, offset }));
  if (!scoring) return <div className="mw-empty">The measure declares no scoring, so its patients have no landing.</div>;
  return (
    <>
      <div className="mw-an-filters" role="group" aria-label="Patient filters">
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
            onChange={(e) => { setSearch(e.target.value); setOffset(0); }} />
        </label>
        <span className="note">Patient rows are read as you, under your grants.</span>
      </div>
      <div className="mw-an-journey">
        <section className="mw-an-plist" id={cardAnchor("journey", "list")} aria-label="Patients">
          {page.loading ? <p className="mw-an-wait"><Spinner /> Reading patients…</p>
            : page.error ? <Failed error={page.error} />
            : page.data ? (
              <>
                <div className="scroll">
                  <table className="mw-an-table compact">
                    <thead><tr>
                      <th>Patient</th>{scoring === "proportion" && <th>Landing</th>}
                      {criteria.map((c, i) => <th key={keyOf(c)} className="c" title={c.name}>{i + 1}</th>)}
                    </tr></thead>
                    <tbody>
                      {page.data.members.map((m) => (
                        <tr key={m.id} className={tabs.active === m.id ? "open" : tabs.open.includes(m.id) ? "tabbed" : ""}
                          onClick={() => onTabs(openTab(tabs, m.id))}>
                          <td className="mono"><button className="link" aria-current={tabs.active === m.id}>{m.id}</button></td>
                          {scoring === "proportion" && <td>{m.landing && <span className={`land ${m.landing}`}>{LANDING_LABEL[m.landing]}</span>}</td>}
                          {m.criteria.map((met, i) => (
                            <td key={i} className="c" aria-label={`${criteria[i]?.name}: ${met ? "meets" : "does not meet"}`}>
                              <span className={"tick" + (met ? " met" : "")} />
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                {criteria.length > 0 && (
                  <ol className="mw-an-key">
                    {criteria.map((c) => <li key={keyOf(c)}><DefineName library={c.library} name={c.name} /></li>)}
                  </ol>
                )}
                <div className="mw-an-pager">
                  <span className="tnum">{page.data.total === 0 ? "No patients"
                    : `${fmt(offset + 1)}–${fmt(Math.min(offset + PAGE, page.data.total))} of ${fmt(page.data.total)}`}</span>
                  <button disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>Previous</button>
                  <button disabled={offset + PAGE >= page.data.total} onClick={() => setOffset(offset + PAGE)}>Next</button>
                </div>
              </>
            ) : <p className="mw-an-none">No patient results for this run.</p>}
        </section>
        <section className="mw-an-pdetail" aria-label="Open patients">
          {tabs.open.length === 0 ? <p className="mw-an-none">Open a patient from the list. Each one you open stays in
            a tab here.</p> : (
            <>
              <div className="mw-an-ptabs" role="tablist" aria-label="Open patients">
                {tabs.open.map((id) => (
                  <span key={id} className={"ptab" + (tabs.active === id ? " on" : "")}>
                    <button role="tab" aria-selected={tabs.active === id} className="mono"
                      onClick={() => onTabs({ ...tabs, active: id })}>{id}</button>
                    <button className="x" aria-label={`Close ${id}`} onClick={() => onTabs(closeTab(tabs, id))}>
                      <X size={12} aria-hidden="true" />
                    </button>
                  </span>
                ))}
              </div>
              {tabs.active && (
                <PatientCase key={tabs.active} library={library} version={version} scope={scope} subject={tabs.active}
                  scoring={scoring} model={model} gates={gates} retrieves={retrieves} valueSets={valueSets}
                  dates={dates} reaches={reaches} context={context} />
              )}
            </>
          )}
        </section>
      </div>
    </>
  );
}

function PatientCase({ library, version, scope, subject, scoring, model, gates, retrieves, valueSets, dates, reaches,
                       context }: {
  library: string; version: string; scope: ResultReadScope; subject: string; scoring: string | null;
  model: SpecModel | null; gates: FlowGateRequest[]; retrieves: SpecRetrieve[];
  valueSets: { name: string; oid: string | null; version: string | null; library: string }[];
  dates: Map<string, DateReadDto[]>; reaches: string | null; context: CaseContext;
}) {
  const { facts, flow } = context;
  const swept = context.windows.filter((w) => w.address);
  const defines = useMemo(() => analyticDefines(model), [model]);
  const types = useMemo(() => new Set(retrieves.map((r) => r.type)), [retrieves]);
  const reads = useMemo(() => recordReads(retrieves, dates, valueSets), [retrieves, dates, valueSets]);
  const keeping = useMemo(() => recordDefines(model, types), [model, types]);
  const ranked = useMemo(() => defines.flatMap((d) => {
    const kind = standingKind(d.returns);
    return kind ? [{ library: d.library, name: d.name, kind }] : [];
  }).slice(0, MAX_STANDINGS), [defines]);
  const detail = useRead<MemberDetailDto>(JSON.stringify(["member", library, version, scope, subject, defines.map(keyOf)]),
    () => fetchMemberDetail(library, version, scope, subject, defines.map(pick)));
  const timeline = useRead<TimelineDto>(reads.length ? JSON.stringify(["timeline", library, version, scope, subject, reads, keeping]) : null,
    () => fetchTimeline(library, version, scope, subject, reads, keeping));
  const standing = useRead<StandingsDto>(ranked.length ? JSON.stringify(["standing", library, version, scope, subject, ranked]) : null,
    () => fetchStanding(library, version, scope, subject, ranked));
  const across = useRead<MemberWindowsDto>(scoring === "proportion" && swept.length >= 2
    ? JSON.stringify(["windows", library, version, scope.environment, scope.warehouseId, subject, swept.map((w) => w.address)]) : null,
    () => fetchMemberWindows(library, version, scope.environment, scope.warehouseId, scoring!, subject,
                             swept.map((w) => w.address!)));
  const met = new Map((detail.data?.values ?? []).map((v) => [`${v.library}::${v.define}`, v]));
  return (
    <div className="mw-an-case">
      <Card wide title={`Patient ${subject}`} sub="Where the measure placed them, and which criteria decided it.">
        {detail.loading ? <p className="mw-an-wait"><Spinner /> Reading this patient's results…</p>
          : detail.error ? <Failed error={detail.error} />
          : <Decisions gates={gates} flow={flow} met={(d) => met.get(keyOf(d))?.met ?? null} />}
        {scoring === "proportion" && (
          <div className="mw-an-across" id={cardAnchor("journey", "windows")}>
            <span className="k">Across windows</span>
            {swept.length < 2 ? <span className="note">Compute windows in Trends to see where this patient landed in
                each.</span>
              : across.loading ? <span className="note"><Spinner /> Reading each window…</span>
              : across.error ? <Failed error={across.error} />
              : across.data && <WindowStrip windows={swept} landings={across.data.landings} />}
          </div>
        )}
      </Card>
      <Card wide id={cardAnchor("journey", "timeline")} title="Timeline"
        sub={<>The measure above, the defines that keep records in the middle, the patient's records below, on one time
          line. Filled: a define kept the record. Hollow: a value set the measure reads matches it, and no define kept
          it. Grey: neither.</>}>
        {timeline.loading ? <p className="mw-an-wait"><Spinner /> Reading this patient's records…</p>
          : timeline.error ? <Failed error={timeline.error} />
          : timeline.data ? <CaseTimeline data={timeline.data} periodStart={scope.periodStart} periodEnd={scope.periodEnd}
              reaches={reaches} keeping={keeping} facts={facts} />
          : <p className="mw-an-none">The measure retrieves no records.</p>}
      </Card>
      <Card wide id={cardAnchor("journey", "standing")} title="Where they sit"
        sub={<>For each define the CQL types as a number, a quantity or a list, the patient's value among the Initial
          Population patients who have one. The percentile counts half of any tie.</>}>
        {ranked.length === 0 ? <p className="mw-an-none">No define returns a number, a quantity or a list.</p>
          : standing.loading ? <p className="mw-an-wait"><Spinner /> Ranking this patient…</p>
          : standing.error ? <Failed error={standing.error} />
          : <div className="mw-an-standings">{(standing.data?.standings ?? []).map((s) => (
              <StandingRow key={`${s.library}::${s.define}`} s={s}
                thresholds={facts.thresholds(factKey(s.library, s.define))
                  .filter((t) => (t.via === "count") === (s.kind === "count"))} />))}</div>}
      </Card>
      <Card wide id={cardAnchor("journey", "results")} title="Result at each define"
        sub="Their result at every define this run computed. A define the run holds no result for is left out.">
        {detail.data && <Results defines={defines} detail={detail.data} facts={facts} />}
      </Card>
    </div>
  );
}

/** APP-PATIENT-TIMELINE — the gates as the patient met them: for each, the criteria that kept them out or put them in. */
function Decisions({ gates, flow, met }: { gates: FlowGateRequest[]; flow: CohortFlowDto | null;
                                           met: (d: DefineRef) => boolean | null }) {
  const rows = gates.map((g) => {
    const stage = met({ library: g.stageLibrary, name: g.stage });
    const failed = g.criteria.filter((c) => {
      const m = met({ library: c.library, name: c.name });
      return m !== null && (g.polarity === "any-of" ? m : !m);
    });
    // APP-PATIENT-PEERS — the gate's own crosstab holds how many patients failed exactly this set.
    const known = g.criteria.every((c) => met({ library: c.library, name: c.name }) !== null);
    const set = g.criteria.flatMap((c, i) => (failed.includes(c) ? [i] : [])).join(",");
    const peers = known && failed.length > 0
      ? flow?.gates.find((x) => x.stage === g.stage)?.combinations?.find((c) => c.failed.join(",") === set)?.subjects ?? null
      : null;
    return { g, stage, failed, peers };
  }).filter((r) => r.stage !== null);
  if (rows.length === 0) return <p className="mw-an-none">No population result for this patient in this run.</p>;
  return (
    <ul className="mw-an-decide">
      {rows.map(({ g, stage, failed, peers }) => (
        <li key={g.stage}>
          <span className={"tick" + (stage ? " met" : "")} aria-label={stage ? "in" : "not in"} />
          <span className="nm"><DefineName library={g.stageLibrary} name={g.stage} /></span>
          <span className="why">{stage ? "In" : "Not in"}
            {failed.length > 0 && <>{g.polarity === "any-of" ? ", by " : ", kept out by "}
              {failed.map((c, i) => <span key={c.name}>{i > 0 ? ", " : ""}<DefineName library={c.library} name={c.name} /></span>)}</>}
            {peers !== null && <span className="peers">{fmt(peers)} patient{peers === 1 ? "" : "s"}, this one included,{" "}
              {g.polarity === "any-of" ? "are in by exactly this set" : "fail exactly this set"}.</span>}
          </span>
        </li>
      ))}
    </ul>
  );
}

const DAY = 86_400_000;
const time = (iso: string) => Date.UTC(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1, Number(iso.slice(8, 10)));

/** APP-PATIENT-CARE-PLAN — a FHIR request type, by the FHIR naming rule: its name ends in `Request`. */
const isRequest = (type: string) => /Request$/.test(type);

function CaseTimeline({ data, periodStart, periodEnd, reaches, keeping, facts }: {
  data: TimelineDto; periodStart?: string; periodEnd?: string; reaches: string | null; keeping: DefineRef[];
  facts: LogicFacts;
}) {
  const [box, width] = useWidth<HTMLElement>(760);
  // APP-PATIENT-TIMELINE — a case feature the reader picked: its records stand out, and the defines it feeds are named.
  const [focus, setFocus] = useState<string | null>(null);
  const records = data.types.flatMap((t) => t.records.filter((r) => r.date));
  const ps = periodStart ?? records[0]?.date ?? "2026-01-01", pe = periodEnd ?? ps;
  const from0 = reaches ?? new Date(time(ps) - 365 * DAY).toISOString().slice(0, 10);
  const earliest = records.reduce((m, r) => (r.date! < m ? r.date! : m), ps);
  const latest = records.reduce((m, r) => ((r.end ?? r.date!) > m ? (r.end ?? r.date!) : m), pe);
  const t0 = time(earliest > from0 ? earliest : from0), t1 = time(latest);
  const hidden = records.filter((r) => time(r.date!) < t0).length;
  const W = Math.max(width, 480), L = 170, R = 12, LANE = 26, x = (iso: string) => L + ((time(iso) - t0) / ((t1 - t0) || DAY)) * (W - L - R);
  const keptBy = (d: DefineRef) => records.filter((r) => r.defines.some((k) => k.library === d.library && k.name === d.name));
  const featureRows = keeping.filter((d) => keptBy(d).length > 0);
  const requestRows = data.types.filter((t) => isRequest(t.type));
  const typeRows = data.types.filter((t) => !isRequest(t.type));
  // APP-PATIENT-CARE-PLAN — each record that names a request it is based on, linked to that request.
  const requestAt = new Map<string, TimelineRecordDto>(requestRows.flatMap((t) => t.records.filter((r) => r.id && r.date)
    .map((r) => [`${t.type}/${r.id}`, r] as const)));
  const fulfilled = new Set<string>(records.flatMap((r) => (r.basedOn ?? []).filter((b) => requestAt.has(b))));
  // Year lines, and quarter lines too when the time line spans three years or less.
  const years: string[] = [];
  const quarters = t1 - t0 <= 3 * 366 * DAY;
  for (let y = new Date(t0).getUTCFullYear(); y <= new Date(t1).getUTCFullYear(); y++) {
    for (const m of quarters ? ["01", "04", "07", "10"] : ["01"]) {
      const at = `${y}-${m}-01`;
      if (time(at) > t0 && time(at) <= t1) years.push(at);
    }
  }
  const bandTop = 0, featTop = 2 * LANE + 10, planTop = featTop + featureRows.length * LANE + (requestRows.length ? 24 : 0);
  const recTop = planTop + requestRows.length * LANE + 24;
  const H = recTop + typeRows.length * LANE + 26;
  const laneOf = new Map([...requestRows.map((t, i) => [t.type, planTop + i * LANE + LANE / 2] as const),
                          ...typeRows.map((t, i) => [t.type, recTop + i * LANE + LANE / 2] as const)]);
  const lookbackOf = (r: TimelineRecordDto): { d: DefineRef; back: Lookback } | null => {
    for (const d of r.defines) { const back = facts.lookback(factKey(d.library, d.name)); if (back) return { d, back }; }
    return null;
  };
  const tip = (r: TimelineRecordDto) => {
    const evidence = r.date ? lookbackOf(r) : null;
    const until = evidence ? agesOut(r.date!, evidence.back) : null;
    return [
      `${r.type}${r.id ? ` ${r.id}` : ""}`, `${r.date}${r.end && r.end !== r.date ? ` to ${r.end}` : ""}`,
      ...r.codes.slice(0, 2).map((c) => `${c.code ?? ""} ${c.display ?? ""}`.trim()),
      r.valueSets.length ? `In ${r.valueSets.join(", ")}` : "In no value set the measure reads",
      r.defines.length ? `Kept by ${r.defines.map((d) => d.name).join(", ")}` : "Kept by no define",
      ...(until ? [`Counts while the period ${evidence!.back.bound === "Start" ? "starts" : "ends"} on or before ${until}`] : []),
      ...(r.basedOn?.length ? [`Based on ${r.basedOn.join(", ")}`] : []),
    ].join(" · ");
  };
  const focused = (r: TimelineRecordDto) => focus !== null && r.defines.some((d) => factKey(d.library, d.name) === focus);
  const tone = (r: TimelineRecordDto) => (focus === null ? "" : focused(r) ? " focus" : " dim");
  const mark = (r: TimelineRecordDto, cy: number, key: string) => {
    const kind = r.defines.length ? "kept" : r.valueSets.length ? "matched" : "other";
    if (r.end && r.end > r.date!) {
      return <rect key={key} className={`rec ${kind}${tone(r)}`} x={x(r.date!)} y={cy - 5} width={Math.max(x(r.end) - x(r.date!), 6)}
        height={10} rx={5}><title>{tip(r)}</title></rect>;
    }
    return <circle key={key} className={`rec ${kind}${tone(r)}`} cx={x(r.date!)} cy={cy} r={kind === "other" ? 3 : 5}><title>{tip(r)}</title></circle>;
  };
  const toggle = (k: string) => setFocus((f) => (f === k ? null : k));
  const feeds = focus ? facts.feeds(focus) : [];
  return (
    <figure className="mw-an-tl" ref={box}>
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`Timeline of ${fmt(records.length)} records`}>
        <text className="band" x={4} y={bandTop + 16}>Measure</text>
        {reaches && time(reaches) >= t0 && (
          <rect className="reach" x={x(reaches)} y={bandTop + 4} width={x(ps) - x(reaches)} height={LANE - 6} rx={4}>
            <title>{`The logic looks back to ${reaches}`}</title></rect>
        )}
        <rect className="period" x={x(ps)} y={bandTop + 4} width={Math.max(x(pe) - x(ps), 2)} height={LANE - 6} rx={4}>
          <title>{`Measurement period ${ps} to ${pe}`}</title></rect>
        <text className="lbl" x={x(ps) + 6} y={bandTop + 19}>Measurement period</text>
        {years.map((y) => (
          <g key={y}>
            <line className="grid" x1={x(y)} x2={x(y)} y1={featTop - 6} y2={H - 20} />
            <text className="tick" x={x(y)} y={H - 6} textAnchor="middle">
              {y.endsWith("-01-01") ? y.slice(0, 4) : `Q${(Number(y.slice(5, 7)) + 2) / 3}`}</text>
          </g>
        ))}
        <text className="band" x={4} y={featTop - 12}>Case features</text>
        {featureRows.map((d, i) => {
          const cy = featTop + i * LANE + LANE / 2;
          const k = factKey(d.library, d.name);
          const asserted = facts.asserted(k);
          return (
            <g key={k} className={"feature" + (focus === k ? " on" : focus ? " dim" : "")} role="button" tabIndex={0}
              aria-pressed={focus === k} aria-label={`${d.name}, ${asserted ? "asserted" : "inferred"}: show its records`}
              onClick={() => toggle(k)} onKeyDown={(e) => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); toggle(k); } }}>
              <rect className="hit" x={0} y={cy - LANE / 2} width={W} height={LANE} />
              <text className="row" x={L - 22} y={cy + 4} textAnchor="end">{d.name.length > 22 ? `${d.name.slice(0, 21)}…` : d.name}</text>
              <text className={"kind " + (asserted ? "asserted" : "inferred")} x={L - 8} y={cy + 4} textAnchor="end">
                {asserted ? "A" : "I"}<title>{asserted ? "Asserted: reads records itself" : "Inferred: built from other defines"}</title></text>
              <line className="lane" x1={L} x2={W - R} y1={cy} y2={cy} />
              {keptBy(d).filter((r) => time(r.date!) >= t0).map((r, n) => (
                <circle key={n} className="feat" cx={x(r.date!)} cy={cy} r={5}><title>{`${d.name} · ${tip(r)}`}</title></circle>
              ))}
            </g>
          );
        })}
        {requestRows.length > 0 && <text className="band" x={4} y={planTop - 8}>Care plan</text>}
        {requestRows.map((t) => {
          const cy = laneOf.get(t.type)!;
          return (
            <g key={t.type}>
              <text className="row" x={L - 8} y={cy + 4} textAnchor="end">{t.type} · {fmt(t.total)}</text>
              <line className="lane" x1={L} x2={W - R} y1={cy} y2={cy} />
              {t.records.filter((r) => r.date && time(r.date) >= t0).map((r, k) => (
                <circle key={k} className={"req" + (fulfilled.has(`${t.type}/${r.id}`) ? " done" : "") + tone(r)}
                  cx={x(r.date!)} cy={cy} r={5}>
                  <title>{`${tip(r)} · ${fulfilled.has(`${t.type}/${r.id}`) ? "A record is based on it" : "No record is based on it"}`}</title>
                </circle>
              ))}
            </g>
          );
        })}
        {records.flatMap((r) => (r.basedOn ?? []).flatMap((b) => {
          const req = requestAt.get(b);
          const [y1, y2] = [laneOf.get(b.split("/")[0]!), laneOf.get(r.type)];
          if (!req || y1 === undefined || y2 === undefined || time(req.date!) < t0) return [];
          return [<line key={`${b}->${r.type}/${r.id}`} className="link" x1={x(req.date!)} y1={y1} x2={x(r.date!)} y2={y2}>
            <title>{`${b} to ${r.type} ${r.id ?? ""}`}</title></line>];
        }))}
        <text className="band" x={4} y={recTop - 4}>Records</text>
        {typeRows.map((t) => {
          const cy = laneOf.get(t.type)!;
          return (
            <g key={t.type}>
              <text className="row" x={L - 8} y={cy + 4} textAnchor="end">{t.type} · {fmt(t.total)}</text>
              <line className="lane" x1={L} x2={W - R} y1={cy} y2={cy} />
              {t.records.filter((r) => r.date && time(r.date) >= t0).map((r, k) => mark(r, cy, `${t.type}-${k}`))}
            </g>
          );
        })}
      </svg>
      <ul className="mw-an-legend">
        <li><i className="kept" />Kept by a define</li><li><i className="matched" />In a value set, kept by none</li>
        <li><i className="other" />Neither</li><li><i className="period" />Measurement period</li>
        {reaches && <li><i className="reach" />How far back the logic looks</li>}
        {featureRows.length > 0 && <li><b>A</b> asserted: reads records itself · <b>I</b> inferred: built from other defines</li>}
        {requestRows.length > 0 && <><li><i className="req done" />Request a record is based on</li>
          <li><i className="req" />Request no record is based on</li></>}
      </ul>
      {focus && (
        <p className="note mw-an-feeds">
          <DefineName library={focus.slice(0, focus.indexOf("::"))} name={nameOf(focus)} /> {feeds.length
            ? <>feeds {feeds.map((f, i) => <span key={f}>{i > 0 ? ", " : ""}<DefineName library={f.slice(0, f.indexOf("::"))} name={nameOf(f)} /></span>)}.</>
            : "feeds no other define."}
          {" "}<button className="link" onClick={() => setFocus(null)}>Show all records</button>
        </p>
      )}
      <Evidence records={records} lookbackOf={lookbackOf} periodStart={ps} periodEnd={pe} />
      {hidden > 0 && <p className="note">{fmt(hidden)} earlier record{hidden === 1 ? "" : "s"} fall before the time line.</p>}
      {data.types.filter((t) => t.error || !t.dated).map((t) => (
        <p key={t.type} className="note">{t.type}: {t.error ?? "the measure reads no date on this type, so its records are not placed."}</p>
      ))}
      {data.types.some((t) => t.total > t.records.length) && (
        <p className="note">Each type shows its latest {fmt(500)} records.</p>
      )}
    </figure>
  );
}

/** APP-PATIENT-EVIDENCE — each record a define with a lookback kept, and the day it ages out of that lookback. The
 *  next period is this one moved on by its own length. */
function Evidence({ records, lookbackOf, periodStart, periodEnd }: {
  records: TimelineRecordDto[]; lookbackOf: (r: TimelineRecordDto) => { d: DefineRef; back: Lookback } | null;
  periodStart: string; periodEnd: string;
}) {
  const months = periodMonths(periodStart, periodEnd);
  const rows = records.flatMap((r) => {
    const e = lookbackOf(r);
    const until = e && r.date ? agesOut(r.date, e.back) : null;
    if (!e || !until) return [];
    const nextBound = shift(e.back.bound === "Start" ? periodStart : periodEnd, months, "month");
    return [{ r, d: e.d, back: e.back, until, next: nextBound !== null && nextBound <= until }];
  }).sort((a, b) => a.until.localeCompare(b.until)).slice(0, 8);
  if (rows.length === 0) return null;
  return (
    <table className="mw-an-table compact mw-an-evidence">
      <caption>Evidence and when it ages out</caption>
      <thead><tr><th>Kept by</th><th>Record</th><th>Counts while the period</th><th>Next period</th></tr></thead>
      <tbody>{rows.map(({ r, d, back, until, next }) => (
        <tr key={`${r.type}/${r.id}/${d.name}`}>
          <td><DefineName library={d.library} name={d.name} /></td>
          <td className="tnum">{r.type} {r.date}</td>
          <td className="tnum">{back.bound === "Start" ? "starts" : "ends"} on or before {until}</td>
          <td>{next ? "Still counts" : <b>Ages out before it</b>}</td>
        </tr>))}</tbody>
    </table>
  );
}

/** APP-PATIENT-WINDOWS — where the patient landed in each swept window, oldest first. */
function WindowStrip({ windows, landings }: { windows: SweptWindow[]; landings: Place[] }) {
  const label = (l: Place) => (l === "absent" ? "Not in the Initial Population" : LANDING_LABEL[l]);
  const present = [...new Set(landings)];
  return (
    <>
      <span className="mw-an-strip" role="list" aria-label="Landing in each window">
        {windows.map((w, i) => {
          const l = landings[i] ?? "absent";
          return <i key={w.periodEnd} role="listitem" className={`land ${l}`} aria-label={`${w.periodStart} to ${w.periodEnd}: ${label(l)}`}
            data-tip={`${w.periodStart} to ${w.periodEnd}: ${label(l)}`} />;
        })}
      </span>
      <span className="mw-an-strip-key">
        {present.map((l) => <span key={l}><i className={`land ${l}`} />{label(l)}</span>)}
        <span className="note">Oldest first, the last is the open period.</span>
      </span>
    </>
  );
}

function StandingRow({ s, thresholds }: { s: StandingDto; thresholds: Threshold[] }) {
  const p = percentile(s);
  const max = Math.max(...s.bins, 1);
  const at = s.value !== undefined && s.low !== undefined && s.high !== undefined
    ? Math.min(Math.floor(((s.value - s.low) / ((s.high - s.low) || 1)) * s.bins.length), s.bins.length - 1) : -1;
  const value = s.value === undefined ? "No value"
    : s.kind === "count" ? `${fmt(s.value)} record${s.value === 1 ? "" : "s"}` : `${fmt(Number(s.value.toFixed(2)))}${s.unit ? ` ${s.unit}` : ""}`;
  return (
    <div className="srow">
      <span className="nm"><DefineName library={s.library} name={s.define} /></span>
      <span className="hist" aria-hidden="true">
        {s.bins.map((n, i) => <i key={i} className={i === at ? "me" : ""} style={{ height: `${(n / max) * 100}%` }} />)}
      </span>
      <span className="v tnum">{value}</span>
      <span className="p tnum" data-tip={p === null ? undefined
        : `${fmt(s.below)} of ${fmt(s.patients)} below, ${fmt(s.equal)} equal, range ${fmt(s.low ?? 0)} to ${fmt(s.high ?? 0)}`}>
        {p === null ? "—" : `${ordinal(Math.round(p * 100))} percentile`}<span className="base">of {fmt(s.patients)}</span>
      </span>
      {s.value !== undefined && thresholds.map((t) => {
        const against = againstThreshold(s.value!, s.unit, t);
        if (!against) return null;
        const unit = t.unit ?? (s.kind === "count" ? "" : s.unit ?? "");
        const amount = `${fmt(Number(against.distance.toFixed(2)))}${unit ? ` ${unit}` : ""}`;
        const side = s.value! > t.value ? "above" : s.value! < t.value ? "below" : "at";
        return (
          <span key={`${t.in}${t.op}${t.value}`} className={"thr" + (against.holds ? " holds" : "")}>
            <DefineName library={t.in.slice(0, t.in.indexOf("::"))} name={nameOf(t.in)} /> asks {t.op} {fmt(t.value)}{t.unit ? ` ${t.unit}` : ""}:{" "}
            {side === "at" ? "exactly at it" : `${amount} ${side} it`}, so it {against.holds ? "holds" : "does not hold"}.
          </span>
        );
      })}
    </div>
  );
}

function ordinal(n: number): string {
  const s = n % 100 >= 11 && n % 100 <= 13 ? "th" : ({ 1: "st", 2: "nd", 3: "rd" } as Record<number, string>)[n % 10] ?? "th";
  return `${n}${s}`;
}

function Results({ defines, detail, facts }: { defines: AnalyticDefine[]; detail: MemberDetailDto; facts: LogicFacts }) {
  const byKey = new Map(detail.values.map((v) => [`${v.library}::${v.define}`, v]));
  const groups: { title: string; rows: AnalyticDefine[] }[] = [
    { title: "Populations", rows: defines.filter((d) => d.population) },
    ...[...new Set(defines.filter((d) => !d.population).map((d) => d.library))].map((lib) => ({
      title: lib, rows: defines.filter((d) => !d.population && d.library === lib) })),
  ];
  return (
    <>
      {groups.map((g) => {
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
                  <span className="nm"><DefineName library={d.library} name={d.name} />
                    {facts.defines.has(factKey(d.library, d.name)) && (
                      <span className="kind">{facts.asserted(factKey(d.library, d.name)) ? "asserted" : "inferred"}</span>)}</span>
                  <span className="val">{v.elements !== undefined ? `${fmt(v.elements)} record${v.elements === 1 ? "" : "s"}`
                    : summarizeValue(v.value) || "—"}</span>
                </div>
              );
            })}
          </div>
        );
      })}
    </>
  );
}

