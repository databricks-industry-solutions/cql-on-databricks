// APP-MEASURE-DOC / APP-LIVING-MEASURE — the Specification's workspace: one focused screen for
// READING and COMPUTING a living clinical specification. ONE top bar (EXPLORER-TOP-BAR) + the
// structure nav on the left + the document + the data inspector on the right.
//
// ONE SURFACE (APP-ONE-SURFACE). There is one destination, the document, so there are no lenses and no
// shared spine. The funnel is the document's own `ReportedResult`.
//
// The spec reads STATIC by default; selecting a Data Source (APP-LIVING-MEASURE) gates the run
// that streams the funnel and counts into the document. The registry provides the
// artifact and its source; /api/explorer/translate drives the CQL compile status (part of reading the doc, so it
// runs regardless of Live). Narrative / CQL / Data Requirements reuse the wired authoring components.

import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import type { Definition } from "../catalog.ts";
import { fetchDefinitions, fetchLibrarySource, fetchSpecification, fetchDataRequirements, fetchCurrentVersion,
  type DataRequirement, type SpecificationOverlay } from "../library-client.ts";
import { useRevision } from "../use-revision.ts";
import { runMeasureStreaming, fetchEnvironments, fetchWarehouses, reopenResults, stopRun, sweepWindows,
         type RunTrigger, type SweepFrame } from "../run-client.ts";
import { setCurrentEnvironment } from "../environment.ts";
import { translate } from "../authoring/diagnostics.ts";
import { CqlCode } from "../authoring/cqlHighlight.tsx";
import { parseElmDefines, type ElmLibraryInfo } from "../authoring/elmDefines.ts";
import type { EnvironmentRecord, RunResult, RunStage, TranslateResult, WarehouseRecord } from "../wire.ts";
import { MeasureNarrative } from "./MeasureNarrative.tsx";
import { TopBar } from "../../kit/TopBar.tsx";
import { modulePath, type Chrome } from "../../kit/contract.ts";
import { themeAttr } from "../../kit/theme.ts";
import { SPECIFICATION_ID } from "../module-id.ts";
import { OpenControl } from "./OpenPalette.tsx";
import { OpenPage } from "./OpenPage.tsx";
import { CqlFoldButton, CqlFoldContext, useCqlFoldState } from "./cqlFold.tsx";
import { ExportPdfButton, PrintContext, printHeaderText, printTitle, usePrintMode } from "./specPrint.tsx";
import { CodeView, codeLibraries, type CodeJump } from "./CodeView.tsx";
import { stageLabel, stageProgress } from "./Inspector.tsx";
import { Workbench, type InspectorContext, type ProfileScope } from "./Workbench.tsx";
import { ComputeMenu, figureStatus, type ExecStatus } from "./ComputeMenu.tsx";
import { ExecParamBar } from "./ExecParamBar.tsx";
import { NavPane } from "./NavPane.tsx";
import { GeniePanel, useGenieShortcut } from "./GeniePanel.tsx";
import type { GenieContext } from "./genieContext.ts";
import { buildFlow, buildFlowRequest } from "./specFlow.ts";
import { useSelectionDerivations } from "./selection-derivations.ts";
import { onStaleSelection } from "../stale-selection.ts";
import { Genie, ShowCql } from "../../kit/icons.tsx";
import { ErrorBanner } from "./ErrorBanner.tsx";
import type { NavScope } from "./ScopeNav.tsx";
import {
  defaultExampleId, periodYears, periodParam,
  parseSelection, selectionToken, parseNavTab, loadPanes, savePanes, citableParams, runStatusText, runStatusWhen,
  type MeasureView, type ExecMode, type ComputeTarget, type UpdateMode, type Selection, type RunStatus,
  type PaneSize, type PaneState,
} from "./model.ts";
import { buildMetricCohorts, buildMetricSet, cohortOf, metricFunnel, type MetricSet } from "./specMetrics.ts";
import { buildSpecModel, filterSpecModel, sortSpecModel, type SpecEntry, type SpecModel, type SpecSortKey } from "./specModel.ts";
import { buildSpecDocument, withRootTags, type SpecDocument } from "./specDocument.ts";
import { buildRetrieves, referencedTerminology, type SpecRetrieve } from "./specRetrieves.ts";
import { scoringMethodology } from "./specScoring.ts";
import { PageWait, Spinner } from "./Wait.tsx";
import { AnalyticsView, analyticsSection } from "./AnalyticsView.tsx";
import { AnalyticsNav } from "./AnalyticsNav.tsx";
import type { AnalyticsLens } from "./analyticsKit.tsx";

const VALID_VIEWS = new Set<MeasureView>(["define", "cql", "analytics"]);
/** APP-PANE-TABS — the measure's two tabs in the switch's order, which the arrow keys follow. The Specification tab
 *  holds two views, the document (`define`) and its CQL source (`cql`), chosen by the CQL toggle (APP-LOGIC-VIEW). */
const VIEW_TABS = [["spec", "Specification"], ["analytics", "Analytics"]] as const;
type ViewTab = typeof VIEW_TABS[number][0];
const tabOf = (v: MeasureView): ViewTab => v === "analytics" ? "analytics" : "spec";

/** One compile of one library's CQL. */
type Compiled = { lib: string; source: string; result: TranslateResult };

// Persist the Compute menu selections across page reloads via localStorage.
const STORAGE_KEY = "cql-databricks:compute";
// APP-COMPUTE-TARGET — `warehouseId` is the chosen SQL warehouse; null or absent means the deployment's.
// APP-UPDATE-MODE — whether the environment computes, and the update mode, are not kept: every open starts in
// the environment computing, in Automatic, so the measure starts processing on open. The environment itself
// is kept by `environment.ts`, which every knowledge read uses.
interface StoredCompute { mode?: ExecMode; compute?: ComputeTarget; periodYear?: number; warehouseId?: string | null; }
function loadCompute(): StoredCompute {
  try { return JSON.parse(localStorage.getItem(STORAGE_KEY) || "{}"); } catch { return {}; }
}
function saveCompute(s: StoredCompute) {
  try { localStorage.setItem(STORAGE_KEY, JSON.stringify(s)); } catch { /* quota / private mode */ }
}

/** Derive the active view from the second URL segment (e.g. /explorer/validate → "validate"). */
function viewFromPath(pathname: string): MeasureView | null {
  const seg = pathname.split("/").filter(Boolean)[1] ?? "";
  if (VALID_VIEWS.has(seg as MeasureView)) return seg as MeasureView;
  return null; // no explicit view in URL — use default
}

/** Scroll the Specification to a criterion selected in the left-pane nav (APP-NAV-FILTER).
 *  Selection is by NAME across the views, while spec anchors are library-qualified (APP-SPEC-MODEL),
 *  so resolve through the cell's `data-crit-name`. */
function scrollToCrit(name: string) {
  const el = document.querySelector<HTMLElement>(`[data-crit-name="${CSS.escape(name)}"]`);
  if (!el) return;
  el.scrollIntoView({ behavior: "smooth", block: "start" });
  el.classList.remove("flash"); void el.offsetWidth; el.classList.add("flash");
}

const LAST_MEASURE_KEY = "cql-databricks:lastOpenMeasure";

function pickDefault(defs: Definition[]): string {
  // 1. URL ?open= param (explicit navigation).
  const url = new URL(window.location.href).searchParams.get("open");
  if (url && defs.some((d) => d.id === url)) return url;
  // 2. Last-used measure persisted in localStorage.
  const last = localStorage.getItem(LAST_MEASURE_KEY);
  if (last && defs.some((d) => d.id === last)) return last;
  // 3. First registry-backed measure (has real CQL source — not a mock stub).
  const real = defs.find((d) => d.cat !== "lib" && d.source !== undefined);
  if (real) return real.id;
  // 4. Fallback to the bundled default example.
  return defaultExampleId(defs);
}

/** APP-EXPLORER-URL — `mode`, the execution mode a link opens in (`static` or `deck`), as the welcome tour's links
 *  name it (`APP-MODULE-LINKS`). Read once, when the Explorer opens; after that the reader's own choice holds. */
function modeFromUrl(): ExecMode | null {
  const v = new URLSearchParams(window.location.search).get("mode");
  return v === "static" || v === "deck" ? v : null;
}

