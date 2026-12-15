// APP-DATA-FITNESS — can this environment's data carry this measure: records of each type it reads by month, how
// full each element it reads is, and whether the data's history reaches as far back as its logic looks.
//
// Every question is read from the ELM (`analyticsReads.ts`); every figure is the server's (`insights/fitness.py`).
// It reads the environment's data, not a run's results, so it needs no run.

import { useMemo, useState } from "react";
import { fetchFitness } from "../library-client.ts";
import type { FitnessDto, TypeFitnessDto } from "./analytics.ts";
import { Card, Failed, fmt, pct, useRead } from "./analyticsKit.tsx";
import { cardAnchor } from "./AnalyticsNav.tsx";
import type { TypeReadDto } from "./analyticsReads.ts";
import { PageWait } from "./Wait.tsx";

const SPANS = [12, 24, 36] as const;

export function DataFitness({ environment, warehouseId, reads, periodEnd, reaches }: {
  environment: string; warehouseId?: string; reads: TypeReadDto[]; periodEnd?: string; reaches: string | null;
}) {
  const [months, setMonths] = useState<number>(24);
  const key = reads.length && periodEnd ? JSON.stringify(["fitness", environment, warehouseId, reads, periodEnd, months, reaches]) : null;
  const got = useRead<FitnessDto>(key, () => fetchFitness(environment, warehouseId, reads, periodEnd!, months, reaches));
  return (
    <>
      <div className="mw-an-filters" role="group" aria-label="Fitness options">
        <label>
          <span className="k">Months</span>
          <select value={months} onChange={(e) => setMonths(Number(e.target.value))}>
            {SPANS.map((n) => <option key={n} value={n}>{n} months to the period's end</option>)}
          </select>
        </label>
        <span className="note">Records of the environment, read as you. Only the types and elements this measure reads.</span>
      </div>
      {reads.length === 0 ? <div className="mw-empty">This measure retrieves no records.</div>
        : got.loading ? <PageWait>Reading the environment's data…</PageWait>
        : got.error ? <Failed error={got.error} />
        : got.data ? <Fitness data={got.data} reads={reads} /> : <p className="mw-an-none">No figures for this environment.</p>}
    </>
  );
}

function Fitness({ data, reads }: { data: FitnessDto; reads: TypeReadDto[] }) {
  const dated = data.types.filter((t) => t.months.length > 0);
  const months = dated[0]?.months.map((m) => m.month) ?? [];
  return (
    <div className="mw-an-grid">
      <Card wide id={cardAnchor("fitness", "months")} title="Records by month"
        sub={<>Records of each type by the month of the date the measure reads on it. The shade is each month against
          that type's own median month, so a thin month stands out in a small type as in a large one.</>}>
        {dated.length === 0 ? <p className="mw-an-none">The measure reads no date on any type.</p> : (
          <div className="mw-an-heat" style={{ gridTemplateColumns: `minmax(140px, 200px) repeat(${months.length}, 1fr)` }}>
            <span />
            {months.map((m, i) => <span key={m} className="mh">{i % 3 === 0 ? m.slice(2) : ""}</span>)}
            {dated.map((t) => <HeatRow key={t.type} t={t} />)}
          </div>
        )}
        {data.types.filter((t) => t.error || t.months.length === 0).map((t) => (
          <p key={t.type} className="note">{t.type}: {t.error ?? "the measure reads no date on this type."}</p>
        ))}
      </Card>
      <Card wide id={cardAnchor("fitness", "fill")} title="How full each element is"
        sub={<>The share of each type's records that hold a value at each element the measure reads. An empty element
          makes a criterion that tests it false, not unknown.</>}>
        <div className="mw-an-fill">
          {data.types.filter((t) => !t.error).map((t) => (
            <div key={t.type} className="ftype">
              <h4>{t.type} <span className="sub tnum">{fmt(t.records)} records{t.earliest ? `, ${t.earliest} to ${t.latest}` : ""}</span></h4>
              {t.elements.map((e) => {
                const share = t.records ? e.filled / t.records : 0;
                return (
                  <div key={e.path} className="frow">
                    <span className="nm mono">{e.path}</span>
                    <span className="track"><span className={"fill" + (share < 0.5 ? " low" : "")} style={{ width: `${share * 100}%` }}
                      data-tip={`${t.type}.${e.path}: ${fmt(e.filled)} of ${fmt(t.records)} records`} /></span>
                    <span className="v tnum">{e.absent ? "No column" : pct(share, 0)}</span>
                  </div>
                );
              })}
              {t.undated > 0 && <p className="note">{fmt(t.undated)} record{t.undated === 1 ? "" : "s"} hold no date at {t.datedBy.join(" or ")}.</p>}
            </div>
          ))}
        </div>
      </Card>
      <Card wide id={cardAnchor("fitness", "history")} title="History the logic needs"
        sub="How far back the logic looks, from its own CQL, and how many patients have a record that far back.">
        <History data={data} reads={reads} />
      </Card>
    </div>
  );
}

function HeatRow({ t }: { t: TypeFitnessDto }) {
  const sorted = useMemo(() => t.months.map((m) => m.records).sort((a, b) => a - b), [t.months]);
  const median = sorted[Math.floor(sorted.length / 2)] || 1;
  return (
    <>
      <span className="nm">{t.type}</span>
      {t.months.map((m) => {
        const r = m.records / median;
        return (
          <span key={m.month} className={"cell" + (m.records === 0 ? " zero" : r < 0.5 ? " thin" : "")}
            style={{ ["--a" as string]: String(Math.min(1, 0.15 + 0.6 * Math.min(r, 1.4) / 1.4)) }}
            data-tip={`${t.type}, ${m.month}: ${fmt(m.records)} records, ${pct(r, 0)} of the median month`} />
        );
      })}
    </>
  );
}

function History({ data, reads }: { data: FitnessDto; reads: TypeReadDto[] }) {
  const h = data.history;
  if (!h) {
    return <p className="mw-an-none">{reads.some((r) => r.dates.length) ? "No criterion looks back before the period."
      : "The measure reads no date, so its history is not checked."}</p>;
  }
  const share = h.patients ? h.covered / h.patients : 0;
  return (
    <div className="mw-an-history">
      <p className="lead"><b className="tnum">{pct(share)}</b> of {fmt(h.patients)} patients have a record on or before{" "}
        <b>{h.reaches}</b>, the earliest date the logic reads.</p>
      <div className="track"><span className="fill" style={{ width: `${share * 100}%` }}
        data-tip={`${fmt(h.covered)} of ${fmt(h.patients)} patients`} /></div>
      <p className="note">A patient whose first record is later cannot meet a criterion that needs the earlier years from
        this data. Patients are counted by the data tables' patient_id, over the types the measure reads dates on.</p>
    </div>
  );
}
