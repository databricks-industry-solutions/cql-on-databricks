// APP-EXECUTION-PILL — the ONE execution control, a segmented control in the toolbar:
//   [ ▶ | ● status label  ▾ ]
// The PLAY button is Refresh. The status label says the run status, and while a run is going, its step and
// how far it has got (APP-COMPUTE-ACTIVITY). The label and the caret are the trigger of a short menu:
// ENVIRONMENT (a submenu of the environments the user can see), COMPUTE (a submenu of SQL warehouses) and
// the Automatic item. The trigger's tooltip names the environment, warehouse and update mode.
// APP-UPDATE-MODE / APP-COMPUTE-TARGET / DOC-ENVIRONMENT-PICKER.
//
// ONE ACT: Automatic covers compute-missing; Refresh is the one explicit act and recomputes everything. It
// sits outside the menu, so running and watching a run never cost opening it.
// Compute is a real choice: a measure runs as SQL on a warehouse, and the reader picks which warehouse.
//
// The execution PARAMETERS stay in the bar (`ExecParamBar`): they are changed while reading.

import { PillMenu, type PillProgress, type PillSection, type PillStatus } from "./PillMenu.tsx";
import { Play } from "@cql-databricks/ui-kit/icons.tsx";
import type { EnvironmentRecord, WarehouseRecord } from "../wire.ts";
import {
  AUTOMATIC, EXEC_MODES, execModeInfo, type ExecKind, type ExecMode, type UpdateMode,
} from "./model.ts";

function kindStatus(kind: ExecKind): PillStatus {
  return kind === "none" ? "none" : kind === "synthetic" ? "info" : "live";
}

/** APP-EXECUTION-PILL — what the status label says. `head`, when present, is a small eyebrow above `text`
 *  (for example "Last Data Refresh" over its time, or "Running" over the step). `tone` colours the dot. */
export interface ExecStatus {
  tone: "none" | "good" | "running" | "failed";
  head?: string;
  text: string;
}

/** APP-COMPUTE-ACTIVITY — the status once a run is over, given the page's figure reads. While they load, the
 *  work goes on; a failed read is a failed status. Otherwise it is the run's own status. */
export function figureStatus(status: ExecStatus, figures: { running: boolean; loading: boolean;
                             error: string | null }): ExecStatus {
  if (figures.running) return status;
  if (figures.loading) return { tone: "running", text: "Loading figures…" };
  if (figures.error) return { tone: "failed", text: "Figures failed to load" };
  return status;
}

/** APP-UPDATE-MODE — Refresh's tooltip. APP-VISUALIZER-URL: whoever opens a link runs it as themselves, and the
 *  act that runs says so. */
export const REFRESH_BLURB =
  "Recompute every define from the current data, as you: the figures come from the data you can read.";

/** DOC-ENVIRONMENT-PICKER — every environment the pill can select is live: tagged objects the user can see. */
const ENVIRONMENT_STATUS: PillStatus = "live";

/** DOC-ENVIRONMENT-PICKER — whether this environment is the default, and the rules its tags break, which a run in
 *  it would fail on (`CLIENT-ENVIRONMENT`). No subtitle is synthesized from the record's other fields. */
function environmentBlurb(r: EnvironmentRecord): string | undefined {
  const problems = r.problems?.length ? `Cannot be used: ${r.problems.join("; ")}` : "";
  return [r.default ? "Default" : "", problems].filter(Boolean).join(" · ") || undefined;
}

/** APP-COMPUTE-TARGET — a warehouse row's subtitle: its state, and whether it is the deployment's. */
function warehouseBlurb(w: WarehouseRecord, defaultId: string | null): string | undefined {
  const parts = [w.id === defaultId ? "Default" : "", w.state ? w.state.toLowerCase() : ""].filter(Boolean);
  return parts.length ? parts.join(" · ") : undefined;
}

