// APP-OPEN-PALETTE — the Open palette: the one way to open a library.
//
// The title in the top bar opens it, and so does ⌘K on macOS or Ctrl+K elsewhere, on every screen, with or without a library
// open. It is a centred dialog, search first. A source control inside the search field picks what it reads
// (`DOC-OPEN-SAVE`, `RUN-ADDRESS-LOCATION`): the picked environment's knowledge, one of its stores, or a
// workspace folder, browsed one level at a time. Changing the source only browses. Nothing navigates until a
// library is opened, and opening one at a location sets the location (`?at=`).
//
// One list, one cursor: Recent (with no query), then folders, measures and libraries. The input keeps focus
// and the arrow keys move an active row it points at (`aria-activedescendant`), the listbox pattern.
//
// APP-READ-ONLY — it opens, and never creates, copies or saves.

import { useCallback, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import type { Category, Definition } from "../catalog.ts";
import { fetchDefinitions, fetchFolder, fetchLocations, type FolderListing, type Locations } from "../library-client.ts";
import { ChevronDown, ChevronLeft, ChevronRight, Clock, CornerUpLeft, Database, FileText, Folder, Library, Search }
  from "../icons.tsx";

/** RUN-ADDRESS-LOCATION — a location's name: the environment for its knowledge, a store by its schema, a folder by
 *  its last segment. */
export function locationLabel(at: string | null, environment?: string | null): string {
  if (!at) return environment ? `${environment} environment` : "Environment knowledge";
  const [kind, ...rest] = at.split(":");
  const path = rest.join(":");
  return kind === "folder" ? path.replace(/\/+$/, "").split("/").pop() || path : path;
}

// ── Recent: each library with the location it was opened at, so a reopen reads the same copy ──
export interface RecentEntry { id: string; at: string | null; title: string; cat: Category }
const RECENT_KEY = "cql-databricks:recent";
const RECENT_MAX = 8;
const RECENT_SHOWN = 4;

const sameCopy = (a: { id: string; at: string | null }, b: { id: string; at: string | null }) =>
  a.id === b.id && (a.at ?? null) === (b.at ?? null);

function isEntry(x: unknown): x is RecentEntry {
  const e = x as RecentEntry;
  return !!e && typeof e === "object" && typeof e.id === "string" && typeof e.title === "string"
    && (e.at === null || typeof e.at === "string") && (e.cat === "measure" || e.cat === "lib");
}

export function loadRecent(): RecentEntry[] {
  try {
    const raw: unknown = JSON.parse(localStorage.getItem(RECENT_KEY) || "[]");
    return Array.isArray(raw) ? raw.filter(isEntry) : [];
  } catch { return []; }
}

export function recordRecent(entry: RecentEntry) {
  const list = [entry, ...loadRecent().filter((e) => !sameCopy(e, entry))].slice(0, RECENT_MAX);
  try { localStorage.setItem(RECENT_KEY, JSON.stringify(list)); } catch { /* quota */ }
}

/** Order two library versions, newest first: numeric parts compare as numbers. */
export function compareVersions(a: string, b: string): number {
  const pa = a.split(/[^0-9]+/).filter(Boolean).map(Number);
  const pb = b.split(/[^0-9]+/).filter(Boolean).map(Number);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const d = (pb[i] ?? -1) - (pa[i] ?? -1);
    if (d) return d;
  }
  return b.localeCompare(a);
}

/** APP-OPEN-PALETTE — the shortcut follows the OS: ⌘K on macOS, Ctrl+K elsewhere. */
export const isMac = () => typeof navigator !== "undefined" && /Mac|iPhone|iPad/.test(navigator.platform);
const shortcutLabel = () => (isMac() ? "⌘K" : "Ctrl K");

/** Whether a key press is the Open shortcut on this OS: the platform's command modifier and K, nothing else. */
export function isOpenShortcut(e: Pick<globalThis.KeyboardEvent, "key" | "metaKey" | "ctrlKey" | "altKey" | "shiftKey">,
  mac = isMac()): boolean {
  if (e.altKey || e.shiftKey || e.key.toLowerCase() !== "k") return false;
  return mac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey;
}

