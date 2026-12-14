// APP-HOME — the Open page, `/explorer/open`: every measure and library of a source as a page, to choose what to read.
//
// The bar's Open button goes here, and so does the quick switcher's "Browse all" (`APP-OPEN-PALETTE`). It is also the
// screen of a location that holds no library, so no state is a dead end. The source, the grouping and Recent are the
// quick switcher's own (`openSource.tsx`): the page and the switcher cannot list one source two ways.
//
// Measures are cards: the title, two lines of description, the CQL name and version, the model, and older versions
// as their own buttons. Libraries are a compact list under them. The open library is marked. Changing the source
// browses and opens nothing (`DOC-OPEN-SAVE`).
//
// APP-READ-ONLY — it opens, and never creates, copies or saves.

import { useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import type { Definition, MeasureFacts } from "../catalog.ts";
import { Markdown } from "../markdown.tsx";
import { ArrowDown, ArrowUp, ChevronDown, Clock, CornerUpLeft, Database, FileText, Folder, Library, Search, X } from "@cql-databricks/ui-kit/icons.tsx";
import {
  FolderCrumbs, locationLabel, loadRecent, marked, readsLabel, sameCopy, shortcutLabel, SourceMenu,
  useLibraryGroups, useLocations, useSourceListing, type Kind, type LibraryGroup,
} from "./openSource.tsx";
import { Spinner } from "./Wait.tsx";

/** APP-HOME — the passage of `text` around the first match of `needle`, so a hit deep in a description is on the card.
 *  Null when `needle` is not in `text`. */
export function matchSnippet(text: string, needle: string, radius = 60): string | null {
  const i = needle ? text.toLowerCase().indexOf(needle) : -1;
  if (i < 0) return null;
  const from = Math.max(0, text.lastIndexOf(" ", Math.max(0, i - radius)) + 1);
  const to = Math.min(text.length, (text.indexOf(" ", i + needle.length + radius) + 1 || text.length + 1) - 1);
  return `${from > 0 ? "…" : ""}${text.slice(from, to).trim()}${to < text.length ? "…" : ""}`;
}

export function OpenPage({ at, environment, definitions, openId, onOpen, onClose }: {
  /** The location the workspace lists now; the page starts there. */
  at: string | null;
  /** The picked environment, which names its knowledge. */
  environment: string | null;
  /** The libraries at `at`, already read by the workspace. */
  definitions: Definition[];
  /** The library open now, at `at`, or none. */
  openId: string | null;
  /** Open `id` at `location`. */
  onOpen: (location: string | null, id: string) => void;
  /** Leave the page for the open measure: the close button and Esc. Absent when no measure is open. */
  onClose?: () => void;
}) {
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<Kind>("all");
  const [source, setSource] = useState<string | null>(at);
  const [menu, setMenu] = useState(false);
  const menuOpen = useRef(false);
  menuOpen.current = menu;
  const locations = useLocations(menu);
  const searchRef = useRef<HTMLInputElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const recent = useMemo(() => loadRecent(), []);

  useEffect(() => { searchRef.current?.focus(); }, []);
  // Esc leaves the page for the open measure, as it closes the welcome page; an open source menu closes first.
  useEffect(() => {
    if (!onClose) return;
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape" && !menuOpen.current) onClose(); };
    document.addEventListener("keydown", esc);
    return () => document.removeEventListener("keydown", esc);
  }, [onClose]);
  useEffect(() => {
    if (!menu) return;
    const away = (e: MouseEvent) => { if (!menuRef.current?.contains(e.target as Node)) setMenu(false); };
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape") { e.stopImmediatePropagation(); setMenu(false); } };
    document.addEventListener("mousedown", away);
    document.addEventListener("keydown", esc);
    return () => { document.removeEventListener("mousedown", away); document.removeEventListener("keydown", esc); };
  }, [menu]);

  const { listing, folderPath, sourceAt } = useSourceListing(source, at, definitions);
  const needle = query.trim().toLowerCase();
  const { groups, counts } = useLibraryGroups(listing, needle);
  const measures = groups.filter((g) => g.head.cat === "measure");
  const libraries = groups.filter((g) => g.head.cat === "lib");
  const showMeasures = kind !== "lib" && measures.length > 0;
  const showLibraries = kind !== "measure" && libraries.length > 0;

  const folder = listing.state === "ready" ? listing.folder : undefined;
  const parent = folder ? folder.path.replace(/\/[^/]+\/?$/, "") : null;
  const subfolders = folder ? folder.folders.filter((f) => !needle || f.name.toLowerCase().includes(needle)) : [];
  const isOpen = (d: Definition) => openId !== null && sameCopy({ id: d.id, at: sourceAt }, { id: openId, at });

  const choose = (where: string | null) => { setSource(where); setMenu(false); searchRef.current?.focus(); };
  const openDef = (d: Definition) => onOpen(sourceAt, d.id);
  const first = (kind !== "lib" ? measures[0] : undefined) ?? (kind !== "measure" ? libraries[0] : undefined);
  const nothing = listing.state === "ready" && !showMeasures && !showLibraries && subfolders.length === 0;

  return (
    <div className="mw-openpage">
      {onClose && (
        <button className="mw-openpage-close" onClick={onClose} aria-label="Close" title="Close (Esc)">
          <X size={18} aria-hidden="true" />
        </button>
      )}
      <div className="mw-openpage-grid">
      {/* Recent in the page's left space: the libraries this reader opened, each at its own location, with the open
          one marked. It is navigation, so neither the query nor the kind filter narrows it. */}
      <aside className="mw-openpage-rail" aria-label="Recent">
        <h2 className="mw-pop-lbl">Recent</h2>
        {recent.length === 0 && <p className="mw-openpage-note">Libraries you open show here.</p>}
        {recent.map((e) => {
          const open = openId !== null && sameCopy(e, { id: openId, at });
          return (
            <button key={`${e.at ?? ""}:${e.id}`} className={"mw-rail-row" + (open ? " active" : "")}
              aria-current={open || undefined} onClick={() => (open && onClose ? onClose() : onOpen(e.at, e.id))}
              title={`${e.title} · ${locationLabel(e.at, environment)}`}>
              {e.cat === "lib" ? <Library size={14} aria-hidden="true" /> : <FileText size={14} aria-hidden="true" />}
              <span className="tx"><span className="nm">{e.title}</span>
                <span className="at">{open ? "open" : locationLabel(e.at, environment)}</span></span>
            </button>
          );
        })}
      </aside>
      <div className="mw-openpage-inner">
        <header className="mw-openpage-head">
          <h1>Open a measure</h1>
          <div className="mw-openpage-src" ref={menuRef}>
            <button className="mw-palette-source" aria-haspopup="listbox" aria-expanded={menu}
              title={source ?? `Every library in ${environment ?? "the environment"}'s knowledge`}
              onClick={() => setMenu((v) => !v)}>
              {folderPath !== null ? <Folder size={13} aria-hidden="true" /> : <Database size={13} aria-hidden="true" />}
              <span className="v">{locationLabel(source, environment)}</span>
              <ChevronDown size={12} aria-hidden="true" />
            </button>
            {menu && <SourceMenu className="mw-openpage-sources" locations={locations} source={source}
              environment={environment} onChoose={choose} />}
          </div>
          <label className="mw-openpage-search">
            <Search size={15} aria-hidden="true" />
            <input ref={searchRef} value={query} onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => { if (e.key === "Enter" && first) { e.preventDefault(); openDef(first.head); } }}
              placeholder="Search measures and libraries" aria-label="Search measures and libraries" />
            <kbd title="Quick open from any screen">{shortcutLabel()}</kbd>
          </label>
        </header>

        {folder && <FolderCrumbs className="mw-openpage-crumbs" path={folder.path} onBrowse={(p) => choose(`folder:${p}`)} />}

        <div className="mw-palette-chips mw-openpage-chips" role="group" aria-label="Kind">
          {([["all", "All", null], ["measure", "Measures", counts.measure], ["lib", "Libraries", counts.lib]] as const).map(([id, label, n]) => (
            <button key={id} className={"mw-palette-chip" + (kind === id ? " on" : "")} aria-pressed={kind === id}
              onClick={() => setKind(id)}>
              {label}{n !== null && <span className="n">{n}</span>}
            </button>
          ))}
        </div>

        {folder && (subfolders.length > 0 || (!needle && parent?.startsWith("/Workspace") && parent !== folder.path)) && (
          <Section label="Folders">
            <div className="mw-openpage-folders">
              {!needle && parent?.startsWith("/Workspace") && parent !== folder.path && (
                <button className="mw-folder-chip" onClick={() => choose(`folder:${parent}`)}>
                  <CornerUpLeft size={13} aria-hidden="true" /><span>Up</span>
                </button>
              )}
              {subfolders.map((f) => (
                <button key={f.path} className="mw-folder-chip" onClick={() => { setQuery(""); choose(`folder:${f.path}`); }}>
                  <Folder size={13} aria-hidden="true" /><span>{marked(f.name, needle)}</span>
                </button>
              ))}
            </div>
          </Section>
        )}

        {showMeasures && (
          <Section label={`Measures · ${measures.length}`}>
            <div className="mw-cards">
              {measures.map((g) => <MeasureCard key={g.group} g={g} needle={needle} isOpen={isOpen} onOpen={openDef} />)}
            </div>
          </Section>
        )}

        {showLibraries && (
          <Section label={`Libraries · ${libraries.length}`}>
            <div className="mw-libgrid">
              {libraries.map(({ group, head, older }) => (
                <button key={group} className={"mw-lib-chip" + (isOpen(head) ? " active" : "")}
                  aria-current={isOpen(head) || undefined} onClick={() => openDef(head)}
                  title={head.desc || head.name}>
                  <Library size={13} aria-hidden="true" />
                  <span className="nm">{marked(head.title ?? head.name, needle)}</span>
                  <span className="v">v{head.version}{older.length ? ` +${older.length}` : ""}</span>
                </button>
              ))}
            </div>
          </Section>
        )}

        {listing.state === "loading" && <p className="mw-openpage-note"><Spinner /> Reading {readsLabel(source, environment)}…</p>}
        {listing.state === "error" && <p className="mw-openpage-note err" role="alert">{listing.error}</p>}
        {nothing && (
          <p className="mw-openpage-note">{needle ? "Nothing matches." : folderPath !== null
            ? "This folder holds no CQL and no subfolders." : "This location holds no libraries."}</p>
        )}

        <footer className="mw-openpage-foot">Reads {readsLabel(source, environment)}, as you. Nothing here is written.</footer>
      </div>
      </div>
    </div>
  );
}

