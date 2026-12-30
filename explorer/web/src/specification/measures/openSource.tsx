// APP-HOME, APP-OPEN-PALETTE, DOC-OPEN-SAVE — what the Open page and the quick switcher share: reading a source,
// grouping its libraries by name, Recent, the OS shortcut, the source menu and the folder breadcrumb. One copy, so
// the page and the switcher cannot list the same source two ways.
//
// A source is a location (`RUN-ADDRESS-LOCATION`): the picked environment's knowledge (null), or a workspace folder
// browsed one level at a time. A link or a Recent entry may name the knowledge schema itself (`store:`). Changing the
// source only browses. Nothing navigates until a library is opened, and opening one at a location sets the location
// (`?at=`).
//
// APP-READ-ONLY — nothing here writes.

import { useEffect, useId, useMemo, useState, type ReactNode } from "react";
import type { Category, Definition } from "../catalog.ts";
import { fetchDefinitions, fetchFolder, fetchLocations, type FolderListing, type Locations } from "../library-client.ts";
import { ChevronRight, Database, Folder } from "../../kit/icons.tsx";
import { Spinner } from "./Wait.tsx";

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
export const RECENT_SHOWN = 4;

export const sameCopy = (a: { id: string; at: string | null }, b: { id: string; at: string | null }) =>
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

/** Recent, less the copy open now, for one kind or all, at most `RECENT_SHOWN`. */
export function recentShown(recent: RecentEntry[], open: { id: string; at: string | null } | null,
  kind: Kind): RecentEntry[] {
  return recent.filter((e) => !(open && sameCopy(e, open)) && (kind === "all" || e.cat === kind)).slice(0, RECENT_SHOWN);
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
export const shortcutLabel = () => (isMac() ? "⌘K" : "Ctrl K");

/** Whether a key press is the Open shortcut on this OS: the platform's command modifier and K, nothing else. */
export function isOpenShortcut(e: Pick<globalThis.KeyboardEvent, "key" | "metaKey" | "ctrlKey" | "altKey" | "shiftKey">,
  mac = isMac()): boolean {
  if (e.altKey || e.shiftKey || e.key.toLowerCase() !== "k") return false;
  return mac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey;
}

/** The part of `text` that matches `needle`, marked. */
export function marked(text: string, needle: string): ReactNode {
  const i = needle ? text.toLowerCase().indexOf(needle) : -1;
  if (i < 0) return text;
  return <>{text.slice(0, i)}<mark>{text.slice(i, i + needle.length)}</mark>{text.slice(i + needle.length)}</>;
}

export type Kind = "all" | "measure" | "lib";

/** What a source lists: its libraries, and for a folder its subfolders. */
export type Listing =
  | { state: "loading" }
  | { state: "error"; error: string }
  | { state: "ready"; libraries: Definition[]; folder?: FolderListing };

/** DOC-OPEN-SAVE — read a source. The workspace's own location (`at`) is already read, so it is never fetched twice.
 *  `sourceAt` is the location a library of the listing opens at: a folder's own location, else the source. */
export function useSourceListing(source: string | null, at: string | null, definitions: Definition[]) {
  const [listing, setListing] = useState<Listing>({ state: "loading" });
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
  const sourceAt = listing.state === "ready" && listing.folder ? listing.folder.location : source;
  return { listing, folderPath, sourceAt };
}

/** One library by name: its newest version, and the older ones folded under it. */
export interface LibraryGroup { group: string; head: Definition; older: Definition[] }

/** APP-OPEN-PALETTE, APP-HOME — every library of the listing that matches `needle`, grouped by name, newest version
 *  first. A query matches the name, title and description, and a name or title match ranks first. */
export function useLibraryGroups(listing: Listing, needle: string) {
  const groups = useMemo<LibraryGroup[]>(() => {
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
      .sort((a, b) => Number(!named(a.head)) - Number(!named(b.head)));
  }, [listing, needle]);
  const counts = useMemo(() => ({
    measure: groups.filter((g) => g.head.cat === "measure").length,
    lib: groups.filter((g) => g.head.cat === "lib").length,
  }), [groups]);
  return { groups, counts };
}

/** The sources a reader can pick, read once the menu first opens. */
export function useLocations(wanted: boolean): Locations | { error: string } | null {
  const [locations, setLocations] = useState<Locations | { error: string } | null>(null);
  useEffect(() => {
    if (!wanted || locations) return;
    fetchLocations().then(setLocations)
      .catch((e) => setLocations({ error: e instanceof Error ? e.message : String(e) }));
  }, [wanted, locations]);
  return locations;
}

/** What a source reads, in words: a folder's path, a store, or the environment's knowledge. */
export function readsLabel(source: string | null, environment: string | null): string {
  if (source?.startsWith("folder:")) return source.slice("folder:".length);
  return source ? locationLabel(source) : `${environment ?? "the environment's"} knowledge`;
}

/** DOC-OPEN-SAVE — the sources, in two sections: the environment's knowledge, described by its knowledge schema's
 *  comment or else named by that schema, and the workspace folders to browse. */
export function SourceMenu({ locations, source, environment, onChoose, className = "mw-palette-sources" }: {
  locations: Locations | { error: string } | null;
  source: string | null;
  environment: string | null;
  onChoose: (where: string | null) => void;
  className?: string;
}) {
  const ids = useId();
  const row = (where: string | null, label: string, desc: string | null, icon: ReactNode) => (
    <button key={where ?? "knowledge"} role="option" aria-selected={where === source}
      className={"mw-pop-row" + (where === source ? " active" : "")} onClick={() => onChoose(where)}>
      <span className="ic" aria-hidden="true">{icon}</span>
      <span className="tx"><span className="nm">{label}</span>
        {desc && <span className="desc" title={desc}>{desc}</span>}</span>
    </button>
  );
  const ready = locations && "knowledge" in locations ? locations : null;
  const knowledge = ready?.knowledge;
  return (
    <div className={className} role="listbox" aria-label="Sources">
      <div className="mw-source-group" role="group" aria-labelledby={`${ids}-env`}>
        <div className="mw-pop-lbl" id={`${ids}-env`}>Environment</div>
        {row(null, locationLabel(null, environment),
          knowledge ? knowledge.description ?? `${knowledge.catalog}.${knowledge.schema}` : null, <Database size={15} />)}
      </div>
      <div className="mw-source-group" role="group" aria-labelledby={`${ids}-folders`}>
        <div className="mw-pop-lbl" id={`${ids}-folders`}>Workspace folders</div>
        {!locations && <div className="mw-pop-foot"><Spinner /> Loading sources…</div>}
        {locations && "error" in locations && <div className="mw-pop-foot err" role="alert">{locations.error}</div>}
        {ready?.folders.map((f) => row(f.location, f.label, f.location.slice("folder:".length), <Folder size={15} />))}
      </div>
    </div>
  );
}

/** The browsed folder as a path: each segment below `/Workspace` opens that folder. */
export function FolderCrumbs({ path, onBrowse, className = "mw-palette-crumbs" }: {
  path: string; onBrowse: (path: string) => void; className?: string;
}) {
  const parts = path.replace(/\/+$/, "").split("/").filter(Boolean);
  return (
    <nav className={className} aria-label="Folder">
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