/** The part of `text` that matches `needle`, marked. */
function marked(text: string, needle: string): ReactNode {
  const i = needle ? text.toLowerCase().indexOf(needle) : -1;
  if (i < 0) return text;
  return <>{text.slice(0, i)}<mark>{text.slice(i, i + needle.length)}</mark>{text.slice(i + needle.length)}</>;
}

type Kind = "all" | "measure" | "lib";

type Item =
  | { type: "recent"; key: string; entry: RecentEntry }
  | { type: "up"; key: string; path: string }
  | { type: "folder"; key: string; name: string; path: string }
  | { type: "library"; key: string; def: Definition; older: Definition[]; group: string; nested: boolean };

interface Section { label: string; items: Item[] }

/** What a source lists: its libraries, and for a folder its subfolders. */
type Listing =
  | { state: "loading" }
  | { state: "error"; error: string }
  | { state: "ready"; libraries: Definition[]; folder?: FolderListing };

/** APP-OPEN-PALETTE — the dialog. Rendered only while it is open, so each opening starts from a fresh query. */
export function OpenPalette({ at, environment, definitions, openId, onOpen, onClose }: {
  /** The location the workspace lists now; the palette starts there. */
  at: string | null;
  /** The picked environment, which names its knowledge. */
  environment: string | null;
  /** The libraries at `at`, already read by the workspace. */
  definitions: Definition[];
  /** The library open now, at `at`. */
  openId: string | null;
  /** Open `id` at `location`. */
  onOpen: (location: string | null, id: string) => void;
  onClose: () => void;
}) {
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<Kind>("all");
  const [source, setSource] = useState<string | null>(at);
  const [listing, setListing] = useState<Listing>({ state: "loading" });
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set());
  const [active, setActive] = useState(0);
  const [menu, setMenu] = useState(false);
  const [locations, setLocations] = useState<Locations | { error: string } | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const listId = useId();
  const recent = useMemo(() => loadRecent(), []);

  useEffect(() => { inputRef.current?.focus(); }, []);

  // DOC-OPEN-SAVE — read the source. The workspace's own location is already read, so it is never fetched twice.
  const folderPath = source?.startsWith("folder:") ? source.slice("folder:".length) : null;
  useEffect(() => {
    let live = true;
    const fail = (e: unknown) => { if (live) setListing({ state: "error", error: e instanceof Error ? e.message : String(e) }); };
    setListing({ state: "loading" });
    if (folderPath !== null) {
      fetchFolder(folderPath).then((folder) => {
        if (live) setListing({ state: "ready", folder, libraries: source === at ? definitions : folder.libraries });
      }).catch(fail);
    } else if (source === at) {
      setListing({ state: "ready", libraries: definitions });
    } else {
      fetchDefinitions(source).then((libraries) => { if (live) setListing({ state: "ready", libraries }); }).catch(fail);
    }
    return () => { live = false; };
  }, [source, folderPath, at, definitions]);

  useEffect(() => {
    if (!menu || locations) return;
    fetchLocations().then(setLocations)
      .catch((e) => setLocations({ error: e instanceof Error ? e.message : String(e) }));
  }, [menu, locations]);

  const needle = query.trim().toLowerCase();
  const sourceAt = listing.state === "ready" && listing.folder ? listing.folder.location : source;

  // Every library of the source that matches the query, grouped by name, newest version first.
  const groups = useMemo(() => {
    if (listing.state !== "ready") return [];
    const hit = (d: Definition) => `${d.name} ${d.title ?? ""} ${d.desc}`.toLowerCase().includes(needle);
    const byName = new Map<string, Definition[]>();
    for (const d of listing.libraries) {
      if (needle && !hit(d)) continue;
      const k = `${d.cat}\0${d.name}`;
      byName.set(k, [...(byName.get(k) ?? []), d]);
    }
    const named = (d: Definition) => `${d.name} ${d.title ?? ""}`.toLowerCase().includes(needle);
    return [...byName.entries()]
      .map(([group, defs]) => {
        const [head, ...older] = defs.sort((a, b) => compareVersions(a.version, b.version));
        return { group, head: head as Definition, older };
      })
      // A match in the name or title ranks above a match in the description only.
      .sort((a, b) => Number(!named(a.head)) - Number(!named(b.head)));
  }, [listing, needle]);

  const counts = useMemo(() => ({
    measure: groups.filter((g) => g.head.cat === "measure").length,
    lib: groups.filter((g) => g.head.cat === "lib").length,
  }), [groups]);

  const isOpen = useCallback((d: Definition) => openId !== null && sameCopy({ id: d.id, at: sourceAt }, { id: openId, at }),
    [openId, at, sourceAt]);

  const sections = useMemo<Section[]>(() => {
    const out: Section[] = [];
    if (!needle) {
      const items = recent
        .filter((e) => !(openId && sameCopy(e, { id: openId, at })) && (kind === "all" || e.cat === kind))
        .slice(0, RECENT_SHOWN)
        .map((entry): Item => ({ type: "recent", key: `r:${entry.at ?? ""}:${entry.id}`, entry }));
      if (items.length) out.push({ label: "Recent", items });
    }
    if (listing.state !== "ready") return out;
    const folder = listing.folder;
    if (folder) {
      const items: Item[] = [];
      const parent = folder.path.replace(/\/[^/]+\/?$/, "");
      if (!needle && parent.startsWith("/Workspace") && parent !== folder.path)
        items.push({ type: "up", key: `u:${parent}`, path: parent });
      for (const f of folder.folders)
        if (!needle || f.name.toLowerCase().includes(needle)) items.push({ type: "folder", key: `f:${f.path}`, name: f.name, path: f.path });
      if (items.length) out.push({ label: "Folders", items });
    }
    for (const [cat, label] of [["measure", "Measures"], ["lib", "Libraries"]] as const) {
      if (kind !== "all" && kind !== cat) continue;
      const items: Item[] = [];
      for (const { group, head, older } of groups) {
        if (head.cat !== cat) continue;
        // A group holding the open copy in an older version shows it unfolded, so the open mark is visible.
        const open = expanded.has(group) || older.some(isOpen);
        items.push({ type: "library", key: `l:${head.id}`, def: head, older, group, nested: false });
        if (open) for (const d of older)
          items.push({ type: "library", key: `l:${d.id}`, def: d, older: [], group, nested: true });
      }
      if (items.length) out.push({ label: `${label} · ${items.filter((i) => i.type === "library" && !i.nested).length}`, items });
    }
    return out;
  }, [needle, recent, openId, at, kind, listing, groups, expanded, isOpen]);

  const items = useMemo(() => sections.flatMap((s) => s.items), [sections]);
  const current = items[Math.min(active, items.length - 1)];

  useEffect(() => { setActive(0); }, [needle, kind, source]);
  useEffect(() => {
    if (!current) return;
    document.getElementById(`${listId}-${current.key}`)?.scrollIntoView?.({ block: "nearest" });
  }, [current, listId]);

  const choose = useCallback((where: string | null) => {
    setSource(where);
    setMenu(false);
    setExpanded(new Set());
    inputRef.current?.focus();
  }, []);

  const activate = useCallback((item: Item) => {
    if (item.type === "recent") onOpen(item.entry.at, item.entry.id);
    else if (item.type === "library") onOpen(sourceAt, item.def.id);
    else { setQuery(""); choose(`folder:${item.path}`); }
  }, [onOpen, sourceAt, choose]);

  const toggle = useCallback((group: string, open?: boolean) => setExpanded((prev) => {
    const next = new Set(prev);
    if (open ?? !next.has(group)) next.add(group); else next.delete(group);
    return next;
  }), []);

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    const caret = e.currentTarget.selectionStart ?? 0;
    if (e.key === "ArrowDown") { e.preventDefault(); setActive((i) => Math.min(i + 1, items.length - 1)); }
    else if (e.key === "ArrowUp") { e.preventDefault(); setActive((i) => Math.max(i - 1, 0)); }
    else if (e.key === "Enter" && current) { e.preventDefault(); activate(current); }
    else if (e.key === "ArrowRight" && caret === query.length && current?.type === "library" && current.older.length) {
      e.preventDefault(); toggle(current.group, true);
    } else if (e.key === "ArrowLeft" && caret === 0 && current?.type === "library" && expanded.has(current.group)) {
      e.preventDefault(); toggle(current.group, false);
      setActive(items.findIndex((i) => i.type === "library" && i.group === current.group && !i.nested));
    }
  };

  // Escape closes the source menu first, then the palette. Tab stays inside the dialog (`aria-modal`).
  const onDialogKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === "Escape") { e.preventDefault(); if (menu) { setMenu(false); inputRef.current?.focus(); } else onClose(); }
    if (e.key !== "Tab" || !dialogRef.current) return;
    const focusable = [...dialogRef.current.querySelectorAll<HTMLElement>("input, button:not([tabindex='-1'])")];
    const first = focusable[0], last = focusable[focusable.length - 1];
    if (!first || !last) return;
    if (e.shiftKey && document.activeElement === first) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && document.activeElement === last) { e.preventDefault(); first.focus(); }
  };

  const reads = folderPath ?? (source ? locationLabel(source) : `${environment ?? "the environment's"} knowledge`);

  return (
    <div className="mw-palette-scrim" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="mw-palette" role="dialog" aria-modal="true" aria-label="Open" ref={dialogRef} onKeyDown={onDialogKey}>
        <div className="mw-palette-search">
          <Search size={16} aria-hidden="true" />
          <input ref={inputRef} value={query} onChange={(e) => setQuery(e.target.value)} onKeyDown={onKeyDown}
            placeholder="Search measures and libraries" aria-label="Search measures and libraries"
            role="combobox" aria-expanded="true" aria-controls={listId} aria-autocomplete="list"
            aria-activedescendant={current ? `${listId}-${current.key}` : undefined} />
          <button className="mw-palette-source" aria-haspopup="listbox" aria-expanded={menu}
            title={source ?? `Every library in ${environment ?? "the environment"}'s knowledge`}
            onClick={() => setMenu((v) => !v)}>
            {folderPath !== null ? <Folder size={13} aria-hidden="true" /> : <Database size={13} aria-hidden="true" />}
            <span className="v">{locationLabel(source, environment)}</span>
            <ChevronDown size={12} aria-hidden="true" />
          </button>
        </div>
        {menu && <SourceMenu locations={locations} source={source} environment={environment} onChoose={choose} />}
        {listing.state === "ready" && listing.folder && <FolderCrumbs path={listing.folder.path} onBrowse={(p) => choose(`folder:${p}`)} />}
        <div className="mw-palette-chips" role="group" aria-label="Kind">
          {([["all", "All", null], ["measure", "Measures", counts.measure], ["lib", "Libraries", counts.lib]] as const).map(([id, label, n]) => (
            <button key={id} className={"mw-palette-chip" + (kind === id ? " on" : "")} aria-pressed={kind === id}
              onClick={() => { setKind(id); inputRef.current?.focus(); }}>
              {label}{n !== null && <span className="n">{n}</span>}
            </button>
          ))}
        </div>
        <div className="mw-palette-list" id={listId} role="listbox" aria-label="Libraries">
          {sections.map((s) => (
            <div key={s.label} role="group" aria-label={s.label}>
              <div className="mw-pop-lbl" aria-hidden="true">{s.label}</div>
              {s.items.map((item) => (
                <PaletteRow key={item.key} id={`${listId}-${item.key}`} item={item} needle={needle}
                  active={item === current} open={item.type === "library" && isOpen(item.def)}
                  expanded={item.type === "library" && expanded.has(item.group)}
                  onHover={() => setActive(items.indexOf(item))}
                  onActivate={() => activate(item)}
                  onToggle={item.type === "library" ? () => toggle(item.group) : undefined} />
              ))}
            </div>
          ))}
          {listing.state === "loading" && <div className="mw-pop-foot"><span className="mw-spin" /> Reading {reads}…</div>}
          {listing.state === "error" && <div className="mw-pop-foot err" role="alert">{listing.error}</div>}
          {listing.state === "ready" && items.length === 0 && (
            <div className="mw-pop-foot">{needle ? "Nothing matches." : folderPath !== null
              ? "This folder holds no CQL and no subfolders." : "This location holds no libraries."}</div>
          )}
        </div>
        <div className="mw-palette-foot">
          <span><kbd>↑↓</kbd> move</span><span><kbd>↵</kbd> open</span><span><kbd>esc</kbd> close</span>
          <span className="sp">Reads {reads}, as you</span>
        </div>
      </div>
    </div>
  );
}

