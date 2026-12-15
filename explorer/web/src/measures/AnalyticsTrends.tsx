// APP-ROLLING-WINDOWS, APP-RATE-MOVEMENT — the measure over rolling windows, why its rate moved between two of them,
// and who moved.
//
// A window is a run of the same library over a period as long as the open one, stepped back a month or a year at a
// time (`insights/trend.py`). A period shorter than a year is a season, so its windows step a year by default and
// compare the same season each year (`analyticsLogic.seasonal`). The sweep is started by the reader, since it is one
// run per window. Each window's results are kept like any run's, so a second sweep reuses them.

import { useCallback, useMemo, useRef, useState } from "react";
import { fetchMovement } from "../library-client.ts";
import type { SweepFrame } from "../run-client.ts";
import { LANDING_LABEL, rateChange, type MovementDto, type Place, type SweptWindow } from "./analytics.ts";
import { Card, Failed, fmt, pct, useRead, useWidth } from "./analyticsKit.tsx";
import { seasonal } from "./analyticsLogic.ts";
import { cardAnchor } from "./AnalyticsNav.tsx";
import type { MeasureScoreDto } from "./specScoring.ts";
import { Spinner } from "./Wait.tsx";

export type Step = "month" | "year";
export const WINDOW_COUNTS: Record<Step, readonly number[]> = { month: [6, 12, 24], year: [3, 5, 10] };
export type SweepStart = (windows: number, step: Step, onFrame: (f: SweepFrame) => void) => Promise<void>;

export interface SweepState {
  /** The question the windows answer: library, environment, period, warehouse, step and count. */
  key: string;
  step: Step;
  windows: SweptWindow[];
  running: boolean;
  /** The window running now and its stage. */
  at: { window: number; stage: string } | null;
  error: string | null;
}

/** APP-ROLLING-WINDOWS — the sweep's state, kept by the view so moving between sections keeps it. */
export function useSweep(key: string, start: SweepStart) {
  const [state, setState] = useState<SweepState | null>(null);
  const live = useRef(0);
  const run = useCallback((count: number, step: Step) => {
    const mine = ++live.current;
    const k = `${key}|${step}|${count}`;
    setState({ key: k, step, windows: [], running: true, at: null, error: null });
    const update = (f: (s: SweepState) => SweepState) => setState((s) => (live.current === mine && s ? f(s) : s));
    start(count, step, (frame) => {
      if (frame.stage === "planned" && frame.windows) {
        update((s) => ({ ...s, windows: frame.windows!.map((w) => ({ periodStart: w.periodStart, periodEnd: w.periodEnd })) }));
      } else if (frame.stage === "window" && frame.window !== undefined) {
        update((s) => ({ ...s, windows: s.windows.map((w, i) => i !== frame.window ? w : {
          ...w, error: frame.error,
          score: frame.score && !("error" in frame.score) ? frame.score as unknown as MeasureScoreDto : null,
          ...(frame.error ? {} : { address: { periodStart: w.periodStart, periodEnd: w.periodEnd, draft: frame.draft ?? "",
                                              resultSet: frame.resultSet } }),
        }) }));
      } else if (frame.stage === "error") {
        update((s) => ({ ...s, error: frame.error ?? "the sweep failed" }));
      } else if (frame.window !== undefined) {
        update((s) => ({ ...s, at: { window: frame.window!, stage: frame.stage } }));
      }
    }).catch((e: unknown) => update((s) => ({ ...s, error: e instanceof Error ? e.message : String(e) })))
      .finally(() => update((s) => ({ ...s, running: false, at: null })));
  }, [key, start]);
  const current = state && state.key.startsWith(`${key}|`) ? state : null;
  return { state: current, run };
}

const monthLabel = (iso: string) => {
  const [y, m] = iso.split("-");
  return `${["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][Number(m) - 1]} ${y}`;
};