function Section({ label, children }: { label: string; children: ReactNode }) {
  return (
    <section className="mw-openpage-section" aria-label={label}>
      <h2 className="mw-pop-lbl">{label}</h2>
      {children}
    </section>
  );
}

/** One measure: the newest version as the card, older versions as their own buttons on it, and More info, which
 *  opens the card across the row with the whole description and the library's details. A query that matches only
 *  the description shows the passage around the match, so the reason for the hit is on the card. */
const SCORING_LABEL: Record<NonNullable<MeasureFacts["scoring"]>, string> = {
  "proportion": "Proportion", "ratio": "Ratio", "continuous-variable": "Continuous variable", "cohort": "Cohort",
};

/** "Per patient", "Per encounter": what one result is about. A boolean basis is one result per subject. */
function basisLabel(f: MeasureFacts): string | null {
  const per = f.basis === "boolean" ? f.subject : f.basis;
  return per ? `Per ${per.toLowerCase()}` : null;
}

/** APP-HOME, BIND-DISCOVER-MEASURE-FACTS — the card's chips: scoring, direction, basis, data model. A fact the Measure
 *  does not declare has no chip. */
function CardChips({ d }: { d: Definition }) {
  const f = d.facts;
  const basis = f && basisLabel(f);
  if (!f?.scoring && !f?.improvement && !basis && !d.model) return null;
  return (
    <span className="chips">
      {f?.scoring && <span className="chip">{SCORING_LABEL[f.scoring]}</span>}
      {f?.improvement && (
        <span className="chip out">
          {f.improvement === "increase" ? <ArrowUp size={11} aria-hidden="true" /> : <ArrowDown size={11} aria-hidden="true" />}
          {f.improvement === "increase" ? "Higher is better" : "Lower is better"}
        </span>
      )}
      {basis && <span className="chip out">{basis}</span>}
      {d.model && <span className="chip out mono">{d.model}</span>}
    </span>
  );
}