function PaletteRow({ id, item, needle, active, open, expanded, onHover, onActivate, onToggle }: {
  id: string; item: Item; needle: string; active: boolean; open: boolean; expanded: boolean;
  onHover: () => void; onActivate: () => void; onToggle?: () => void;
}) {
  let icon: ReactNode, name: ReactNode, desc: ReactNode = null, meta: ReactNode = null;
  if (item.type === "recent") {
    icon = <Clock size={15} />;
    name = item.entry.title;
    desc = locationLabel(item.entry.at);
  } else if (item.type === "up") {
    icon = <CornerUpLeft size={15} />;
    name = "Up";
    desc = item.path;
  } else if (item.type === "folder") {
    icon = <Folder size={15} />;
    name = marked(item.name, needle);
  } else {
    const d = item.def;
    icon = d.cat === "lib" ? <Library size={15} /> : <FileText size={15} />;
    name = <span className={d.title ? undefined : "mono"}>{marked(d.title ?? d.name, needle)}</span>;
    desc = d.desc || (d.title ? d.name : null);
    meta = `v${d.version}`;
  }
  return (
    <div id={id} role="option" aria-selected={active}
      className={"mw-pop-row mw-palette-row" + (open ? " active" : "") + (active ? " cursor" : "")
        + (item.type === "library" && item.nested ? " nested" : "")}
      onMouseMove={active ? undefined : onHover} onClick={onActivate}>
      <span className="ic" aria-hidden="true">{icon}</span>
      <span className="tx"><span className="nm">{name}</span>{desc && <span className="desc">{desc}</span>}</span>
      {meta && <span className="meta">{meta}</span>}
      {item.type === "library" && item.older.length > 0 && onToggle && (
        <button className="tag more" tabIndex={-1} aria-expanded={expanded}
          onClick={(e) => { e.stopPropagation(); onToggle(); }}>
          {expanded ? "hide older" : `+${item.older.length} older`}
        </button>
      )}
      {open && <span className="tag on">open</span>}
      {item.type === "folder" && <ChevronRight size={14} className="go" aria-hidden="true" />}
    </div>
  );
}