export function Trends({ library, version, environment, warehouseId, scoring, periodStart, periodEnd, sweep, onSweep }: {
  library: string; version: string; environment: string; warehouseId?: string; scoring: string | null;
  periodStart?: string; periodEnd?: string;
  sweep: SweepState | null; onSweep: (count: number, step: Step) => void;
}) {
  const season = seasonal(periodStart, periodEnd);
  const [picked, setPicked] = useState<{ step: Step; count: number } | null>(null);
  const step: Step = picked?.step ?? sweep?.step ?? (season ? "year" : "month");
  const count = picked?.step === step ? picked.count : step === "year" ? 5 : 12;
  const yearly = step === "year";
  const done = (sweep?.windows ?? []).filter((w) => w.address);
  const rated = (sweep?.windows ?? []).filter((w) => w.score?.kind === "rate" && w.score.value !== undefined);
  return (
    <>
      <div className="mw-an-filters" role="group" aria-label="Trend options">
        <label>
          <span className="k">Step</span>
          <select value={step} disabled={sweep?.running}
            onChange={(e) => { const s = e.target.value as Step; setPicked({ step: s, count: s === "year" ? 5 : 12 }); }}>
            <option value="month">Rolling, a month apart</option>
            <option value="year">Same season, a year apart</option>
          </select>
        </label>
        <label>
          <span className="k">Windows</span>
          <select value={count} onChange={(e) => setPicked({ step, count: Number(e.target.value) })} disabled={sweep?.running}>
            {WINDOW_COUNTS[step].map((n) => <option key={n} value={n}>{n} windows</option>)}
          </select>
        </label>
        <button className="mw-an-act" onClick={() => onSweep(count, step)} disabled={sweep?.running}>
          {sweep?.windows.length ? "Compute again" : "Compute windows"}
        </button>
        <span className="note">
          {sweep?.running
            ? <><Spinner /> Window {Math.min((sweep.at?.window ?? done.length) + 1, sweep.windows.length || count)} of{" "}
                {sweep.windows.length || count}: {sweep.at?.stage ?? "starting"}. {fmt(done.length)} done.</>
            : `Each window is one run, as long as the period and ending ${yearly ? "a year" : "a month"} apart. Results already computed are reused.`}
        </span>
      </div>
      <div className="mw-an-grid">
        <Card wide id={cardAnchor("trends", "windows")} title={sweep?.step === "year" ? "Season over season" : "Rolling windows"}
          sub={sweep?.step === "year"
            ? <>Each point is the measure run over the same months of an earlier year. The last point is the period you
                have open.</>
            : <>Each point is the measure run over the window that ends that month. The last point is the period you
                have open.{season ? " This period is shorter than a year, so a rolling window mixes seasons. Step a year to compare the same season." : ""}</>}>
          {sweep?.error && <Failed error={sweep.error} />}
          {!sweep ? <p className="mw-an-none">Compute the windows to see the trend.</p>
            : rated.length === 0 ? (sweep.running ? <p className="mw-an-wait"><Spinner /> Running the windows…</p>
              : <p className="mw-an-none">No window has a rate.{scoring !== "proportion" ? " The measure's scoring states no rate." : ""}</p>)
            : <TrendChart windows={sweep.windows} />}
          {sweep && sweep.windows.some((w) => w.error) && (
            <ul className="mw-an-errs">
              {sweep.windows.filter((w) => w.error).map((w) => (
                <li key={w.periodEnd}>{monthLabel(w.periodEnd)}: {w.error}</li>))}
            </ul>
          )}
        </Card>
        <Movement library={library} version={version} environment={environment} warehouseId={warehouseId}
          scoring={scoring} windows={done} />
      </div>
    </>
  );
}

