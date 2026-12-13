// APP-OPEN-PALETTE — the quick switcher: open any library without leaving the screen.
//
// ⌘K on macOS or Ctrl+K elsewhere opens it on every screen, with or without a library open. It is a centred dialog,
// search first, over the sources the Open page lists (`APP-HOME`, `openSource.tsx`). "Browse all" goes to the Open
// page.
//
// One list, one cursor: Recent (with no query), then folders, measures and libraries. The input keeps focus
// and the arrow keys move an active row it points at (`aria-activedescendant`), the listbox pattern.
//
// APP-READ-ONLY — it opens, and never creates, copies or saves.

import { useCallback, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import type { Definition } from "../catalog.ts";
import { ChevronDown, ChevronRight, Clock, CornerUpLeft, Database, FileText, Folder, LayoutGrid, Library, Search }
  from "../icons.tsx";
import {
  FolderCrumbs, isOpenShortcut, locationLabel, marked, readsLabel, recentShown, recordRecent, sameCopy, shortcutLabel,
  SourceMenu, loadRecent, useLibraryGroups, useLocations, useSourceListing, type Kind, type RecentEntry,
} from "./openSource.tsx";

export { compareVersions, isOpenShortcut, loadRecent, locationLabel, recordRecent } from "./openSource.tsx";

type Item =
  | { type: "recent"; key: string; entry: RecentEntry }
  | { type: "up"; key: string; path: string }
  | { type: "folder"; key: string; name: string; path: string }
  | { type: "library"; key: string; def: Definition; older: Definition[]; group: string; nested: boolean };

interface Section { label: string; items: Item[] }

/** APP-OPEN-PALETTE — the dialog. Rendered only while it is open, so each opening starts from a fresh query. */
export function OpenPalette({ at, environment, definitions, openId, onOpen, onClose, onBrowseAll }: {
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
  /** APP-HOME — go to the Open page. */
  onBrowseAll?: () => void;
}) {
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<Kind>("all");
  const [source, setSource] = useState<string | null>(at);
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set());
  const [active, setActive] = useState(0);
  const [menu, setMenu] = useState(false);
  const locations = useLocations(menu);
  const inputRef = useRef<HTMLInputElement>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const listId = useId();
  const recent = useMemo(() => loadRecent(), []);

  useEffect(() => { inputRef.current?.focus(); }, []);

  const { listing, folderPath, sourceAt } = useSourceListing(source, at, definitions);
  const needle = query.trim().toLowerCase();
  const { groups, counts } = useLibraryGroups(listing, needle);

  const isOpen = useCallback((d: Definition) => openId !== null && sameCopy({ id: d.id, at: sourceAt }, { id: openId, at }),
    [openId, at, sourceAt]);

  const sections = useMemo<Section[]>(() => {
    const out: Section[] = [];
    if (!needle) {
      const items = recentShown(recent, openId ? { id: openId, at } : null, kind)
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

  const reads = readsLabel(source, environment);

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
          {onBrowseAll && (
            <button className="mw-palette-all" onClick={onBrowseAll}>
              <LayoutGrid size={13} aria-hidden="true" />Browse all
            </button>
          )}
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

/** APP-HOME, APP-DEP-NAV, VISUALIZER-TOP-BAR — the top bar's left zone: the Open button, which goes to the Open
 *  page, then where the reader is as a breadcrumb: the open measure, and an included library shown in place after it.
 *  The measure's crumb is the way back from the Open page and from an included library, so there is no Back button.
 *  It also owns the quick switcher and its OS shortcut (`APP-OPEN-PALETTE`), and records Recent. */
export function OpenControl({ definition, definitions, at, environment, dep, onBack, onOpen, onOpenPage, onPage = false }: {
  definition: Definition | null;
  definitions: Definition[];
  at: string | null;
  environment: string | null;
  dep?: { name: string } | null;
  /** Leave an included library, or the Open page, for the measure. */
  onBack?: () => void;
  onOpen: (location: string | null, id: string) => void;
  /** APP-HOME — go to the Open page. */
  onOpenPage: () => void;
  /** Whether the Open page is the screen. */
  onPage?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const returnFocus = useRef<HTMLElement | null>(null);

  // Recent records what is open, with its location.
  useEffect(() => {
    if (definition) recordRecent({ id: definition.id, at, title: definition.title ?? definition.name, cat: definition.cat });
  }, [definition, at]);

  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (!isOpenShortcut(e)) return;
      e.preventDefault();
      setOpen((v) => {
        if (!v) returnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        return !v;
      });
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const close = useCallback(() => { setOpen(false); returnFocus.current?.focus(); }, []);
  const title = definition ? (definition.title ?? definition.name) : "";

  return (
    <nav className="mw-nav-anchor mw-crumbs" aria-label="Location">
      <button className={"mw-open-btn" + (onPage ? " on" : "")} aria-pressed={onPage} onClick={onOpenPage}
        title={`All measures and libraries · quick open ${shortcutLabel()}`}>
        <LayoutGrid size={15} aria-hidden="true" /><span>Open</span>
      </button>
      {definition && <>
        <ChevronRight size={14} className="mw-crumb-sep" aria-hidden="true" />
        {dep || onPage ? (
          <button className={"mw-crumb-link" + (dep ? " short" : "")} onClick={onBack} title={`Back to ${title}`}>
            <span className="nm">{title}</span>
            {!dep && <span className="ver">{definition.src}</span>}
          </button>
        ) : (
          <span className="mw-crumb-here" title={title} aria-current="page">
            <span className="nm">{title}</span><span className="ver">{definition.src}</span>
          </span>
        )}
      </>}
      {definition && dep && <>
        <ChevronRight size={14} className="mw-crumb-sep" aria-hidden="true" />
        <span className="mw-crumb-here" aria-current="page">
          <span className="nm mono">{dep.name}</span><span className="ver">Included library</span>
        </span>
      </>}
      {open && (
        <OpenPalette at={at} environment={environment} definitions={definitions} openId={definition?.id ?? null}
          onClose={close} onOpen={(location, id) => { setOpen(false); onOpen(location, id); }}
          onBrowseAll={() => { setOpen(false); onOpenPage(); }} />
      )}
    </nav>
  );
}