export function ComputeMenu({ mode, running, compiling = false, progress = null, status, environments = [],
                             environment = null,
                             warehouses = [], defaultWarehouseId = null, warehouseId = null, warehouseError = null,
                             updateMode, runDisabled = false, onModeChange, onEnvironmentChange, onWarehouseChange,
                             onUpdateModeChange, onRefresh }: {
  mode: ExecMode;
  /** APP-COMPUTE-ACTIVITY — true while a run goes or its figures load: the hairline shows. */
  running: boolean;
  compiling?: boolean;
  /** APP-COMPUTE-ACTIVITY — 0–1 through the run, or `"indeterminate"`, for the trigger's hairline. Passed
   *  through untouched: the pill draws progress, it does not decide what progress means. */
  progress?: PillProgress | null;
  /** APP-UPDATE-MODE / APP-COMPUTE-ACTIVITY — the status label: the run status, or the step while running. */
  status: ExecStatus;
  /** DOC-ENVIRONMENT-PICKER — the environments the signed-in user can see (`GET /api/environments`). */
  environments?: EnvironmentRecord[];
  /** The environment runs are in; null while none is computing (None). */
  environment?: string | null;
  /** APP-COMPUTE-TARGET — the warehouses the signed-in user can see (`GET /api/visualizer/warehouses`). */
  warehouses?: WarehouseRecord[];
  defaultWarehouseId?: string | null;
  /** The chosen warehouse ID; null means the deployment default. */
  warehouseId?: string | null;
  /** Why the warehouse list is unavailable, shown in the Compute section. */
  warehouseError?: string | null;
  updateMode: UpdateMode;
  /** No environment, no CQL yet, or an operation already in flight. */
  runDisabled?: boolean;
  onModeChange: (m: ExecMode) => void;
  onEnvironmentChange?: (name: string) => void;
  onWarehouseChange?: (id: string) => void;
  onUpdateModeChange: (m: UpdateMode) => void;
  /** APP-UPDATE-MODE — Refresh: recompute with a computed_since cutoff (RUN-CLIENT-REFRESH-RESUME). */
  onRefresh?: () => void;
}) {
  const names = new Set(environments.map((r) => r.name));
  const modeOptions = EXEC_MODES.map((m) => ({ id: m.id, label: m.label, blurb: m.blurb, status: kindStatus(m.kind) }));
  const environmentOptions = environments.map((r) => ({ id: r.name, label: r.name, blurb: environmentBlurb(r),
                                                        status: ENVIRONMENT_STATUS }));
  const activeWarehouse = warehouseId ?? defaultWarehouseId;

  const sections: PillSection[] = [
    {
      kind: "submenu",
      label: "Environment",
      value: environment ?? mode,
      options: [...modeOptions, ...environmentOptions],
      onChange: (id) => (names.has(id) ? onEnvironmentChange?.(id) : onModeChange(id as ExecMode)),
    },
    {
      kind: "submenu",
      label: "Compute",
      value: activeWarehouse ?? "",
      options: warehouses.map((w) => ({ id: w.id, label: w.name ?? w.id, blurb: warehouseBlurb(w, defaultWarehouseId) })),
      onChange: (id) => onWarehouseChange?.(id),
      empty: warehouseError ? `SQL warehouses unavailable: ${warehouseError}` : "No SQL warehouses you can use.",
    },
    // APP-UPDATE-MODE — one checkable item. Unchecked is Manual: nothing runs until Refresh is pressed.
    {
      kind: "check",
      label: AUTOMATIC.label,
      blurb: AUTOMATIC.blurb,
      checked: updateMode === "live",
      onChange: (on) => onUpdateModeChange(on ? "live" : "paused"),
    },
  ];

  const processing = compiling || running;
  const engaged = mode !== "static" || environment !== null;
  const sourceLabel = environment;
  const warehouseLabel = activeWarehouse
    ? (warehouses.find((w) => w.id === activeWarehouse)?.name ?? activeWarehouse) : null;
  const updateLabel = updateMode === "live" ? "Automatic" : "Manual";
  const title = engaged
    ? [sourceLabel ?? execModeInfo(mode).label, warehouseLabel, updateLabel].filter(Boolean).join(" · ")
    : "None — no computed data";

  const statusWords = [status.head, status.text].filter(Boolean).join(": ");

  // The label is hidden from assistive tech inside the trigger (a button's content is its name), so the
  // status is announced from its own live region beside it.
  return (
    <div className="mw-exec" role="group" aria-label="Run">
      <button className="mw-exec-run" aria-label="Refresh" title={REFRESH_BLURB} disabled={runDisabled}
        onClick={() => onRefresh?.()}>
        <Play size={13} aria-hidden="true" />
      </button>
      {/* The tooltip names the choices, then the status in full: the label is a fixed width and can clip. */}
      <PillMenu running={processing} progress={progress} ariaLabel="Execution control" title={`${title}\n${statusWords}`}
        sections={sections}
        label={
          <span className="mw-exec-status" data-tone={status.tone}>
            <span className="d" />
            <span className="tx">
              {status.head && <span className="hd">{status.head}</span>}
              <span className="val">{status.text}</span>
            </span>
          </span>
        } />
      <span className="mw-exec-live" role="status">{statusWords}</span>
    </div>
  );
}