function TrendChart({ windows }: { windows: SweptWindow[] }) {
  const [box, width] = useWidth<HTMLElement>(760);
  const W = Math.max(width, 420), H = 220, L = 44, R = 16, T = 14, B = 34;
  const pts = windows.map((w, i) => ({ i, w, v: w.score?.kind === "rate" ? w.score.value ?? null : null }));
  const vals = pts.flatMap((p) => (p.v === null ? [] : [p.v]));
  const lo = Math.max(0, Math.floor((Math.min(...vals) - 0.05) * 20) / 20);
  const hi = Math.min(1, Math.ceil((Math.max(...vals) + 0.05) * 20) / 20);
  const x = (i: number) => L + (windows.length <= 1 ? 0 : (i / (windows.length - 1)) * (W - L - R));
  const y = (v: number) => T + (1 - (v - lo) / ((hi - lo) || 1)) * (H - T - B);
  const ticks = [lo, (lo + hi) / 2, hi];
  const line = pts.filter((p) => p.v !== null).map((p) => `${x(p.i)},${y(p.v!)}`).join(" ");
  return (
    <figure className="mw-an-trend" ref={box}>
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label="The measure's rate in each window">
        {ticks.map((t) => (
          <g key={t}>
            <line className="grid" x1={L} x2={W - R} y1={y(t)} y2={y(t)} />
            <text className="tick" x={L - 6} y={y(t) + 4} textAnchor="end">{pct(t, 0)}</text>
          </g>
        ))}
        <polyline className="line" points={line} />
        {pts.map((p) => (
          <g key={p.i}>
            {p.v !== null && (
              <circle className={"pt" + (p.i === windows.length - 1 ? " last" : "")} cx={x(p.i)} cy={y(p.v)} r={4.5}>
                <title>{`${p.w.periodStart} to ${p.w.periodEnd}: ${pct(p.v)}, ${fmt(p.w.score?.numerator ?? 0)} of ${fmt(p.w.score?.base ?? 0)}`}</title>
              </circle>
            )}
            {(p.i % Math.ceil(windows.length / 8) === 0 || p.i === windows.length - 1) && (
              <text className="tick" x={x(p.i)} y={H - 12} textAnchor="middle">{monthLabel(p.w.periodEnd)}</text>
            )}
          </g>
        ))}
      </svg>
      <table className="mw-an-sr">
        <caption>The rate in each window</caption>
        <thead><tr><th>Window</th><th>Rate</th><th>Numerator</th><th>Base</th></tr></thead>
        <tbody>{pts.map((p) => (
          <tr key={p.i}><td>{p.w.periodStart} to {p.w.periodEnd}</td><td>{p.v === null ? "—" : pct(p.v)}</td>
            <td>{fmt(p.w.score?.numerator ?? 0)}</td><td>{fmt(p.w.score?.base ?? 0)}</td></tr>))}</tbody>
      </table>
    </figure>
  );
}

const PLACES: Place[] = ["not-met", "numerator", "exception", "excluded", "initial-only", "absent"];
const PLACE_LABEL: Record<Place, string> = { ...LANDING_LABEL, absent: "Not in the Initial Population" };

function Movement({ library, version, environment, warehouseId, scoring, windows }: {
  library: string; version: string; environment: string; warehouseId?: string; scoring: string | null;
  windows: SweptWindow[];
}) {
  const [pick, setPick] = useState<{ a: number; b: number } | null>(null);
  const a = pick?.a ?? windows.length - 2, b = pick?.b ?? windows.length - 1;
  const wa = windows[a], wb = windows[b];
  const key = scoring === "proportion" && wa?.address && wb?.address && a < b
    ? JSON.stringify(["movement", library, version, environment, warehouseId, wa.address, wb.address]) : null;
  const got = useRead<MovementDto>(key, () => fetchMovement(library, version, environment, warehouseId, scoring!,
                                                            wa!.address!, wb!.address!));
  const change = useMemo(() => (got.data ? rateChange(got.data.transitions) : null), [got.data]);
  const picker = windows.length >= 2 && (
    <div className="mw-an-pick">
      {(["a", "b"] as const).map((side) => (
        <label key={side}>
          <span className="k">{side === "a" ? "From" : "To"}</span>
          <select value={side === "a" ? a : b} onChange={(e) => setPick({ a, b, [side]: Number(e.target.value) })}>
            {windows.map((w, i) => <option key={i} value={i}>Window ending {monthLabel(w.periodEnd)}</option>)}
          </select>
        </label>
      ))}
    </div>
  );
  const body = (scoring !== "proportion") ? <p className="mw-an-none">Who moved needs a proportion measure, whose cascade
      puts each patient at one place.</p>
    : windows.length < 2 ? <p className="mw-an-none">Compute at least two windows.</p>
    : a >= b ? <p className="mw-an-none">Pick an earlier window first.</p>
    : got.loading ? <p className="mw-an-wait"><Spinner /> Joining the two windows…</p>
    : got.error ? <Failed error={got.error} />
    : null;
  return (
    <>
      <Card wide id={cardAnchor("trends", "moved")} title="Why the rate moved"
        sub={<>The change in the Numerator, split by why: patients who left, patients still in the base who stopped or
          started meeting it, and patients who joined. Each part is a count of patients, joined on their id.</>}>
        {picker}
        {body ?? (change && wa?.score && wb?.score && <Waterfall change={change} before={wa.score} after={wb.score} />)}
      </Card>
      <Card wide id={cardAnchor("trends", "transitions")} title="Who moved"
        sub={<>Where each patient was in the earlier window, on the left, and in the later window, on the right. A band
          is the patients who made that move. The table under it states each count.</>}>
        {body ?? (got.data && wa && wb && (
          <>
            <Sankey data={got.data} from={`Window ending ${monthLabel(wa.periodEnd)}`}
              to={`Window ending ${monthLabel(wb.periodEnd)}`} />
            <Transitions data={got.data} />
          </>
        ))}
      </Card>
    </>
  );
}

