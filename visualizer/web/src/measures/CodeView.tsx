// APP-LOGIC-VIEW — the Code view: the whole measure as CQL, on the Specification's surface.
//
// ONE SCROLL. The middle pane scrolls, as it does for the Specification, and nothing inside it does vertically:
// every library card is its full height. A long line scrolls sideways inside its card, because the code does
// not soft-wrap (a wrapped tag comment reads as broken prose).
//
// THE INCLUDE CLOSURE, IN ORDER. The open library first, then each include in the order the translator resolved
// them, which is the nav's order, each as its own card after an "Included libraries" break. A card's header stays
// pinned while its code is on screen. A long include (over `FOLD_LINES` lines, such as FHIRHelpers) starts folded
// to its header and a button; a folded card is short, never a scroll box, and opens to its full height.
//
// THE NAV STAYS HERE. A define picked in the nav scrolls to its `define` line and marks the statement, in whichever
// library declares it, unfolding that library. A heading the nav offers (Overview, Terminology) lands on the open
// library's header, where those tags live.
//
// APP-READ-ONLY — the code is text, with no editor.

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { TranslatedInclude } from "../wire.ts";
import { CqlCode } from "../authoring/cqlHighlight.tsx";

/** An include longer than this starts folded. */
export const FOLD_LINES = 300;

/** One library as the Code view shows it. */
export interface CodeLibrary {
  name: string;
  version: string;
  source: string;
  /** The open library, or an include. */
  root: boolean;
  /** What the root calls it (`include X called Common`), for an include. */
  alias?: string;
  /** Where the root was read, for the root. */
  location?: string;
  /** The compile state, as words: "Compiles", "2 problems", "Compiling…". */
  status?: string;
  diagnostics?: string[];
}

/** A jump the nav asks for: a define by name, or the open library's header. `n` moves on every ask, so asking
 *  twice for the same define scrolls twice. */
export interface CodeJump { target: string | null; n: number }

/** `include Name version 'v' called Alias` — each include's alias, by library name. */
export function includeAliases(source: string): Map<string, string> {
  const out = new Map<string, string>();
  const re = /^\s*include\s+(?:"([^"]+)"|([A-Za-z_][\w.]*))(?:\s+version\s+'[^']*')?(?:\s+called\s+(?:"([^"]+)"|([A-Za-z_]\w*)))?/gm;
  for (const m of source.matchAll(re)) {
    const name = m[1] ?? m[2];
    const alias = m[3] ?? m[4];
    if (name) out.set(name, alias ?? name);
  }
  return out;
}

/** Every `define` statement of a source: its name and its 1-based inclusive line range. A statement runs from its
 *  `define` line to the last non-blank line before the next top-level statement or comment. */
export function defineSpans(source: string): { name: string; start: number; end: number }[] {
  const lines = source.split("\n");
  const head = /^define\s+(?:(?:public|private)\s+)?(?:fluent\s+)?(?:function\s+)?(?:"([^"]+)"|([A-Za-z_]\w*))/;
  const top = /^(define\b|\/\*|\/\/|library\b|using\b|include\b|valueset\b|codesystem\b|code\b|concept\b|parameter\b|context\b)/;
  const spans: { name: string; start: number; end: number }[] = [];
  for (let i = 0; i < lines.length; i++) {
    const m = head.exec(lines[i]!);
    if (!m) continue;
    let end = i;
    for (let j = i + 1; j < lines.length && !top.test(lines[j]!); j++) if (lines[j]!.trim()) end = j;
    spans.push({ name: (m[1] ?? m[2])!, start: i + 1, end: end + 1 });
  }
  return spans;
}

const libId = (name: string) => `mw-code-${name.replace(/[^\w-]/g, "_")}`;
const lineId = (name: string, line: number) => `${libId(name)}-L${line}`;

