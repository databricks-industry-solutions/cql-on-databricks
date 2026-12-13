// APP-HOME — the Open page, `/measures/open`: every measure and library of a source as a page, to choose what to read.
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
import type { Definition } from "../catalog.ts";
import { ChevronDown, Clock, CornerUpLeft, Database, Folder, Library, Search } from "../icons.tsx";
import {
  FolderCrumbs, locationLabel, loadRecent, marked, readsLabel, recentShown, sameCopy, shortcutLabel, SourceMenu,
  useLibraryGroups, useLocations, useSourceListing, type Kind, type LibraryGroup,
} from "./openSource.tsx";

export function OpenPage({ at, environment, definitions, openId, onOpen }: {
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
}) {
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<Kind>("all");
  const [source, setSource] = useState<string | null>(at);
  const [menu, setMenu] = useState(false);
  const locations = useLocations(menu);
  const searchRef = useRef<HTMLInputElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const recent = useMemo(() => loadRecent(), []);

  useEffect(() => { searchRef.current?.focus(); }, []);
  useEffect(() => {
    if (!menu) return;
    const away = (e: MouseEvent) => { if (!menuRef.current?.contains(e.target as Node)) setMenu(false); };
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape") setMenu(false); };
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
  const shownRecent = needle ? [] : recentShown(recent, openId ? { id: openId, at } : null, kind);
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

        {shownRecent.length > 0 && (
          <Section label="Recent">
            <div className="mw-openpage-recent">
              {shownRecent.map((e) => (
                <button key={`${e.at ?? ""}:${e.id}`} className="mw-recent-pill" onClick={() => onOpen(e.at, e.id)}
                  title={`${e.title} · ${locationLabel(e.at, environment)}`}>
                  <Clock size={13} aria-hidden="true" /><span>{e.title}</span>
                </button>
              ))}
            </div>
          </Section>
        )}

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

        {listing.state === "loading" && <p className="mw-openpage-note"><span className="mw-spin" /> Reading {readsLabel(source, environment)}…</p>}
        {listing.state === "error" && <p className="mw-openpage-note err" role="alert">{listing.error}</p>}
        {nothing && (
          <p className="mw-openpage-note">{needle ? "Nothing matches." : folderPath !== null
            ? "This folder holds no CQL and no subfolders." : "This location holds no libraries."}</p>
        )}

        <footer className="mw-openpage-foot">Reads {readsLabel(source, environment)}, as you. Nothing here is written.</footer>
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

/** One measure: the newest version as the card, older versions as their own buttons on it. */
function MeasureCard({ g, needle, isOpen, onOpen }: {
  g: LibraryGroup; needle: string; isOpen: (d: Definition) => boolean; onOpen: (d: Definition) => void;
}) {
  const { head, older } = g;
  const open = isOpen(head);
  return (
    <article className={"mw-card" + (open ? " active" : "")}>
      <button className="mw-card-main" onClick={() => onOpen(head)} aria-current={open || undefined}>
        <span className="t">{marked(head.title ?? head.name, needle)}</span>
        {head.desc && <span className="d">{head.desc}</span>}
        <span className="m">
          <span className="mono">{head.name}</span>
          <span>v{head.version}</span>
          {head.model && <span>{head.model}</span>}
          {open && <span className="tag on">open</span>}
        </span>
      </button>
      {older.length > 0 && (
        <div className="mw-card-older">
          <span>Older</span>
          {older.map((d) => (
            <button key={d.id} className={isOpen(d) ? "on" : undefined} aria-current={isOpen(d) || undefined}
              onClick={() => onOpen(d)}>v{d.version}</button>
          ))}
        </div>
      )}
    </article>
  );
}