export function MeasureWorkspace({ chrome }: {
  /** EXPLORER-TOP-BAR — the parts of the bar every module shares (theme, intro), owned by the Explorer's shell. */
  chrome: Chrome;
}) {
  const location = useLocation();
  const navigate = useNavigate();
  const [definitions, setDefinitions] = useState<Definition[]>([]);
  const [loaded, setLoaded] = useState(false);

  // APP-URL-ROUTING — `?open=` IS the open artifact. There is no second copy: `selectedId` is derived
  // from the URL and never held in state. A state copy synced with the URL in BOTH directions would
  // need a raw `replaceState` write one way and an effect the other, and the raw write is what
  // react-router never sees. Any navigation built from the router's stale search then resurrects the
  // previous `?open=`, and the sync effect adopts it: open a measure, watch the URL flicker, land back
  // on the artifact you just left. State with two writers and a reconciler is three chances to
  // disagree; a derivation is none.
  const urlOpen = new URLSearchParams(location.search).get("open");
  // RUN-ADDRESS-LOCATION, DOC-OPEN-SAVE — `?at=` is the location the catalog lists: one tagged store or one folder.
  // Absent, it lists all of tagged knowledge. Opening a measure from a folder IS setting this
  // to the folder, so it lives in the URL beside `?open=` and a pasted address reopens the same copy.
  const openAt = new URLSearchParams(location.search).get("at");
  // APP-EXPLORER-URL — `?env=` names the environment the link opens in; absent, the default.
  const urlEnv = new URLSearchParams(location.search).get("env");
  // KNOWLEDGE-LINK-IDENTIFIER — `?open=Name@version` opens that version; `?open=Name` opens the newest at the location,
  // which the server names (`/api/explorer/libraries/{name}/current`). The URL keeps what the link said, so a link that means
  // "the current one" still means it when it is copied on.
  const unversioned = urlOpen && !urlOpen.includes("@") ? urlOpen : null;
  const [linked, setLinked] = useState<{ key: string; id: string } | null>(null);
  // APP-EXPLORER-URL — what a link names that the reader cannot open: an environment they can't see, or a library
  // the location does not hold. Said in the body rather than replaced by something else (KNOWLEDGE-FAIL-LOUD).
  const [linkError, setLinkError] = useState<string | null>(null);

  // APP-URL-ROUTING — the URL is the ONE source of the view. A deep link (`APP-WELCOME`) writes its lens
  // into the URL in the effect below, so it is not read here as a second source: reading it here would
  // pin the view after the first apply, and a tab press would change the URL while the page stayed put.
  const view: MeasureView = viewFromPath(location.pathname) ?? "define";
  // APP-HOME — `/explorer/open` is the Open page. It keeps `?open=`, so the crumb after it returns to that measure.
  const atOpenPage = location.pathname.split("/").filter(Boolean)[1] === "open";
  // SPEC-CQL-FOLD-ALL — every CQL block open or closed at once, remembered in a cookie.
  const cqlFold = useCqlFoldState();

  const [run, setRun] = useState<RunResult | null>(null);
  const [runStage, setRunStage] = useState<RunStage | null>(null);
  const running = runStage !== null;
  const [runError, setRunError] = useState<string | null>(null);
  // The compile of the open library, with the library and the exact source it compiled (`page`, below).
  const [compiled, setCompiled] = useState<Compiled | null>(null);
  const [compiling, setCompiling] = useState(false);

  // APP-LOGIC-VIEW — a jump the nav asks the Code view for: a define, or the open library's header.
  const [codeJump, setCodeJump] = useState<CodeJump>({ target: null, n: 0 });

  // APP-LOGIC-VIEW / APP-URL-ROUTING — the criterion selected across the nav ↔ Define view.
  //
  // The URL IS the state (`?crit=`), not a copy of it. A reader who has scrolled to `Denominator
  // Exclusions` and pastes the address bar to a colleague has to land them there, and Back has to undo
  // the last jump — both fall out for free when selection lives in history rather than beside it.
  // Selecting therefore PUSHES an entry; only the initial sync-from-URL replaces.
  const selectedToken = new URLSearchParams(location.search).get("crit");
  // ONE conversion point (`model.ts`): the URL and the DOM carry a token because they are string-shaped;
  // every consumer below is handed the union.
  const selected = useMemo(() => parseSelection(selectedToken), [selectedToken]);
  // What THIS component last selected. Anything in the URL that does not match it arrived from
  // outside — a pasted address, Back, Forward — and has to move the page, not merely tint a row.
  const selfSelected = useRef<string | null>(selectedToken);
  // APP-URL-ROUTING — the ONE writer for the workspace's ENTIRE URL: the query state (`open`,
  // `crit`, `nav`) and, when the gesture changes it, the view path. It takes a PATCH rather than a
  // single param because a gesture that changes several has to land as ONE history entry — two
  // `navigate` calls in one tick both build from the search as it stood before either committed, so
  // the second silently drops the first's write (and Back would undo half a move even if it didn't).
  // That drop is how a second writer, such as a raw `replaceState`, makes the Open menu bounce back to
  // the previous measure. There is no second writer, and nothing here may call `navigate` on its own.
  //
  // Built from `window.location`, not the router's copy: a push updates `window.location`
  // synchronously while `useLocation` waits for the router's commit, so this is the one read that is
  // correct even between a write and its render.
  const setParams = useCallback((patch: Record<string, string | null>,
    opts: { replace?: boolean; view?: MeasureView | "open" } = {}) => {
    const params = new URLSearchParams(window.location.search);
    for (const [k, v] of Object.entries(patch)) { if (v) params.set(k, v); else params.delete(k); }
    const qs = params.toString();
    const path = opts.view ? modulePath(SPECIFICATION_ID, opts.view) : window.location.pathname;
    navigate(`${path}${qs ? `?${qs}` : ""}`, { replace: opts.replace ?? false });
  }, [navigate]);
  const setView = useCallback((v: MeasureView) => setParams({}, { view: v }), [setParams]);
  // APP-PANE-TABS — the Specification tab returns to the view the reader last had in it: the document or its CQL.
  const lastSpecView = useRef<"define" | "cql">(view === "cql" ? "cql" : "define");
  useEffect(() => { if (view !== "analytics") lastSpecView.current = view; }, [view]);
  const setTab = useCallback((t: ViewTab) => setView(t === "analytics" ? "analytics" : lastSpecView.current),
    [setView]);
  const setSelected = useCallback((sel: Selection | null) => {
    const name = sel ? selectionToken(sel) : null;
    selfSelected.current = name;
    setParams({ crit: name });
  }, [setParams]);
  // EXPLORER-TOP-BAR / APP-URL-ROUTING — open an artifact: ONE history write carrying the id, the
  // cleared criterion (the selection in place may name a define the new artifact does not have — and clearing
  // it AT THE WRITE is what lets Back keep the criterion of the entry it returns to), and, when the
  // gesture implies one, the view. Everything per-artifact — the workspace state, the last-opened
  // record, the dependency reset — follows from the URL this writes.
  const openArtifact = useCallback((id: string, opts: { replace?: boolean; view?: MeasureView } = {},
                                    at?: string | null) => {
    selfSelected.current = null;
    setParams({ open: id, crit: null, ...(at !== undefined ? { at } : {}) }, opts);
  }, [setParams]);

  // SPEC-NAV-COMPOSITION — which arrangement the left pane is in. It lives in the URL for the same
  // reason `?crit=` does: a pasted address has to reproduce what the sender was looking at.
  //
  // `?pop=` is not read. Composition draws every population at once, so there is no root to
  // address; a link carrying one is simply ignored.
  const navTab = useMemo(
    () => parseNavTab(new URLSearchParams(location.search).get("nav")), [location.search]);
  // The OFFLINE state: `static` reads the spec. The real targets are the environments
  // (`runEnvironment`) below.
  // Restore from localStorage so the last selection survives a page reload.
  const stored = useRef(loadCompute());
  const linkedMode = useRef(modeFromUrl());
  const [mode, setMode] = useState<ExecMode>(linkedMode.current ?? stored.current.mode ?? "static");
  // APP-COMPUTE-TARGET — a fixed literal; the warehouse is the choice that varies.
  const compute: ComputeTarget = "serverless";
  // APP-COMPUTE-TARGET — the SQL warehouse a run and every result read use, remembered per user. null
  // is the deployment's WAREHOUSE_ID. A chosen warehouse the user cannot use fails; nothing falls back.
  const [warehouseId, setWarehouseId] = useState<string | null>(stored.current.warehouseId ?? null);
  const [warehouses, setWarehouses] = useState<WarehouseRecord[]>([]);
  const [defaultWarehouseId, setDefaultWarehouseId] = useState<string | null>(null);
  const [warehouseError, setWarehouseError] = useState<string | null>(null);
  const chosenWarehouse = warehouseId ?? undefined;
  // APP-UPDATE-MODE — Automatic is the default. Automatic computes missing results after an open, or CQL,
  // source, period or warehouse changes that find no results; it does not detect source-data changes,
  // which need Refresh.
  const [updateMode, setUpdateMode] = useState<UpdateMode>("live");
  // DOC-ENVIRONMENT-PICKER — the environments the picker offers and the one the Explorer runs in: the picked one,
  // else the default once the list is read. `runEnvironment` is it while it computes, and null for None.
  // API-driven (APP-NO-UI-MOCK).
  const [environments, setEnvironments] = useState<EnvironmentRecord[]>([]);
  const [environmentError, setEnvironmentError] = useState<string | null>(null);
  // Whether the environment list has been read, so the status says "looking" rather than "No environment"
  // while it is still on its way.
  const [environmentsRead, setEnvironmentsRead] = useState(false);
  const [environment, setEnvironment] = useState<string | null>(urlEnv);
  // APP-UPDATE-MODE — the environment computes on open, so its figures show. None turns it off.
  const [computing, setComputing] = useState(true);
  const runEnvironment = computing ? environment : null;
  const computed = runEnvironment !== null;
  // PIPE-MEASUREMENT-PERIOD — the selected measurement period year, dialled in the toolbar's parameter
  // bar (EXPLORER-TOP-BAR); the selected year is passed to compile_pipeline as "Measurement Period" so the
  // SQL is baked with the correct period literals. Sticky with the rest of the compute selection:
  // a stored year the menu doesn't offer reverts to the current one.
  const [periodYear, setPeriodYear] = useState(() => {
    const offered = periodYears();
    const saved = stored.current.periodYear;
    return saved !== undefined && offered.includes(saved) ? saved : offered[0]!;
  });
  const periodStart = `${periodYear}-01-01`;
  const periodEnd = `${periodYear}-12-31`;
  // APP-DATA-PROFILE — the evaluation a define's profile is a fact ABOUT, resolved ONCE. Both surfaces
  // that render a profile read this same object: the inspector pane, and the reference lens inside the
  // Specification, which renders the inspector's own tabs (`SPEC-REF-LENS`). Memoised rather than written
  // as a literal at each of the two call sites — an object rebuilt every render is a new identity every
  // render, which would re-run the lens context's memo continuously, and two literals are two places for
  // the period to be forgotten from.
  // RUN-CLIENT-RESULT-SETS — `draft` labels the last run's complete selection; every figure on the page reads that
  // selection's results.
  const draft = run?.draft || undefined;
  const profileScope = useMemo<ProfileScope | null>(() => (
    runEnvironment && draft && run?.resultSet
      ? { environment: runEnvironment, periodStart, periodEnd, draft, resultSet: run.resultSet,
          warehouseId: chosenWarehouse } : null
  ), [runEnvironment, periodStart, periodEnd, draft, run?.resultSet, chosenWarehouse]);
  // APP-EXEC-PARAMS — the execution parameters this run is compiled with. The measurement period is
  // the only one the app has a source for today; the rest belong to the measure package the compiler
  // emits (a measure declares its own parameters), so they join this list when that data is wired — the
  // parameter bar needs no change to show them.
  const execParams = useMemo(() => [periodParam(periodYear, setPeriodYear)], [periodYear]);
  const token = useRef(0);
  const busy = useRef(false);
  // APP-RUN-STOP — this tab's run in progress: the key the server stops it by, and its stream's abort.
  const active = useRef<{ stopKey: string; abort: AbortController } | null>(null);
  const stopActive = useCallback(() => {
    const was = active.current;
    if (!was) return;
    active.current = null;
    busy.current = false;
    was.abort.abort();
    stopRun(was.stopKey).catch((e) => console.warn("The run could not be stopped", e));
  }, []);
  useEffect(() => stopActive, [stopActive]);
  useEffect(() => {
    fetchEnvironments().then((list) => {
      setEnvironments(list); setEnvironmentError(null); setEnvironmentsRead(true);
      // APP-EXPLORER-URL — an environment the link names but the reader can't see fails, naming the ones they can.
      if (urlEnv && !list.some((e) => e.name === urlEnv)) {
        setLinkError(`This link opens the environment ${urlEnv}, which you can't see. You can see: `
          + (list.map((e) => e.name).join(", ") || "none") + ".");
        return;
      }
      // DOC-ENVIRONMENT-PICKER — the default is preselected.
      setEnvironment((picked) => picked ?? list.find((e) => e.default)?.name ?? null);
    }).catch((e) => { setEnvironmentError(e instanceof Error ? e.message : String(e)); setEnvironmentsRead(true); });
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { setCurrentEnvironment(environment); }, [environment]);
  // A URL whose `env` changes under the page (Back, a pasted address) moves the page to it.
  useEffect(() => {
    if (urlEnv && urlEnv !== environment) { setEnvironment(urlEnv); setComputing(true); }
  }, [urlEnv]); // eslint-disable-line react-hooks/exhaustive-deps
  // KNOWLEDGE-LINK-IDENTIFIER — the version an unversioned `?open=` opens, at the location and in the environment.
  const linkKey = `${unversioned ?? ""}\0${openAt ?? ""}\0${environment ?? ""}`;
  useEffect(() => {
    if (!unversioned) return;
    let live = true;
    fetchCurrentVersion(unversioned, openAt)
      .then((version) => { if (live) { setLinked({ key: linkKey, id: `${unversioned}@${version}` }); setLinkError(null); } })
      .catch((e) => { if (live) setLinkError(e instanceof Error ? e.message : String(e)); });
    return () => { live = false; };
  }, [linkKey]); // eslint-disable-line react-hooks/exhaustive-deps
  const selectedId = unversioned ? (linked?.key === linkKey ? linked.id : "") : (urlOpen ?? "");

  // Whatever `?open=` says — however it got there: the Open menu, a deep link, a pasted address,
  // Back — is what is open, so the per-artifact side state follows it from ONE place. The dependency
  // view is scoped to the artifact that included it, and the last-opened record is how the next
  // session finds its way back (`pickDefault`).
  useEffect(() => {
    if (selectedId) localStorage.setItem(LAST_MEASURE_KEY, selectedId);
  }, [selectedId]);

  useEffect(() => {
    fetchWarehouses().then((list) => {
      setWarehouses(list.warehouses); setDefaultWarehouseId(list.default); setWarehouseError(null);
    }).catch((e) => setWarehouseError(e instanceof Error ? e.message : String(e)));
  }, []);
  // Persist every change so the next page load restores the last selection.
  useEffect(() => { saveCompute({ mode, compute, periodYear, warehouseId }); },
    [mode, compute, periodYear, warehouseId]);

  // APP-EXPLORER-URL — a link's `mode` is applied once, then dropped from the address, so the address bar says what
  // the reader is looking at rather than how they arrived.
  // Once: `setParams` changes identity with the router, and a second drop would be a navigation for nothing.
  const modeDropped = useRef(false);
  useEffect(() => {
    if (!linkedMode.current || modeDropped.current) return;
    modeDropped.current = true;
    setParams({ mode: null }, { replace: true });
  }, [setParams]);

  // Registry-backed definitions — the registry is the single source of truth (no mock fallback).
  // Only override the selected id when there is no current selection or it is absent from the new
  // definitions (stale/removed); an explicit user or deep-link selection always wins.
  //
  // KNOWLEDGE-FAIL-LOUD — a failed fetch is NOT an empty catalogue. An empty list from an unreachable
  // store would read as "No measures found" and send the reader to Settings to fix a configuration
  // that is not wrong. The error is surfaced on the FIRST failure (retries continue underneath) so a
  // real outage reads as an outage.
  const [loadError, setLoadError] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    let retries = 0;
    function load() {
      fetchDefinitions(openAt).then((d) => {
        if (!live) return;
        setLoaded(true);
        setLoadError(null);
        setDefinitions(d);
        // Adopt the URL's artifact when it names a real one; otherwise land on the default — as a
        // REPLACE, since nobody chose the stale/absent id this corrects.
        const open = new URLSearchParams(window.location.search).get("open");
        // An unversioned `?open=` is the link's to resolve (KNOWLEDGE-LINK-IDENTIFIER), never replaced by a default.
        if (open && !open.includes("@")) return;
        if (!open || !d.some((x) => x.id === open)) openArtifact(pickDefault(d), { replace: true });
      }).catch((e) => {
        if (!live) return;
        setLoadError(e instanceof Error ? e.message : String(e));
        // Backend may not be ready yet (proxy ETIMEDOUT on cold start) — retry a few times.
        if (retries < 5) { retries++; setTimeout(load, 1500); }
        else setLoaded(true);
      });
    }
    load();
    return () => { live = false; };
  }, [openArtifact, openAt]); // reloads when the location changes

  // An unversioned link opens exactly the version it resolved to, or nothing while it resolves; never another.
  const definition = useMemo(
    () => unversioned ? definitions.find((d) => d.id === selectedId) ?? null
      : definitions.find((d) => d.id === selectedId) ?? definitions[0] ?? null,
    [definitions, selectedId, unversioned],
  );
  // RUN-ADDRESS-LOCATION — where the open library is read, and so where its includes resolve first. Every read,
  // compile and run below carries it, so all of them describe the same copy.
  const libLocation = definition?.location ?? null;
  // Which library a compile belongs to, so one library's compile never renders another's.
  const libKey = `${libLocation ?? ""}\0${definition?.id ?? ""}`;

  // PERF-DISCOVER-LIGHTWEIGHT — the discover endpoint omits CQL source; lazy-load it
  // from /api/explorer/libraries/{name}/{version}/source when a definition is selected. While the
  // fetch is in-flight, `source` is empty and the UI shows a loading state. If the fetch
  // fails, the error is surfaced — never silently fall back to a generated stub.
  const [loadedSource, setLoadedSource] = useState<string | null>(null);
  const [sourceLoading, setSourceLoading] = useState(false);
  const [sourceError, setSourceError] = useState<string | null>(null);
  useEffect(() => {
    if (!definition) { setLoadedSource(null); setSourceError(null); return; }
    if (definition.source !== undefined && definition.source.trim() !== "") {
      setLoadedSource(definition.source);
      setSourceError(null);
      return;
    }
    setLoadedSource(null);
    setSourceError(null);
    setSourceLoading(true);
    const { name, version } = definition;
    if (!name || !version) { setSourceLoading(false); return; }
    let live = true;
    fetchLibrarySource(name, version, definition.location)
      .then((s) => { if (live) { setLoadedSource(s); setSourceError(null); } })
      .catch((e) => { if (live) setSourceError(`Failed to load source: ${e instanceof Error ? e.message : e}`); })
      .finally(() => { if (live) setSourceLoading(false); });
    return () => { live = false; };
  }, [definition?.id, libLocation]); // eslint-disable-line react-hooks/exhaustive-deps
  // APP-READ-ONLY — the CQL as read; nothing here changes it. Empty while loading or on error, never a
  // generated stub.
  const source = loadedSource ?? "";

  // DOC-ENVIRONMENT-PICKER — run in the picked environment, by its name; the backend binds its
  // published views.
  // RUN-CLIENT-REQUEST-REOPEN — the calculation whose results were last looked up or shown, so a finished
  // run is not followed by a redundant reopen of what it just returned.
  const scopeKey = `${libLocation ?? ""}\0${definition?.id ?? ""}\0${source}\0${runEnvironment ?? ""}\0${periodStart}\0${periodEnd}\0${warehouseId ?? ""}\0${updateMode}`;
  const currentKey = useRef(scopeKey);
  currentKey.current = scopeKey;
  const lookedUp = useRef<string | null>(null);
  // APP-UPDATE-MODE — "Calculation changed since last run": the last results shown were for this measure,
  // environment and period, but other CQL. `shownNow` is this render's calculation, read through a ref so
  // the memoized callbacks below never record a stale one.
  type Shown = { id: string; environment: string; period: string; source: string };
  const shownNow = useRef<Shown | null>(null);
  shownNow.current = definition && runEnvironment
    ? { id: definition.id, environment: runEnvironment, period: `${periodStart}/${periodEnd}`, source } : null;
  const shownFor = useRef<Shown | null>(null);
  // APP-RUN-LOG — each caller names its action; Refresh recomputes, Automatic computes only what is missing.
  const doRunSource = useCallback((src: string, inEnvironment: string, trigger: RunTrigger) => {
    const recompute = trigger === "refresh";
    if (!src.trim() || busy.current) return;
    busy.current = true;
    const my = ++token.current;
    const mine = { stopKey: crypto.randomUUID(), abort: new AbortController() };
    active.current = mine;
    setRunStage({ stage: "connecting", message: "Starting…" });
    setRunError(null);
    runMeasureStreaming(src, { environment: inEnvironment, periodStart, periodEnd, recompute, trigger,
                               warehouseId: chosenWarehouse, location: libLocation,
                               stopKey: mine.stopKey, signal: mine.abort.signal }, (stage) => {
      if (my !== token.current) return;
      setRunStage(stage);
    }).then((r) => {
      if (my !== token.current) return;
      if (r.ok) { setRun(r); setRunError(null); lookedUp.current = currentKey.current; shownFor.current = shownNow.current; }
      else { setRunError(r.error || (r.diagnostics ?? []).join("; ") || "run failed"); }
    }).catch((e) => {
      if (my !== token.current) return;
      setRunError(e instanceof Error ? e.message : "backend unreachable");
    }).finally(() => {
      // APP-RUN-STOP — a run stopped by a scope change has already released the tab; leave the next run's state.
      if (active.current !== mine) return;
      active.current = null;
      busy.current = false;
      setRunStage(null);
    });
  }, [periodStart, periodEnd, chosenWarehouse, libLocation]); // eslint-disable-line react-hooks/exhaustive-deps

  // RUN-CLIENT-RESULT-SETS — another scope must not display this selection's figures. A different
  // warehouse re-reads them, so a warehouse the user cannot use fails visibly (APP-COMPUTE-TARGET).
  // APP-RUN-STOP — a run still going for the scope left is stopped, and the page shows the new scope at once.
  useEffect(() => {
    ++token.current;
    stopActive();
    setRunStage(null);
    setRun(null);
    setRunError(null);
  }, [source, runEnvironment, periodStart, periodEnd, definition?.id, warehouseId, libLocation]);

  const [lookup, setLookup] = useState<"checking" | "not-computed" | "changed" | null>(null);

  // RUN-CLIENT-REQUEST-REOPEN — a figure read found the shown selection no longer standing: a refresh in another tab,
  // or in a view since left, replaced its results or is replacing them now (`stale-selection.ts`). Look the
  // calculation up again, once, for its current selection. A selection that is still stale after that shows the
  // server's reason instead of being reopened over and over. This tab's own run shows its new selection when it
  // finishes, so a report while it runs changes nothing, and so does a late one about a selection no longer shown.
  const runShown = useRef(run);
  runShown.current = run;
  const reopenedFrom = useRef(new Set<string>());
  const reopening = useRef(false);
  const [reopenTick, setReopenTick] = useState(0);
  useEffect(() => onStaleSelection((selection, reason) => {
    if (busy.current || reopening.current || runShown.current?.resultSet?.selection_id !== selection) return;
    if (reopenedFrom.current.has(selection)) { setRunError(reason); return; }
    reopenedFrom.current.add(selection);
    reopening.current = true;
    ++token.current;
    setRun(null);
    lookedUp.current = null;
    setReopenTick((n) => n + 1);
  }), []);

  // RUN-CLIENT-REQUEST-REOPEN — opening a measure, or changing its CQL, data source, period or warehouse,
  // opens the user's own results for exactly that calculation, read-only. It never computes. Results
  // are always private: there is no published-results lookup (RUN-CLIENT-PUBLISHED).
  // A miss is "Not computed"; in Automatic it then runs Compute missing, in Manual it does not.
  useEffect(() => {
    if (!definition || !runEnvironment || !source) {
      setLookup(null); lookedUp.current = null; reopening.current = false; return;
    }
    if (running || busy.current || lookedUp.current === scopeKey) return;
    lookedUp.current = scopeKey;
    const my = ++token.current;
    setLookup("checking");
    reopenResults(source, { environment: runEnvironment, periodStart, periodEnd, warehouseId: chosenWarehouse,
                            location: libLocation })
      .then((r) => {
        if (my !== token.current) return;
        if (r.found) {
          setRun(r.result); setRunError(null); setLookup(null); shownFor.current = shownNow.current;
          return;
        }
        const prev = shownFor.current;
        setLookup(prev && prev.id === definition.id && prev.environment === runEnvironment
          && prev.period === `${periodStart}/${periodEnd}` && prev.source !== source ? "changed" : "not-computed");
        if (updateMode === "live") doRunSource(source, runEnvironment, "automatic");
      })
      .catch((e) => {
        if (my !== token.current) return;
        setLookup(null);
        setRunError(e instanceof Error ? e.message : String(e));
      })
      .finally(() => { reopening.current = false; });
  }, [scopeKey, running, reopenTick]); // eslint-disable-line react-hooks/exhaustive-deps

  // APP-UPDATE-MODE — why the page shows what it shows; never a bare "Idle".
  const tasks = runStage?.tasks ?? [];
  const runStatus: RunStatus = !runEnvironment
    ? (computing && !environmentsRead ? { kind: "checking" } : { kind: "no-environment", error: environmentError ?? undefined })
    : running ? (tasks.length
      ? { kind: "running", total: tasks.length,
          done: tasks.filter((t) => ["completed", "skipped", "failed"].includes(t.status)).length }
      : { kind: "running" })
    : runError ? { kind: "failed" }
    : run ? { kind: "shown", computedAt: run.computedAt }
    // Until this calculation has been looked up (source still loading, or the lookup not yet started),
    // nothing is known: "Not computed" here would be a claim made before asking.
    : lookup === "checking" || (!source && !sourceError) || lookedUp.current !== scopeKey ? { kind: "checking" }
    : lookup === "changed" ? { kind: "changed" }
    : { kind: "not-computed" };
  // APP-EXECUTION-PILL — the status label: the step while running, else the run status. Only shown results
  // and a failure take a colour; every other status is a fact about nothing shown.
  const statusWhen = runStatusWhen(runStatus);
  const execStatus: ExecStatus = running ? { tone: "running", head: "Running", text: stageLabel(runStage ?? null) }
    : statusWhen ? { tone: "good", head: runStatusText(runStatus), text: statusWhen }
    : { tone: runStatus.kind === "failed" ? "failed" : "none", text: runStatusText(runStatus) };

  // Compile status is part of READING the doc (APP-MEASURE-DOC) — refresh it on every source change,
  // regardless of Live; clear any prior run so a new artifact never shows the previous one's numbers.
  // Criterion is cleared where the artifact SWITCHES — `openArtifact` patches `crit: null` into the
  // same history write as `open`.
  useEffect(() => {
    if (!source) return;
    setRun(null);
    setCompiling(true);
    let current = true;
    // APP-SPEC-MODEL — compile the include closure too: the Define view derives its whole model
    // from ELM, so the includes must arrive compiled, not merely resolved.
    const settle = (result: TranslateResult) => {
      if (!current) return;
      setCompiled({ lib: libKey, source, result });
    };
    translate(source, [], { includeElm: true, location: libLocation }).then(settle).catch((e) => {
      if (!current) return;
      console.error("translate failed:", e);
      settle({ elm: "", diagnostics: [`Compile failed: ${e instanceof Error ? e.message : e}`], ok: false });
    }).finally(() => { if (current) setCompiling(false); });
    return () => { current = false; };
  }, [source, libLocation]); // eslint-disable-line react-hooks/exhaustive-deps

  // What the page renders: the open library's compile when it succeeded. CQL that does not compile leaves
  // no page, and its problems are a banner.
  const latest = compiled?.lib === libKey ? compiled : null;
  const page = latest?.result.ok ? latest : null;
  const trans = page?.result ?? null;
  const pageSource = page?.source ?? "";

  // SPEC-MEASURE-METADATA — the prose the measure's FHIR resource states, quoted and attributed: the
  // Overview's description, intent, rationale, recommendation and guidance, and the measure's scoring.
  // Prose only; the document's STRUCTURE is derived from the ELM below and this cannot move it. Read
  // again when the server's revision moves (`PERF-CLIENT-REVISION`).
  const revision = useRevision();
  // SPEC-MEASURE-METADATA — the measure's FHIR resource, as `/specification` serves it. What the page
  // reads is `overlay` below: this with the root library's tags applied, tag first (`withRootTags`).
  const [resourceOverlay, setOverlay] = useState<SpecificationOverlay | null>(null);
  useEffect(() => {
    if (!definition) { setOverlay(null); return; }
    const { name, version } = definition;
    if (!name || !version) return;
    let live = true;
    fetchSpecification(name, version, definition.location).then((o) => { if (live) setOverlay(o); })
      .catch(() => { if (live) setOverlay(null); });
    return () => { live = false; };
  }, [definition?.id, libLocation, revision]); // eslint-disable-line react-hooks/exhaustive-deps


  // RUN-CLIENT-RESULT-SETS — figures arrive from the run's complete selection. Ordinary runs reuse
  // matching completed results across sessions; no independent latest-result discovery is needed.

  // APP-CQL-AUTHORITATIVE — the authoritative define catalog from the compiler's ELM output.
  // This replaces regex-based CQL parsing as the source of truth for what defines exist; consumers
  // (MeasureNarrative, DefineNav) read it, and show "Waiting for source" until it exists.
  const elmInfo = useMemo(() => (trans?.ok && trans.elm ? parseElmDefines(trans.elm) : null), [trans]);

  // APP-LOGIC-VIEW — selecting in the NAV scrolls the Define view to the criterion and keeps it
  // selected; selecting IN the spec just toggles selection (no scroll — you're already there).
  // Selecting from the NAV — and, since SPEC-REF-LENS, following a reference inside the document —
  // scrolls to the section that renders the define. Highlighting it in the nav and leaving the reader
  // where they were is not "following a link".
  //
  // EVERY nav selection scrolls through the landing effect below, not from
  // here. Selection lives in the URL (`setSelected` → `navigate`), and a router update does not
  // commit in the click's own flush — so a scroll launched from this handler, on any frame timer,
  // RACES the commit that renders the selection and the reveals that expand what holds it
  // (`MeasureNarrative`): it measures the page before the expansion, and the expansion then moves its
  // destination out from under the smooth scroll. Clearing the stamp `setSelected` just wrote makes
  // the landing effect treat the token's arrival as something that must MOVE the page — and that
  // effect runs after the commit it is keyed on, so it always measures the expanded page. This is
  // also what makes the pane view-invariant for free: a row clicked under the CQL view lands the
  // same way, once the Specification has mounted — one scroll path, not two.
  //
  // RE-SELECTING the selected criterion is the one case with no commit to wait for: the URL is the
  // state and it is already there, so nothing downstream renders, reveals or lands. Scroll directly
  // over the page exactly as it stands.
  const selectFromNav = useCallback((sel: Selection) => {
    const token = selectionToken(sel);
    // APP-LOGIC-VIEW — in the Code view the nav stays in the Code view: the define is selected and its statement
    // scrolled to, in whichever library declares it.
    if (view === "cql") {
      selfSelected.current = null;
      if (token !== selectedToken) setParams({ crit: token });
      setCodeJump((j) => ({ target: sel.kind === "define" ? sel.name : null, n: j.n + 1 }));
      return;
    }
    if (token === selectedToken && view === "define") {
      requestAnimationFrame(() => scrollToCrit(token));
      return;
    }
    selfSelected.current = null;
    // The criterion and, from another view, the view itself: ONE write (`setParams`) — as two they
    // would race and Back would undo half the move.
    setParams({ crit: token }, { view: view !== "define" ? "define" : undefined });
  }, [selectedToken, view, setParams]);

  // APP-URL-ROUTING — land the reader on a document HEADING from the nav, from any view.
  //
  // The nav's anchor targets come through here: Overview anchors, Terminology's two rows, the notices
  // rows and a read group's resource. The heading only exists while the Specification is mounted, so
  // the scroll has to wait for it when the pane is on another view.
  const pendingAnchor = useRef<string | null>(null);
  const landOnAnchor = useCallback((domId: string) => {
    if (view === "define") { document.getElementById(domId)?.scrollIntoView({ behavior: "smooth", block: "start" }); return; }
    // APP-LOGIC-VIEW — a heading has no statement in the Code view; it lands on the open library's header, where the
    // Overview's tags live.
    if (view === "cql") { setCodeJump((j) => ({ target: null, n: j.n + 1 })); return; }
    pendingAnchor.current = domId;
    setView("define");
  }, [view, setView]);
  const selectInSpec = useCallback((sel: Selection) => (
    setSelected(selectionToken(sel) === selectedToken ? null : sel)
  ), [setSelected, selectedToken]);
  // A cell "Run": select it and ensure the doc is computed so its inline figure
  // appears. Per-define isolated runs are future work (needs a define-scoped run).
  const runCell = useCallback((name: string) => {
    setSelected({ kind: "define", name });
    scrollToCrit(name);
  }, [setSelected]);


  // Clear stale run results when the definition or data source changes. In Live mode, the
  // auto-kick-off effect will immediately start a fresh run after this clears.
  useEffect(() => {
    setRun(null); setRunError(null);
  }, [source, runEnvironment]);


  // APP-SPEC-MODEL — the include closure arrives COMPILED on the translate result, so there are no
  // per-include source fetches and no source scan: each include is a parsed ELM catalog plus its CQL
  // (needed only to resolve statement locators to text).
  const compiledIncludes = useMemo(() => {
    const out: { info: ElmLibraryInfo; elm: unknown; source: string }[] = [];
    const failed: { name: string }[] = [];
    for (const inc of trans?.includes ?? []) {
      const info = inc.elm ? parseElmDefines(inc.elm) : null;
      if (!info || !inc.elm) { failed.push({ name: inc.name }); continue; }
      out.push({ info, elm: JSON.parse(inc.elm), source: inc.source });
    }
    return { ok: out, failed };
  }, [trans]);
  // SPEC-DATA-REQUIREMENTS — `Library.dataRequirement` for the WHOLE CLOSURE, keyed by library.
  //
  // ENRICHMENT ONLY. What is read, and by which define, is derived from the ELM (`specRetrieves.ts`);
  // the published resource supplies `mustSupport`, the element paths the logic touches, which nothing
  // else knows. Per library because the resource is per library — and the closure, not just the root,
  // because the root's copy stops at its own defines: a root that reads an encounter only through a
  // helper library carries no row for it, though the measure plainly reads it.
  //
  // A library whose ingested resource has none still contributes its reads; only the mustSupport
  // column is empty. Some ingested copies genuinely lack it (one version of a helper library may ship
  // the resource while another does not), so this must degrade rather than fail.
  const [dataReqs, setDataReqs] = useState<Map<string, DataRequirement[]>>(new Map());
  // KNOWLEDGE-FAIL-LOUD — a library whose read failed is named by its reason, never shown as reading nothing.
  const [dataReqsError, setDataReqsError] = useState<string | null>(null);
  useEffect(() => {
    const libraries = elmInfo ? [elmInfo.name, ...compiledIncludes.ok.map((i) => i.info.name)] : [];
    if (libraries.length === 0) { setDataReqs(new Map()); setDataReqsError(null); return; }
    let live = true;
    const versionOf = (name: string) =>
      name === elmInfo?.name ? elmInfo.version
        : compiledIncludes.ok.find((i) => i.info.name === name)?.info.version ?? "";
    // Each library settles on its own: one failed read must not discard the others' rows.
    void Promise.all(libraries.map(async (name) => {
      const version = versionOf(name);
      if (!version) return { name, requirements: [] as DataRequirement[], error: null };
      try {
        return { name, requirements: await fetchDataRequirements(name, version, libLocation), error: null };
      } catch (e) {
        return { name, requirements: [] as DataRequirement[], error: e instanceof Error ? e.message : String(e) };
      }
    })).then((settled) => {
      if (!live) return;
      setDataReqs(new Map(settled.map((r) => [r.name, r.requirements] as const)));
      setDataReqsError(settled.map((r) => r.error).find((e) => e !== null) ?? null);
    });
    return () => { live = false; };
  }, [elmInfo, compiledIncludes, libLocation]); // eslint-disable-line react-hooks/exhaustive-deps


  // APP-LOGIC-VIEW — the Code view's libraries: the open one with its compile state, then every include.
  const codeLibs = useMemo(() => definition ? codeLibraries({
    name: definition.name, version: definition.version, source, location: definition.location,
    status: compiling ? "Compiling…" : latest?.result.ok ? "Compiles"
      : latest ? `${latest.result.diagnostics.length} problem${latest.result.diagnostics.length === 1 ? "" : "s"}` : undefined,
    diagnostics: latest && !latest.result.ok ? latest.result.diagnostics : undefined,
  }, trans?.includes ?? []) : [], [definition, source, compiling, latest, trans]);

  // The ONE model of what this specification contains. Built once here and handed to BOTH Define-view
  // surfaces, so the left nav and the Specification page can never disagree about which entries exist,
  // how overloads collapse, what is eliminated, or WHAT ORDER THEY COME IN. "Show eliminated defines"
  // and the catalogue's order are properties of the document (not of one pane), so their state lives
  // here and each is applied once (SPEC-SHARED-ORDER).
  const [showEliminated, setShowEliminated] = useState(false);
  // SPEC-SHARED-ORDER — `declared` is the CQL's own statement order: opening on anything else would
  // reorder the published document before the reader asked for it.
  const [defineSort, setDefineSort] = useState<SpecSortKey>("declared");
  // Per library: opening another resets them.
  useEffect(() => { setShowEliminated(false); setDefineSort("declared"); }, [libKey]);
  const specModel = useMemo<SpecModel | null>(() => {
    if (!elmInfo || !trans?.elm) return null;
    return buildSpecModel({
      root: { info: elmInfo, elm: JSON.parse(trans.elm), source: pageSource },
      includes: compiledIncludes.ok,
      unresolved: compiledIncludes.failed,
    });
  }, [elmInfo, trans, pageSource, compiledIncludes]);
  // Filtered, then ordered — ONE model, so everything derived below it (the page, the nav, the data
  // requirements) reads the same catalogue in the same order.
  const visibleSpec = useMemo(
    () => (specModel ? sortSpecModel(filterSpecModel(specModel, showEliminated), defineSort) : null),
    [specModel, showEliminated, defineSort],
  );

  // APP-PANE-STATE — normal / expanded / collapsed, per side pane. A preference, so localStorage
  // rather than the URL (`model.ts` records why).
  const [panes, setPanes] = useState<PaneState>(loadPanes);
  useEffect(() => { savePanes(panes); }, [panes]);
  const setPaneSize = useCallback((pane: keyof PaneState, size: PaneSize) => {
    setPanes((p) => ({ ...p, [pane]: size }));
  }, []);

  // SPEC-DOCUMENT — the derived Specification: populations decomposed into Concepts and Rules, with
  // everything shared hoisted into COMMON. Derived from the SAME model both surfaces render, so the
  // document and the nav still cannot disagree (APP-SPEC-MODEL). Built off the UNFILTERED model:
  // "show eliminated" governs the Definitions catalogue, and an eliminated define is by definition
  // unreachable from a population, so it can never appear in a derived section anyway.
  // SPEC-EXPLAIN-INPUTS — the server's resolved reference sets for this closure, as returned with the
  // ELM they were derived from. Empty until the compile lands, which is the same state `elmByLibrary` is
  // in, so nothing downstream needs a second "not ready yet".
  const referenceSets = useMemo(() => trans?.referenceSets ?? [], [trans]);
  // SPEC-NARRATIVE-NOTATION — every library's tags, parsed on the server from this compile's ELM.
  const narratives = useMemo(() => trans?.narratives ?? [], [trans]);
  // SPEC-NARRATIVE-TAGS — the root library's tags win over the resource's fields, field by field.
  const overlay = useMemo(
    () => withRootTags(resourceOverlay, narratives.find((n) => n.library === elmInfo?.name)),
    [resourceOverlay, narratives, elmInfo]);
  const elmByLibrary = useMemo(() => {
    const out = new Map<string, unknown>();
    if (elmInfo && trans?.elm) out.set(elmInfo.name, JSON.parse(trans.elm));
    for (const inc of compiledIncludes.ok) out.set(inc.info.name, inc.elm);
    return out;
  }, [elmInfo, trans, compiledIncludes]);
  // APP-GENIE-PANEL — the panel's open state. Not in the URL and not persisted: a conversation is a session,
  // not a place.
  const [genieOpen, setGenieOpen] = useState(false);

  /* APP-GENIE-PANEL — Control+` opens and closes the panel, the same toggle as the bar button, so the button's
   *  `aria-pressed` reports the keyboard's result too. */
  const toggleGenie = useCallback(() => setGenieOpen((open) => !open), []);
  useGenieShortcut(Boolean(definition), toggleGenie);

  // APP-GENIE-PANEL — what is open, as the context Genie One is told (`genieContext.ts`). Only a DEFINE is a
  // node the agent's tools can address, so a selected retrieve sends no define. The link is this page's own
  // address, which opens what is on screen (APP-EXPLORER-URL).
  const genieContext = useMemo<GenieContext>(() => ({
    environment: environment ?? undefined,
    library: definition?.name,
    version: definition?.version,
    title: definition?.title ?? undefined,
    location: libLocation ?? undefined,
    define: selected?.kind === "define" ? selected.name : undefined,
    periodStart, periodEnd,
    link: `${window.location.origin}${location.pathname}${location.search}`,
  }), [definition, selected, environment, libLocation, periodStart, periodEnd, location.pathname, location.search]);

  const specDoc = useMemo(
    () => (specModel ? buildSpecDocument(specModel, elmByLibrary, overlay, narratives) : null),
    [specModel, elmByLibrary, overlay, narratives],
  );

  // SPEC-DATA-REQUIREMENTS — every read the VISIBLE logic performs. Built from `visibleSpec`, so
  // ELIMINATION EXTENDS TO READS by construction: a define nothing reaches contributes no data
  // requirement, which is what keeps a helper library's hundreds of published rows out of a short table.
  //
  // THE READS ARE THE SERVER'S ANSWER (`SPEC-EXPLAIN-INPUTS`): `referenceSets` rides back on the
  // same `/api/explorer/translate` response as the ELM, so the model this renders and the reads resolved into it
  // describe one compilation. What happens here is the INVERSION into per-read-with-call-sites plus the
  // `mustSupport` join, neither of which is a fact about the CQL.
  const retrieves = useMemo(
    () => (visibleSpec ? buildRetrieves(visibleSpec, referenceSets, dataReqs) : []),
    [visibleSpec, referenceSets, dataReqs],
  );

  // SPEC-POPULATION-CASCADE — the cohort each define is counted among, from placement and the declared
  // scoring. One map for the request and the metric set, so a figure is named by the cohort it was
  // counted in.
  const metricCohorts = useMemo(
    () => buildMetricCohorts(specDoc, overlay?.scoring ?? null), [specDoc, overlay]);
  const metricDefines = useMemo(() => {
    if (!specModel) return [];
    // Every entry the document can render a figure for — populations and library entries alike, since
    // the nav shows the same figure as the section it points at (`APP-NAV-METRIC`).
    //
    // FUNCTIONS ARE EXCLUDED HERE, once, rather than filtered at each surface. A function has no figure
    // and never will: it is evaluated per call site with arguments, not once per subject, so there is no
    // population it counts (`SPEC-METRIC`). The page already knew this and rendered no metric for one;
    // the nav did not, so 52 `fn` rows carried subject counts for something that has no subjects. Not
    // asking for the figure is the fix — a filter on each surface is two chances to disagree.
    return [...specModel.populations, ...specModel.libraries.flatMap((l) => l.entries)]
      .filter((e) => e.kind !== "function")
      .map((e) => {
        const { allOf, noneOf } = cohortOf(metricCohorts, e.library, e.name);
        return { name: e.name, library: e.library, resultType: e.variants[0]?.returns ?? null,
                 cohort: { allOf, noneOf } };
      });
  }, [specModel, metricCohorts]);
  const flowGates = useMemo(
    () => buildFlowRequest(specDoc, overlay?.scoring ?? null), [specDoc, overlay]);
  // RUN-CLIENT-RESULT-SETS — every figure on the document arrives together from these exact pins.
  const resultLibrary = definition?.name, resultVersion = definition?.version;
  const derivations = useSelectionDerivations(
    resultLibrary && resultVersion && runEnvironment && draft && run?.resultSet ? {
      library: resultLibrary, version: resultVersion,
      scope: { environment: runEnvironment, periodStart, periodEnd, draft, resultSet: run.resultSet,
               warehouseId: chosenWarehouse },
      defines: metricDefines, gates: flowGates, scoring: overlay?.scoring ?? null,
    } : null);
  // APP-ERROR-DISMISS — the failed read the reader closed. The hook returns one object per settled read,
  // so comparing identity hides exactly that failure.
  const [dismissedDerivations, setDismissedDerivations] = useState<typeof derivations | null>(null);
  // APP-COMPUTE-ACTIVITY — the work is not over until the figures are on the page. After a run, and after
  // results reopen, the page reads its figures, so the pill keeps working until they arrive. It says
  // "Last Data Refresh" only once they have, and a failed read is a failed status, not a shown one.
  const loadingFigures = !running && derivations.loading;
  const pillStatus = figureStatus(execStatus, { running, loading: derivations.loading, error: derivations.error });
  // SPEC-EXPORT-PDF — the Specification prints opened, light, and under a file name of its own. The button waits
  // until the page holds the whole document and every figure the run will put on it.
  const printing = usePrintMode(view === "define" && definition && elmInfo
    ? printTitle(definition.name, elmInfo.version) : null);
  const exportDisabled: string | null = view !== "define" ? "in the document"
    : sourceLoading || compiling || !elmInfo ? "once the document is on the page"
    : running || loadingFigures || runStatus.kind === "checking" ? "once the figures are on the page"
    : null;
  const metrics = useMemo(
    () => buildMetricSet(derivations.metrics, overlay?.scoring ?? null, metricCohorts),
    [derivations.metrics, overlay, metricCohorts]);
  const flow = useMemo(() => buildFlow(computed ? derivations.flow : null), [derivations.flow, computed]);

  // The mode gates what the document DISPLAYS: with no data source the published specification reads on
  // its own, and every inline figure is ABSENT rather than each printing "not computed" — one statement
  // of absence (the compute pill's own gray dot) instead of one per element, forty to a page.
  const dispMetrics = computed ? metrics : null;
  const dispFunnel = useMemo(() => metricFunnel(dispMetrics), [dispMetrics]);
  // SPEC-REF-LENS, APP-ANALYTICS — a define named in Analytics opens the same lens the Specification opens. Its Open
  // verb reads the define in the Specification; its Pin scopes the inspector, which stays beside Analytics.
  const openInSpec = useCallback((sel: Selection) => setParams({ crit: selectionToken(sel), section: null },
                                                               { view: "define" }), [setParams]);
  const analyticsCtx = useMemo<InspectorContext | null>(() => (definition ? {
    definitionId: definition.id, spec: specModel, doc: specDoc, metrics: dispMetrics, live: computed,
    funnel: dispFunnel, scope: profileScope, onNavigate: openInSpec,
  } : null), [definition, specModel, specDoc, dispMetrics, computed, dispFunnel, profileScope, openInSpec]);
  const analyticsLens = useMemo<AnalyticsLens | null>(() => (analyticsCtx ? {
    ctx: analyticsCtx, selected, onSelect: (sel) => setSelected(sel),
    entry: (library, name) => {
      if (!visibleSpec) return null;
      return [...visibleSpec.populations, ...visibleSpec.libraries.flatMap((l) => l.entries)]
        .find((e) => e.library === library && e.name === name && e.kind !== "function") ?? null;
    },
  } : null), [analyticsCtx, selected, setSelected, visibleSpec]);
  // APP-ROLLING-WINDOWS — the windows run the source on screen, in the environment, period, warehouse and location
  // the page's own run uses.
  const sweepRun = useCallback((windows: number, step: "month" | "year", onFrame: (f: SweepFrame) => void) => sweepWindows(source, {
    environment: runEnvironment ?? environment ?? undefined, periodStart, periodEnd, warehouseId: chosenWarehouse,
    location: libLocation, windows, step, scoring: overlay?.scoring ?? null,
  }, onFrame), [source, runEnvironment, environment, periodStart, periodEnd, chosenWarehouse, libLocation, overlay?.scoring]);


  // SPEC-DERIVED-APPENDIX — the terminology the VISIBLE logic names. Built from `visibleSpec`, so
  // elimination reaches terminology by the same rule it reaches defines and reads.
  const namedTerminology = useMemo(() => {
    // SHOW ELIMINATED reveals everything the document holds back — and terminology is held back for
    // TWO different reasons, only one of which is elimination. A value set referenced only by an
    // unreachable define is hidden by reachability. One a helper library DECLARES and nothing references
    // — its define reads a Patient element, not the value set — is never hidden by a reachability rule.
    //
    // Filtering on reference alone made the toggle reveal the first kind and not the second, which
    // reads as the toggle being broken: the reader asked to see what was hidden and something stayed
    // hidden. On, the filter is every DECLARATION; off, it is what live logic names.
    if (showEliminated && specDoc) {
      return {
        valueSets: new Set(specDoc.appendix.valuesets.map((v) => `${v.library}::${v.name}`)),
        codes: new Set(specDoc.appendix.codes.map((c) => `${c.library}::${c.name}`)),
      };
    }
    return visibleSpec ? referencedTerminology(visibleSpec, referenceSets)
      : { valueSets: new Set<string>(), codes: new Set<string>() };
  }, [showEliminated, specDoc, visibleSpec, referenceSets]);

  // The nav's section INVENTORIES, derived here rather than inside the pane so the pane takes two
  // computed objects instead of the whole overlay. Both are contracts with the page: a nav row must
  // never scroll nowhere, and must never carry a different number from the heading it scrolls to.
  // SPEC-HOW-TO-READ-LAST — "How to read this document" has a row only when its section renders: the
  // authored field, or the scoring block the declared scoring states (`specScoring.ts`).
  const overviewSections = useMemo(() => ({
    intent: Boolean(overlay?.overview?.intent?.statement),
    rationale: Boolean(overlay?.overview?.intent?.clinicalRationale),
    recommendation: Boolean(overlay?.overview?.intent?.recommendation),
    scope: Boolean(overlay?.overview?.scope?.inScope || overlay?.overview?.scope?.nonGoals?.length),
    guidance: Boolean(overlay?.overview?.guidance),
    howToRead: Boolean(overlay?.overview?.howToRead || scoringMethodology(
      overlay?.scoring ?? null, (visibleSpec?.populations ?? []).map((p) => p.name))),
  }), [overlay, visibleSpec]);

  // SPEC-DERIVED-APPENDIX — the nav counts the DERIVED rows, the same ones the page renders.
  const appendixSections = useMemo(() => {
    if (!specDoc) return undefined;
    return {
      // Per RESOURCE, matching how the section is grouped — the nav points INTO the section, not
      // merely at it, so each row has to name a heading that exists.
      dataRequirements: [...retrieves.reduce((m, r) => m.set(r.type, (m.get(r.type) ?? 0) + 1),
        new Map<string, number>())].map(([type, count]) => ({ type, count })),
      // The COMPARED-AGAINST subset only: terminology that filters a read is stated with that read
      // under Data requirements, so counting it here too would double it in the nav. The full
      // registry, minus only what elimination removed.
      valuesets: specDoc.appendix.valuesets.filter(
        (v) => namedTerminology.valueSets.has(`${v.library}::${v.name}`)).length,
      codes: specDoc.appendix.codes.filter(
        (c) => namedTerminology.codes.has(`${c.library}::${c.name}`)).length,
      parameters: specDoc.appendix.parameters.length,
      // A row exists exactly when the licence section carries the heading it scrolls to.
      notices: [
        ...(overlay?.citations?.length ? [{ id: "mw-app-refs", label: "References" }] : []),
        ...(overlay?.copyright ? [{ id: "mw-app-copyright", label: "Copyright" }] : []),
        ...(overlay?.disclaimer ? [{ id: "mw-app-disclaimer", label: "Disclaimer" }] : []),
      ],
    };
  }, [specDoc, retrieves, namedTerminology, overlay]);

  // APP-URL-ROUTING — land the reader on a criterion: one arriving in the
  // URL from outside (a pasted address, Back), or one the nav selected (`selectFromNav` clears the
  // stamp so this fires). Placed after `specDoc` because it is the document's existence that decides
  // whether the section is in the DOM yet: a pasted address resolves only once the compile and the
  // overlay have landed, so the effect re-runs on `specDoc` rather than firing once into an empty
  // article. Running AFTER the commit it is keyed on is the point: the reveals that expand a collapsed
  // card, group or section for this selection are layout effects of that same commit, so the scroll a
  // frame later always measures the expanded page. Selection made IN the spec is skipped —
  // `selfSelected` matches then, and the reader is already there.
  useEffect(() => {
    if (view !== "define" || !specDoc) return;
    if (!selectedToken || selectedToken === selfSelected.current) return;
    selfSelected.current = selectedToken;
    const frame = requestAnimationFrame(() => scrollToCrit(selectedToken));
    return () => cancelAnimationFrame(frame);
  }, [selectedToken, view, specDoc]);

  // The same gate for a HEADING queued by `landOnAnchor` from another view — one frame after the
  // Specification mounts, or the query runs against an article that is not there yet.
  useEffect(() => {
    if (view !== "define" || !specDoc || !pendingAnchor.current) return;
    const id = pendingAnchor.current;
    pendingAnchor.current = null;
    const frame = requestAnimationFrame(
      () => document.getElementById(id)?.scrollIntoView({ behavior: "smooth", block: "start" }));
    return () => cancelAnimationFrame(frame);
  }, [view, specDoc]);


  // DOC-SCOPE-OPEN — the open scope is the location the catalog lists (`?at=`); its libraries are the catalog.
  const navScope = useMemo<NavScope | null>(() => (openAt && definition ? {
    at: openAt, libraries: definitions, openId: definition.id,
    onOpen: (id) => openArtifact(id, { view: "define" }),
  } : null), [openAt, definition, definitions, openArtifact]);
  // The compile of the open library failed.
  const broken = !compiling && latest && !latest.result.ok ? latest : null;
  const [dismissedCompile, setDismissedCompile] = useState<Compiled | null>(null);

  // Content to render in the body — the chrome and toolbar render unconditionally.
  // KNOWLEDGE-FAIL-LOUD — an outage and an empty catalogue are different states and say so. Only
  // a catalogue that really came back empty says which tag declares a knowledge source.
  // APP-HOME — the Open page replaces the workspace body on its own path, and wherever the location holds nothing.
  const showOpenPage = atOpenPage || !definitions.length;
  const bodyContent = linkError ? (
    <div style={{ flex: 1, display: "grid", placeItems: "center" }}>
      <div className="mw-empty" style={{ maxWidth: "52ch" }}>
        <p>This link can't be opened.</p>
        <p><span className="err">{linkError}</span></p>
      </div>
    </div>
  ) : loadError && !definitions.length ? (
    <div style={{ flex: 1, display: "grid", placeItems: "center" }}>
      <div className="mw-empty" style={{ maxWidth: "52ch" }}>
        <p>We're having trouble connecting. Refreshing your browser, or try again later.</p>
        <p><span className="err">{loadError}</span></p>
        {!loaded ? <p><Spinner /> Retrying…</p> : null}
      </div>
    </div>
  ) : !loaded ? (
    <div style={{ flex: 1, display: "grid", placeItems: "center" }}><PageWait>Loading measures…</PageWait></div>
  ) : showOpenPage ? (
    /* APP-HOME — the Open page: where the Open button goes, and the screen of a location that holds no library, so
       that state is not a dead end. It says itself what the location holds. */
    <OpenPage at={openAt} environment={environment} definitions={definitions} openId={definition?.id ?? null}
      onOpen={(at, id) => openArtifact(id, { view: "define" }, at)}
      onClose={definition ? () => setView("define") : undefined} />
  ) : unversioned && !definition ? (
    <div style={{ flex: 1, display: "grid", placeItems: "center" }}>
      <PageWait>Opening {unversioned}…</PageWait>
    </div>
  ) : null;

  return (
    <div className="mw" data-mw-theme={printing ? "light" : themeAttr(chrome.theme)}>
      <div className="mw-app">

        {/* EXPLORER-TOP-BAR — ONE bar, three zones. The left zone is the Open button and the breadcrumb
            (APP-HOME, APP-OPEN-PALETTE). The CENTRE is the same on both tabs: the Specification | Analytics switch, then
            the execution context, so a tab press moves nothing in it (APP-STABLE-LAYOUT). The right zone holds the
            module's own tools (`moduleTools`), then the app's own toggles, which the kit supplies. */}
        <TopBar {...chrome}
          moduleTools={definition && !showOpenPage && (<>
            {/* APP-LOGIC-VIEW, SPEC-CQL-FOLD-ALL, SPEC-EXPORT-PDF — the Specification tab's own tools, first in the
                right zone. They show on the Specification tab only. The zone is right-aligned, so hiding them on
                Analytics moves neither Genie, the app toggles, nor anything in the centre. */}
            {view !== "analytics" && (
              <div className="mw-view-tools" role="group" aria-label="View options">
                {/* APP-LOGIC-VIEW — the CQL toggle: pressed, the Specification tab shows the CQL source. The icon is
                    its only face, and its accessible name stays the same in both states (`aria-pressed` says which). */}
                <button className="mw-icon-btn" aria-pressed={view === "cql"} aria-label="CQL source"
                  title={view === "cql" ? "Show the document" : "Show the CQL source"}
                  onClick={() => setView(view === "cql" ? "define" : "cql")}>
                  <ShowCql size={16} aria-hidden="true" />
                </button>
                <CqlFoldButton fold={cqlFold.state.fold} onToggle={cqlFold.toggle} disabled={view !== "define"} />
                <ExportPdfButton disabledReason={exportDisabled} />
              </div>
            )}
            {/* APP-GENIE-PANEL — the panel's door. A toggle, so it shows its state (`aria-pressed`). `Genie`, Genie
                One's own mark, is the mark for what you can talk to. Rendered only with a measure open: the panel's
                context is the measure. */}
            <button className="mw-icon-btn" aria-pressed={genieOpen}
              aria-label="Genie" title="Ask Genie One about this measure"
              onClick={toggleGenie}>
              <Genie size={16} aria-hidden="true" />
            </button>
          </>)}
          crumb={
            /* APP-HOME, APP-OPEN-PALETTE — the Open button and the breadcrumb, on every screen, with or without a
               library open, so no state is a dead end. DOC-OPEN-SAVE — opening a library at a location sets the location. */
            <OpenControl definition={definition ?? null} definitions={definitions} at={openAt} environment={environment}
              onBack={() => setView("define")}
              onOpen={(at, id) => openArtifact(id, { view: "define" }, at)}
              onOpenPage={() => setParams({ crit: null }, { view: "open" })} onPage={showOpenPage} />
          }
          context={definition && !showOpenPage && <>
            {/* APP-PANE-TABS / APP-ANALYTICS — the measure's two tabs, Specification and Analytics, as one segmented
                control first in the bar's centre. In the bar it takes no height from the canvas and never moves. A
                segment drives `view`, so the URL is the state it shows (`APP-URL-ROUTING`). */}
            <div className="mw-view-switch"
              role="tablist" aria-label="Measure views" data-tabs={VIEW_TABS.length}
              onKeyDown={(e) => {
                // APG tabs: the arrow keys move between the tabs, wrapping, and select the one they land on.
                if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
                const at = VIEW_TABS.findIndex(([id]) => id === tabOf(view));
                const step = e.key === "ArrowRight" ? 1 : VIEW_TABS.length - 1;
                const next: ViewTab = VIEW_TABS[(at + step) % VIEW_TABS.length]![0];
                e.preventDefault();
                document.getElementById(`mw-view-tab-${next}`)?.focus();
                setTab(next);
              }}>
              {VIEW_TABS.map(([id, label]) => {
                const selected = id === tabOf(view);
                return (
                  <button key={id} id={`mw-view-tab-${id}`} role="tab" aria-selected={selected}
                    aria-controls="mw-view-panel" tabIndex={selected ? 0 : -1}
                    onClick={() => {
                      if (selected) return;
                      setTab(id);
                    }}>
                    {label}
                  </button>
                );
              })}
            </div>
            {/* APP-EXEC-PARAMS — the execution parameters, dialled in the bar. They scope every count,
                rate and funnel on the page, and a value a reader changes while reading is right here. */}
            <ExecParamBar params={execParams} />
            {/* APP-EXECUTION-PILL — Refresh, the run status and the menu of Environment, Compute (the SQL
                warehouse) and Automatic (APP-UPDATE-MODE). While running, the label names the step and the
                hairline shows how far it has got. While the figures load, the hairline sweeps (APP-COMPUTE-ACTIVITY). */}
            <ComputeMenu mode={mode} running={running || loadingFigures} compiling={compiling}
              progress={running && runStage ? stageProgress(runStage) : loadingFigures ? "indeterminate" : null}
              status={pillStatus}
              environments={environments} environment={runEnvironment}
              warehouses={warehouses} defaultWarehouseId={defaultWarehouseId} warehouseId={warehouseId}
              warehouseError={warehouseError}
              updateMode={updateMode}
              onModeChange={() => { setComputing(false); setMode("static"); }}
              onEnvironmentChange={(name) => {
                setEnvironment(name); setComputing(true);
                // APP-EXPLORER-URL — the URL names the environment unless it is the default, so the address bar is a
                // link that opens what is on screen.
                setParams({ env: environments.find((e) => e.default)?.name === name ? null : name }, { replace: true });
              }}
              onWarehouseChange={(id) => setWarehouseId(id === defaultWarehouseId ? null : id)}
              onUpdateModeChange={setUpdateMode}
              runDisabled={running || compiling || !source || !runEnvironment}
              onRefresh={() => { if (runEnvironment) doRunSource(source, runEnvironment, "refresh"); }} />
            {/* APP-STABLE-LAYOUT — nothing here depends on the tab, so a tab press never resizes the centre. */}
          </>} />

        {/* Loading / empty body — shown while definitions load or when none exist. */}
        {bodyContent}

        {/* definition-dependent content: error banner, body, inspector */}
        {definition && !showOpenPage ? <>
          {/* APP-ERROR-DISMISS — closing hides this failed read; a new one is a new object and shows. */}
          {derivations.error && derivations !== dismissedDerivations && (
            <ErrorBanner message={derivations.error} onDismiss={() => setDismissedDerivations(derivations)} />
          )}
          {/* The CQL does not compile, so there is no page to read; the CQL view lists the same problems. */}
          {broken && view === "define" && broken !== dismissedCompile && (
            <ErrorBanner message="The CQL does not compile."
              detail={broken.result.diagnostics.join("\n")} collapsible onDismiss={() => setDismissedCompile(broken)} />
          )}
          {/* Run error banner — subtle, dismissible, collapsible. Keyed by the error, so a new failure opens
              collapsed. */}
          {runError && (
            <ErrorBanner key={runError} message={runError.split("\n")[0]!}
              detail={runError.includes("\n") ? runError : null} collapsible onDismiss={() => setRunError(null)} />
          )}

          {/* body */}
          <div className="mw-body" data-nav={panes.nav} data-wb={panes.workbench}>
            {/* APP-ANALYTICS-NAV — the Define nav serves the Specification tab, document and CQL source alike. Analytics
                has its own tree of sections in the same pane, with the same size control. */}
            {view === "analytics" ? (
              <AnalyticsNav section={analyticsSection(new URLSearchParams(location.search).get("section"))}
                onSection={(sec) => setParams({ section: sec === "overview" ? null : sec }, { replace: true })}
                size={panes.nav} onSize={(s) => setPaneSize("nav", s)} />
            ) : <NavPane
              definition={definition} source={source}
              selected={selected} onSelectDefine={selectFromNav} onAnchor={landOnAnchor}
              specModel={specModel} visibleSpec={visibleSpec} specDoc={specDoc} retrieves={retrieves}
              overviewSections={overviewSections} appendixSections={appendixSections}
              metrics={dispMetrics}
              showEliminated={showEliminated} onShowEliminatedChange={setShowEliminated}
              defineSort={defineSort} onDefineSortChange={setDefineSort}
              navTab={navTab} onNavTab={(t) => setParams({ nav: t === "outline" ? null : t }, { replace: true })}
              size={panes.nav} onSize={(s) => setPaneSize("nav", s)}
              scope={navScope}
            />}

            <main className="mw-doc">
              <div id="mw-view-panel" role="tabpanel" aria-labelledby={`mw-view-tab-${tabOf(view)}`}
                className={"mw-doc-inner" + (view === "define" ? " read" : view === "cql" ? " code" : " analytics")}>
                {view === "define" ? (
                  sourceLoading ? (
                    <PageWait>Loading source…</PageWait>
                  ) : sourceError ? (
                    <div className="mw-empty"><span className="err">{sourceError}</span></div>
                  ) : elmInfo && visibleSpec && specDoc ? (
                    <PrintContext.Provider value={printing}>
                    <CqlFoldContext.Provider value={cqlFold.state}>
                    {/* SPEC-EXPORT-PDF — what the printed figures are from, on paper only. */}
                    {printing && (
                      <p className="mw-print-head">{printHeaderText({
                        name: definition.name, version: elmInfo.version,
                        environment: computed && run ? runEnvironment : null,
                        refreshedAt: computed && run ? runStatusWhen({ kind: "shown", computedAt: run.computedAt }) ?? null : null,
                        printedAt: new Date(),
                      })}</p>
                    )}
                    <MeasureNarrative definition={definition} metrics={dispMetrics} live={computed}
                      funnel={dispFunnel}
                      selected={selected} onSelect={selectInSpec} onNavigate={selectFromNav}
                      onRunCell={runCell}
                      results={computed ? (run?.results ?? null) : null}
                      spec={visibleSpec} elmInfo={elmInfo}
                      overlay={overlay} doc={specDoc}
                      retrieves={retrieves} dataRequirementsError={dataReqsError} namedTerminology={namedTerminology}
                      parameters={citableParams(execParams)}
                      /* SPEC-REF-LENS — the same scope the inspector pane resolves, so a define popped from
                         a sentence and the same define pinned in the pane profile one evaluation. */
                      profileScope={profileScope} />
                    </CqlFoldContext.Provider>
                    </PrintContext.Provider>
                  ) : compiling ? <PageWait>Compiling…</PageWait>
                  : <div className="mw-empty">{broken ? "The CQL does not compile." : "Waiting for source…"}</div>
                ) : view === "cql" ? (
                  /* APP-LOGIC-VIEW — the measure and every library it includes, on the Specification's surface. */
                  sourceLoading ? <PageWait>Loading source…</PageWait>
                  : sourceError ? <div className="mw-empty"><span className="err">{sourceError}</span></div>
                  : <CodeView libraries={codeLibs} selected={selected?.kind === "define" ? selected.name : null} jump={codeJump} />
                ) : view === "analytics" ? (
                  /* APP-ANALYTICS — the population through the measure, from this run's results. */
                  sourceLoading ? <PageWait>Loading source…</PageWait>
                  : sourceError ? <div className="mw-empty"><span className="err">{sourceError}</span></div>
                  : (
                    <AnalyticsView library={definition.name} version={definition.version}
                      unavailable={elmInfo && visibleSpec && specDoc ? null
                        : compiling ? "Compiling…" : broken ? "The CQL does not compile." : "Waiting for source…"}
                      scope={computed ? profileScope : null} scoring={overlay?.scoring ?? null}
                      environment={runEnvironment ?? environment} warehouseId={chosenWarehouse}
                      periodStart={periodStart} periodEnd={periodEnd} elmByLibrary={elmByLibrary}
                      model={visibleSpec} funnel={dispFunnel} readout={dispMetrics?.readout ?? null}
                      flow={computed ? derivations.flow : null} gates={flowGates}
                      retrieves={retrieves} valueSets={specDoc?.appendix.valuesets ?? []}
                      loading={derivations.loading} running={running}
                      section={analyticsSection(new URLSearchParams(location.search).get("section"))}
                      lens={analyticsLens} sweep={sweepRun} />
                  )
                ) : null}
              </div>
            </main>

            {/* APP-WORKBENCH — the right pane. Selection SCOPES it; it does not mirror the
                Specification, which already renders everything an inspector would have repeated. */}
            <Workbench definition={definition} spec={specModel} doc={specDoc}
              selected={selected} onSelect={setSelected} onNavigate={selectFromNav}
              retrieves={retrieves}
              metrics={dispMetrics} live={computed}
              scope={profileScope}
              funnel={dispFunnel}
              size={panes.workbench} onSize={(s) => setPaneSize("workbench", s)}
              referenceSets={referenceSets} />

            {/* APP-GENIE-PANEL — Genie One's View. A SIBLING of the three panes, out of flow at the right edge,
                so it overlays the inspector rather than resizing anything (`APP-STABLE-LAYOUT`). */}
            <GeniePanel open={genieOpen} onClose={() => setGenieOpen(false)} context={genieContext}
              theme={themeAttr(chrome.theme)
                ?? (window.matchMedia?.("(prefers-color-scheme: dark)").matches ? "dark" : "light")} />

          </div>
        </> : null}
      </div>
    </div>
  );
}