function Waterfall({ change, before, after }: { change: ReturnType<typeof rateChange>; before: MeasureScoreDto;
                                               after: MeasureScoreDto }) {
  const n = change.numerator;
  const steps = [
    { label: "Numerator before", value: n.before, kind: "total" },
    { label: "Left the base while met", value: -n.left, kind: "down" },
    { label: "Still in the base, now not met", value: -n.nowFail, kind: "down" },
    { label: "Still in the base, now met", value: n.nowPass, kind: "up" },
    { label: "Joined the base, met", value: n.joined, kind: "up" },
    { label: "Numerator after", value: n.after, kind: "total" },
  ];
  let run = 0;
  const bars = steps.map((s) => {
    const from = s.kind === "total" ? 0 : run;
    const to = s.kind === "total" ? s.value : run + s.value;
    run = s.kind === "total" ? s.value : to;
    return { ...s, lo: Math.min(from, to), hi: Math.max(from, to) };
  });
  const max = Math.max(...bars.map((b) => b.hi), 1);
  const d = change.denominator;
  return (
    <div className="mw-an-water">
      {bars.map((b) => (
        <div key={b.label} className="wrow">
          <span className="nm">{b.label}</span>
          <span className="track">
            <span className={`fill ${b.kind}`} style={{ left: `${(b.lo / max) * 100}%`, width: `${Math.max(((b.hi - b.lo) / max) * 100, 0.4)}%` }}
              data-tip={`${b.label}: ${b.value > 0 && b.kind !== "total" ? "+" : ""}${fmt(b.value)} patients`} />
          </span>
          <span className="v tnum">{b.kind === "total" ? fmt(b.value) : `${b.value > 0 ? "+" : b.value < 0 ? "−" : ""}${fmt(Math.abs(b.value))}`}</span>
        </div>
      ))}
      <p className="note">
        Rate {before.value !== undefined ? pct(before.value) : "—"} to {after.value !== undefined ? pct(after.value) : "—"}.
        The base went from {fmt(d.before)} to {fmt(d.after)}: {fmt(d.left)} left, {fmt(d.joined)} joined,{" "}
        {fmt(d.nowOut)} moved out of it and {fmt(d.nowIn)} moved into it from another place.
      </p>
    </div>
  );
}

/** APP-RATE-MOVEMENT — who moved, as a Sankey: each place in the earlier window on the left and in the later window
 *  on the right, each stacked by its patients, and one band per move, as thick as the patients who made it. A band
 *  takes its earlier place's colour. Patients who stayed are drawn faint, so the moves stand out. */
