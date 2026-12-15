// APP-ANALYTICS — the pieces every Analytics section shares: one async read, a card, a failure line, number formats
// and a define's name, which opens the define's lens (`SPEC-REF-LENS`).

import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { DefineLink } from "./MeasureNarrative.tsx";
import { isDefineSelected, type Selection } from "./model.ts";
import type { SpecEntry } from "./specModel.ts";
import type { InspectorContext } from "./Workbench.tsx";

export const fmt = (n: number) => n.toLocaleString("en-US");
export const pct = (v: number, digits = 1) => `${(v * 100).toFixed(digits)}%`;

/** One async read, keyed by its question, with its state. A 409 (`null`) is an answer: there is nothing to show. */
export function useRead<T>(key: string | null, read: () => Promise<T | null>): { data: T | null; error: string | null;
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

/** A card of one section. `id` is the nav's anchor for it (`analyticsNav.ts`). */
export function Card({ id, title, sub, children, wide, cardRef }: {
  id?: string; title: string; sub?: ReactNode; children: ReactNode; wide?: boolean; cardRef?: React.Ref<HTMLElement>;
}) {
  return (
    <section id={id} ref={cardRef} className={"mw-an-card" + (wide ? " wide" : "")}>
      <h3>{title}</h3>
      {sub && <p className="sub">{sub}</p>}
      {children}
    </section>
  );
}

export function Failed({ error }: { error: string }) {
  return <p className="mw-an-err" role="alert">{error}</p>;
}

/** SPEC-REF-LENS — what a define's name in Analytics needs to open its lens: the inspector's context, whose verbs
 *  go to the define in the Specification (Open) or scope the inspector to it (Pin). */
export interface AnalyticsLens {
  ctx: InspectorContext;
  selected: Selection | null;
  onSelect: (sel: Selection) => void;
  entry: (library: string, name: string) => SpecEntry | null;
}

export const AnalyticsLensContext = createContext<AnalyticsLens | null>(null);

/** A define named in Analytics. Pressed, it opens the define's lens, the one the Specification opens: what the
 *  define is and what it produced, with Open to read it in the Specification. A name the model does not hold stays
 *  plain text. */
export function DefineName({ library, name, children }: { library: string; name: string; children?: ReactNode }) {
  const lens = useContext(AnalyticsLensContext);
  const entry = lens?.entry(library, name) ?? null;
  if (!lens || !entry) return <span className="mw-an-def plain">{children ?? name}</span>;
  return (
    <DefineLink entry={entry} ctx={lens.ctx} selected={isDefineSelected(lens.selected, name)}
      onSelect={lens.onSelect} className="mw-an-def">
      {children ?? name}
    </DefineLink>
  );
}

/** The width a chart has to draw in, measured, so its text is drawn at its own size rather than scaled with the
 *  card. Until the first measurement it is `fallback`. */
export function useWidth<T extends HTMLElement>(fallback: number): [React.RefObject<T | null>, number] {
  const ref = useRef<T | null>(null);
  const [width, setWidth] = useState(fallback);
  useEffect(() => {
    const el = ref.current;
    if (!el || typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(([e]) => { if (e && e.contentRect.width > 0) setWidth(Math.round(e.contentRect.width)); });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  return [ref, width];
}