/** DOC-OPEN-SAVE — the sources: the environment's knowledge, each store, and the workspace roots. */
function SourceMenu({ locations, source, environment, onChoose }: {
  locations: Locations | { error: string } | null;
  source: string | null;
  environment: string | null;
  onChoose: (where: string | null) => void;
}) {
  const row = (where: string | null, label: string, desc: string, icon: ReactNode) => (
    <button key={where ?? "knowledge"} role="option" aria-selected={where === source}
      className={"mw-pop-row" + (where === source ? " active" : "")} onClick={() => onChoose(where)}>
      <span className="ic" aria-hidden="true">{icon}</span>
      <span className="tx"><span className="nm">{label}</span><span className="desc">{desc}</span></span>
    </button>
  );
  return (
    <div className="mw-palette-sources" role="listbox" aria-label="Sources">
      {row(null, locationLabel(null, environment), "Every library in its knowledge", <Database size={15} />)}
      {!locations && <div className="mw-pop-foot"><span className="mw-spin" /> Loading sources…</div>}
      {locations && "error" in locations && <div className="mw-pop-foot err" role="alert">{locations.error}</div>}
      {locations && "stores" in locations && <>
        {locations.stores.map((s) => row(s.location, `${s.catalog}.${s.schema}`, "One knowledge store", <Database size={15} />))}
        {locations.folders.map((f) => row(f.location, f.label, f.location.slice("folder:".length), <Folder size={15} />))}
      </>}
    </div>
  );
}