function Sankey({ data, from, to }: { data: MovementDto; from: string; to: string }) {
  const [box, width] = useWidth<HTMLElement>(760);
  const [hover, setHover] = useState<string | null>(null);
  const flows = data.transitions.filter((t) => t.subjects > 0);
  const left = PLACES.map((p) => ({ p, n: flows.filter((t) => t.from === p).reduce((a, t) => a + t.subjects, 0) }))
    .filter((x) => x.n > 0);
  const right = PLACES.map((p) => ({ p, n: flows.filter((t) => t.to === p).reduce((a, t) => a + t.subjects, 0) }))
    .filter((x) => x.n > 0);
  const W = Math.max(width, 480), H = 300, GAP = 10, NODE = 12, T = 6, B = 26;
  const LABEL = Math.min(190, Math.max(130, W * 0.2));
  const xl = LABEL, xr = W - LABEL - NODE;
  const total = Math.max(left.reduce((a, x) => a + x.n, 0), right.reduce((a, x) => a + x.n, 0), 1);
  const gaps = Math.max(left.length, right.length) - 1;
  const scale = (H - T - B - GAP * gaps) / total;
  const stack = (nodes: { p: Place; n: number }[]) => {
    let y = T;
    return new Map(nodes.map((x) => { const at = { y, h: x.n * scale, n: x.n }; y += x.n * scale + GAP; return [x.p, at] as const; }));
  };
  const L = stack(left), R = stack(right);
  const offL = new Map([...L].map(([p, v]) => [p, v.y])), offR = new Map([...R].map(([p, v]) => [p, v.y]));
  // Bands leave each left node in the right nodes' order, and enter each right node in the left nodes' order, so
  // bands do not cross inside a node.
  const order = (p: Place) => PLACES.indexOf(p);
  const bands = [...flows].sort((a, b) => order(a.from) - order(b.from) || order(a.to) - order(b.to)).map((t) => {
    const th = t.subjects * scale;
    const y0 = offL.get(t.from)! + th / 2;
    offL.set(t.from, offL.get(t.from)! + th);
    return { t, th, y0, y1: 0 };
  });
  for (const b of [...bands].sort((a, c) => order(a.t.to) - order(c.t.to) || order(a.t.from) - order(c.t.from))) {
    b.y1 = offR.get(b.t.to)! + b.th / 2;
    offR.set(b.t.to, offR.get(b.t.to)! + b.th);
  }
  const mid = (xl + NODE + xr) / 2;
  const key = (t: { from: Place; to: Place }) => `${t.from}>${t.to}`;
  return (
    <figure className="mw-an-sankey" ref={box}>
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`Who moved from the ${from.toLowerCase()} to the ${to.toLowerCase()}`}>
        {bands.map(({ t, th, y0, y1 }) => (
          <path key={key(t)} className={`band ${t.from}` + (t.from === t.to ? " stay" : "")
              + (hover === null ? "" : hover === key(t) ? " on" : " off")}
            d={`M${xl + NODE},${y0}C${mid},${y0} ${mid},${y1} ${xr},${y1}`} strokeWidth={Math.max(th, 1.5)}
            onMouseEnter={() => setHover(key(t))} onMouseLeave={() => setHover(null)}>
            <title>{`${PLACE_LABEL[t.from]} to ${PLACE_LABEL[t.to]}: ${fmt(t.subjects)} patient${t.subjects === 1 ? "" : "s"}`}</title>
          </path>
        ))}
        {[...L].map(([p, v]) => (
          <g key={`l-${p}`}>
            <rect className={`node ${p}`} x={xl} y={v.y} width={NODE} height={Math.max(v.h, 1)} rx={2} />
            <text className="lbl" x={xl - 8} y={v.y + v.h / 2 + 4} textAnchor="end">
              {PLACE_LABEL[p]} <tspan className="num">{fmt(v.n)}</tspan></text>
          </g>
        ))}
        {[...R].map(([p, v]) => (
          <g key={`r-${p}`}>
            <rect className={`node ${p}`} x={xr} y={v.y} width={NODE} height={Math.max(v.h, 1)} rx={2} />
            <text className="lbl" x={xr + NODE + 8} y={v.y + v.h / 2 + 4}>
              {PLACE_LABEL[p]} <tspan className="num">{fmt(v.n)}</tspan></text>
          </g>
        ))}
        <text className="tick" x={xl} y={H - 6}>{from}</text>
        <text className="tick" x={xr + NODE} y={H - 6} textAnchor="end">{to}</text>
      </svg>
      <p className="note">Faint bands are patients who stayed where they were. Hover a band for its count.</p>
    </figure>
  );
}

function Transitions({ data }: { data: MovementDto }) {
  const cell = (f: Place, t: Place) => data.transitions.find((x) => x.from === f && x.to === t)?.subjects ?? 0;
  const rows = PLACES.filter((p) => PLACES.some((q) => cell(p, q) > 0));
  const cols = PLACES.filter((q) => PLACES.some((p) => cell(p, q) > 0));
  const max = Math.max(...data.transitions.filter((t) => t.from !== t.to).map((t) => t.subjects), 1);
  return (
    <table className="mw-an-matrix">
      <thead><tr><th>Earlier \ later</th>{cols.map((c) => <th key={c}>{PLACE_LABEL[c]}</th>)}</tr></thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r}>
            <th>{PLACE_LABEL[r]}</th>
            {cols.map((c) => {
              const v = cell(r, c);
              return (
                <td key={c} className={"tnum" + (r === c ? " same" : "")}
                  style={r === c || !v ? undefined : { ["--a" as string]: String(0.12 + 0.6 * (v / max)) }}
                  data-tip={`${PLACE_LABEL[r]} to ${PLACE_LABEL[c]}: ${fmt(v)} patients`}>{v ? fmt(v) : ""}</td>
              );
            })}
          </tr>
        ))}
      </tbody>
    </table>
  );
}