export function CodeView({ libraries, selected, jump }: {
  /** The open library first, then its includes. */
  libraries: CodeLibrary[];
  /** The define selected now, by name, which the view marks. */
  selected: string | null;
  jump: CodeJump;
}) {
  const spans = useMemo(() => new Map(libraries.map((l) => [l.name, defineSpans(l.source)] as const)), [libraries]);
  // Where a define is declared: the open library first, then the includes in order.
  const locate = useCallback((name: string | null) => {
    if (!name) return null;
    for (const l of libraries) {
      const s = spans.get(l.name)?.find((d) => d.name === name);
      if (s) return { library: l.name, ...s };
    }
    return null;
  }, [libraries, spans]);
  const where = useMemo(() => locate(selected), [locate, selected]);

  const [unfolded, setUnfolded] = useState<Set<string>>(() => new Set());
  const folded = (l: CodeLibrary) => !l.root && l.source.split("\n").length > FOLD_LINES && !unfolded.has(l.name);
  const unfold = (name: string) => setUnfolded((s) => (s.has(name) ? s : new Set(s).add(name)));

  // Each new jump scrolls once, and so does the first render, so switching from the Specification lands on the
  // define selected there. A define's library unfolds first; the scroll waits two frames for it to render.
  const lastJump = useRef<number | null>(null);
  useEffect(() => {
    if (lastJump.current === jump.n) return;
    lastJump.current = jump.n;
    let frame = 0;
    const scroll = (id: string, block: ScrollLogicalPosition) => {
      frame = requestAnimationFrame(() => { frame = requestAnimationFrame(() =>
        document.getElementById(id)?.scrollIntoView?.({ block, behavior: "smooth" })); });
    };
    if (jump.target === null) {
      if (libraries[0]) scroll(libId(libraries[0].name), "start");
    } else {
      const w = locate(jump.target);
      if (w) { unfold(w.library); scroll(lineId(w.library, w.start), "center"); }
    }
    return () => cancelAnimationFrame(frame);
  }, [jump, locate, libraries]);

  const root = libraries[0];
  const includes = libraries.slice(1);
  if (!root) return null;
  const card = (l: CodeLibrary) => {
    const lineCount = l.source.split("\n").length;
    const mark = where && where.library === l.name ? `${where.start}-${where.end}` : null;
    return (
      <section key={l.name} id={libId(l.name)} className="mw-code-lib" aria-label={`${l.name} ${l.version}`}>
        <header className="mw-code-head">
          <span className="n">{l.name}</span>
          <span className="m">v{l.version} · {lineCount} lines</span>
          <span className="tg">{l.root ? "this measure" : `included as ${l.alias ?? l.name}`}</span>
          {l.location && <span className="at" title={l.location}>{l.location.replace(/^(store|folder):/, "")}</span>}
          {l.status && <span className="st">{l.status}</span>}
        </header>
        {folded(l) ? (
          <div className="mw-code-fold">
            <span>Folded: {lineCount} lines.</span>
            <button onClick={() => unfold(l.name)}>Show {lineCount} lines</button>
          </div>
        ) : (
          <div className="mw-code-body">
            <div className="mw-code-gutter" aria-hidden="true">
              {Array.from({ length: lineCount }, (_, i) => (
                <span key={i} id={lineId(l.name, i + 1)}
                  className={mark && i + 1 >= where!.start && i + 1 <= where!.end ? "on" : undefined}>{i + 1}</span>
              ))}
            </div>
            {/* The selected statement as one band behind its lines, not a box around each token: a define is a block
                of code, and boxing forty tokens reads as forty findings. */}
            {mark && where && (
              <div className="mw-code-band" aria-hidden="true"
                style={{ top: `calc(12px + ${where.start - 1} * 1.6em)`, height: `calc(${where.end - where.start + 1} * 1.6em)` }} />
            )}
            <CqlCode className="mw-code-src" source={l.source} />
          </div>
        )}
        {l.diagnostics && l.diagnostics.length > 0 && (
          <ul className="mw-cql-diags" aria-label="Problems">
            {l.diagnostics.map((d, i) => <li key={i}>{d}</li>)}
          </ul>
        )}
      </section>
    );
  };
  return (
    <div className="mw-code">
      {card(root)}
      {includes.length > 0 && <h2 className="mw-code-break">Included libraries · {includes.length}</h2>}
      {includes.map(card)}
    </div>
  );
}

/** The Code view's libraries: the open one, then each include the translator resolved, with its alias. */
export function codeLibraries(root: Omit<CodeLibrary, "root">, includes: TranslatedInclude[]): CodeLibrary[] {
  const aliases = includeAliases(root.source);
  return [
    { ...root, root: true },
    ...includes.map((i) => ({
      name: i.name, version: i.version, source: i.source, root: false, alias: aliases.get(i.name),
      diagnostics: i.ok ? undefined : i.diagnostics,
    })),
  ];
}