/** The browsed folder as a path: each segment below `/Workspace` opens that folder. */
function FolderCrumbs({ path, onBrowse }: { path: string; onBrowse: (path: string) => void }) {
  const parts = path.replace(/\/+$/, "").split("/").filter(Boolean);
  return (
    <nav className="mw-palette-crumbs" aria-label="Folder">
      {parts.map((p, i) => {
        const at = "/" + parts.slice(0, i + 1).join("/");
        const last = i === parts.length - 1;
        return (
          <span key={at}>
            {i > 0 && <ChevronRight size={11} aria-hidden="true" />}
            {last || i === 0 ? <b aria-current={last ? "location" : undefined}>{p}</b>
              : <button onClick={() => onBrowse(at)}>{p}</button>}
          </span>
        );
      })}
    </nav>
  );
}

/** APP-OPEN-PALETTE, APP-DEP-NAV — the top bar's left zone: the title that opens the palette (or "Open" when
 *  nothing is open), a Back affordance while an included library is shown, and the OS's shortcut (`isOpenShortcut`). */
export function OpenControl({ definition, definitions, at, environment, dep, onBack, onOpen }: {
  definition: Definition | null;
  definitions: Definition[];
  at: string | null;
  environment: string | null;
  dep?: { name: string } | null;
  onBack?: () => void;
  onOpen: (location: string | null, id: string) => void;
}) {
  const [open, setOpen] = useState(false);
  const triggerRef = useRef<HTMLButtonElement>(null);

  // Recent records what is open, with its location.
  useEffect(() => {
    if (definition) recordRecent({ id: definition.id, at, title: definition.title ?? definition.name, cat: definition.cat });
  }, [definition, at]);

  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (!isOpenShortcut(e)) return;
      e.preventDefault();
      setOpen((v) => !v);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const close = useCallback(() => { setOpen(false); triggerRef.current?.focus(); }, []);

  return (
    <div className="mw-nav-anchor">
      {dep && onBack && (
        <button className="mw-nav-back" onClick={onBack} aria-label={`Back to ${definition?.name ?? ""}`}
          title={`Back to ${definition?.name ?? ""}`}><ChevronLeft size={14} aria-hidden="true" />Back</button>
      )}
      {definition ? (
        <button ref={triggerRef} className="mw-artifact-sel" onClick={() => setOpen(true)} aria-haspopup="dialog"
          aria-expanded={open} title={`Open another library (${shortcutLabel()})`}>
          <span className="who">
            <span className="nm">{dep ? dep.name : (definition.title ?? definition.name)}</span>
            <span className="ver">{dep ? `included by ${definition.title ?? definition.name}` : definition.src}</span>
          </span>
          <span className="caret" aria-hidden="true"><ChevronDown size={14} /></span>
        </button>
      ) : (
        <button ref={triggerRef} className="mw-artifact-sel mw-open-btn" onClick={() => setOpen(true)}
          aria-haspopup="dialog" aria-expanded={open}>
          <Search size={14} aria-hidden="true" /><span className="nm">Open</span><kbd>{shortcutLabel()}</kbd>
        </button>
      )}
      {open && (
        <OpenPalette at={at} environment={environment} definitions={definitions} openId={definition?.id ?? null}
          onClose={close} onOpen={(location, id) => { setOpen(false); onOpen(location, id); }} />
      )}
    </div>
  );
}