/** APP-HOME — the measure's size in the card's foot: libraries, definitions, and strata when it has any. */
function CardSize({ f }: { f: MeasureFacts }) {
  const n = (count: number, one: string, many: string) => <><b>{count}</b> {count === 1 ? one : many}</>;
  return (
    <span className="size">
      {n(f.libraries, "library", "libraries")} · {n(f.definitions, "definition", "definitions")}
      {f.strata > 0 && <> · {n(f.strata, "stratum", "strata")}</>}
    </span>
  );
}

function MeasureCard({ g, needle, isOpen, onOpen }: {
  g: LibraryGroup; needle: string; isOpen: (d: Definition) => boolean; onOpen: (d: Definition) => void;
}) {
  const { head, older } = g;
  const open = isOpen(head);
  const [info, setInfo] = useState(false);
  const title = head.title ?? head.name;
  const inTitle = !!needle && `${head.name} ${title}`.toLowerCase().includes(needle);
  const snippet = needle && !inTitle ? matchSnippet(head.desc, needle) : null;
  return (
    <article className={"mw-card" + (open ? " active" : "") + (info ? " expanded" : "")}>
      <button className="mw-card-main" onClick={() => onOpen(head)} aria-current={open || undefined}>
        <span className="t">{marked(title, needle)}</span>
        <CardChips d={head} />
        {!info && (snippet
          ? <span className="d match">{marked(snippet, needle)}</span>
          : head.desc && <span className="d">{head.desc}</span>)}
        <span className="m">
          <span className="mono">{head.name}</span>
          <span>v{head.version}</span>
          {open && <span className="tag on">open</span>}
        </span>
      </button>
      {info && (
        <div className="mw-card-info">
          {head.desc && <Markdown className="mw-card-desc" text={head.desc} />}
          <dl>
            <dt>CQL library</dt><dd className="mono">{head.name} v{head.version}</dd>
            {head.model && <><dt>Data model</dt><dd>{head.model}</dd></>}
            <dt>Read from</dt><dd className="mono">{head.location.replace(/^(store|folder):/, "")}</dd>
            {older.length > 0 && <><dt>Versions</dt><dd className="mono">{[head, ...older].map((d) => `v${d.version}`).join(", ")}</dd></>}
          </dl>
        </div>
      )}
      <div className="mw-card-foot">
        {head.facts && <CardSize f={head.facts} />}
        {older.length > 0 && <>
          <span>Older</span>
          {older.map((d) => (
            <button key={d.id} className={"ver" + (isOpen(d) ? " on" : "")} aria-current={isOpen(d) || undefined}
              onClick={() => onOpen(d)}>v{d.version}</button>
          ))}
        </>}
        <button className="more" aria-expanded={info} onClick={() => setInfo((v) => !v)}>
          {info ? "Less info" : "More info"}
          <ChevronDown size={12} className={info ? "up" : undefined} aria-hidden="true" />
        </button>
      </div>
    </article>
  );
}
