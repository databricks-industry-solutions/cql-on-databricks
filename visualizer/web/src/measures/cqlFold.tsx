// SPEC-CQL-FOLD-ALL — expand or collapse every CQL block of the Specification at once, remembered per user.
//
// Two states a reader sets, `expanded` and `collapsed`, and none until they set one: then each block follows
// `SPEC-CQL-VIEW` (closed under prose, open where a section has none). The state lives in a browser cookie, so it is
// the reader's own and outlives a reload. A block the reader toggles by hand still toggles. Pressing the bar's button
// again sets every block anew.

import { createContext, useCallback, useContext, useState } from "react";
import { ChevronsDownUp, ChevronsUpDown } from "@cql-databricks/ui-kit/icons.tsx";

export type CqlFold = "expanded" | "collapsed";

export const CQL_FOLD_COOKIE = "cql_databricks_cql_blocks";
const ONE_YEAR = 60 * 60 * 24 * 365;

/** The fold the reader set, from the cookie, or null. */
export function readCqlFold(cookie: string = typeof document === "undefined" ? "" : document.cookie): CqlFold | null {
  for (const part of cookie.split(";")) {
    const [k, v] = part.trim().split("=");
    if (k === CQL_FOLD_COOKIE && (v === "expanded" || v === "collapsed")) return v;
  }
  return null;
}

export function writeCqlFold(fold: CqlFold) {
  const secure = typeof location !== "undefined" && location.protocol === "https:" ? "; Secure" : "";
  document.cookie = `${CQL_FOLD_COOKIE}=${fold}; Max-Age=${ONE_YEAR}; Path=/; SameSite=Lax${secure}`;
}

/** What a block reads: the fold, and a count that moves on every press, so a block's own toggle resets then. */
export interface CqlFoldState { fold: CqlFold | null; epoch: number }

export const CqlFoldContext = createContext<CqlFoldState>({ fold: null, epoch: 0 });
export const useCqlFold = () => useContext(CqlFoldContext);

/** Whether a block is open: a citation opens it, then the reader's own click, then the fold, then `SPEC-CQL-VIEW`. */
export function cqlBlockOpen({ cited, toggled, fold, hasProse }: {
  cited: boolean; toggled: boolean | null; fold: CqlFold | null; hasProse: boolean;
}): boolean {
  if (cited) return true;
  if (toggled !== null) return toggled;
  if (fold) return fold === "expanded";
  return !hasProse;
}

/** The workspace's fold state and the press that flips it. */
export function useCqlFoldState() {
  const [state, setState] = useState<CqlFoldState>(() => ({ fold: readCqlFold(), epoch: 0 }));
  const toggle = useCallback(() => setState((s) => {
    const fold: CqlFold = s.fold === "expanded" ? "collapsed" : "expanded";
    writeCqlFold(fold);
    return { fold, epoch: s.epoch + 1 };
  }), []);
  return { state, toggle };
}

/** SPEC-CQL-FOLD-ALL — the button in the bar's view options. Pressed while every block is expanded; its label says what
 *  a press does. In the Code view it stays in its place, disabled, so the bar does not move (`APP-STABLE-LAYOUT`). */
export function CqlFoldButton({ fold, onToggle, disabled = false }: {
  fold: CqlFold | null; onToggle: () => void; disabled?: boolean;
}) {
  const expanded = fold === "expanded";
  const label = expanded ? "Collapse all CQL" : "Expand all CQL";
  return (
    <button className="mw-icon-btn" aria-pressed={expanded} aria-label={label}
      title={disabled ? `${label}: in the Specification view` : label} disabled={disabled} onClick={onToggle}>
      {expanded ? <ChevronsDownUp size={16} aria-hidden="true" /> : <ChevronsUpDown size={16} aria-hidden="true" />}
    </button>
  );
}
