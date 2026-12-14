// APP-PILL-MENU / APP-STABLE-LAYOUT / APP-EXECUTION-PILL — the reusable SELECTOR PILL: a
// compact toolbar control that opens a popover. Its trigger is an optional LABEL and a caret.
// Open-state is a straight accent bar, never a ring (cql-databricks-no-curved-accent-rings).
//
// THE LABEL IS THE CONSUMER'S. A label that changes must keep a fixed width, so nothing it says can
// reflow the toolbar (APP-STABLE-LAYOUT). The pill does not size it.
//
// THE POPOVER IS ONE SHORT MENU OF ITEMS, no section headings. An item is one of:
//   • LIST    — the options listed in the popover itself, one pick closes it (the measurement period).
//   • SUBMENU — one row: its label as an eyebrow above the current value, then `›`; its options open
//               beside the popover. For a choice set once (environment, warehouse).
//   • CHECK   — one checkable item (`Automatic`) in the shared row language: checked takes the accent
//               wash and the tick every selected row takes; unchecked is a plain row. No form controls
//               (no box, no dot), and no second item for the off state (Manual).
// Picking closes the pill: everything in here is a decision. Verbs (Refresh) are not in the popover:
// the consumer draws them beside the trigger, so acting never costs opening a menu.

import type React from "react";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { ChevronDown, ChevronRight, Check } from "@cql-databricks/ui-kit/icons.tsx";

/** Semantic status of a pill option, driving its dot's color. */
export type PillStatus = "none" | "info" | "live";

export interface PillOption {
  id: string;
  label: string;
  blurb?: string;
  status?: PillStatus;
}

/** SUBMENU — one row naming `label` and the selected option; the options open beside the popover. */
export interface PillSubmenuSection {
  kind: "submenu";
  /** The item's own label, shown inside the row (it replaces a section heading). */
  label: string;
  value: string;
  options: PillOption[];
  onChange: (id: string) => void;
  /** Shown in place of the options when there are none to offer (for example, a failed list). */
  empty?: string;
}

/** CHECK — one checkable item; unchecked is the other state. */
export interface PillCheckSection {
  kind: "check";
  label: string;
  blurb?: string;
  checked: boolean;
  onChange: (checked: boolean) => void;
}

/** LIST — one value chosen from options listed directly in the popover, with no submenu. For a value
 *  dialled while reading (the measurement period), where opening a second panel would cost the reader a
 *  click on every change. */
export interface PillListSection {
  kind: "list";
  /** Names the listbox (its accessible name). Not drawn: the trigger carries the value. */
  label: string;
  value: string;
  options: PillOption[];
  onChange: (id: string) => void;
}

export type PillSection = PillSubmenuSection | PillCheckSection | PillListSection;

/** APP-COMPUTE-ACTIVITY — how far the running work has got: a 0–1 fraction, or `"indeterminate"` for work
 *  that is going on but has no unit to count. */
export type PillProgress = number | "indeterminate";

export function PillMenu({
  label, running = false, progress = null, ariaLabel, title, sections,
}: {
  /** What the trigger shows before its caret. Drawn hidden from assistive tech: the trigger's name is
   *  `ariaLabel`, and a consumer that reports state through the label announces it elsewhere. */
  label?: ReactNode;
  /** True while a run is computing. Exposed as `data-running` on the trigger: state on the DOM, not
   *  motion. */
  running?: boolean;
  /** APP-COMPUTE-ACTIVITY — how far the running work has got, 0–1, `"indeterminate"` for work with no
   *  unit to count, or null when there is no figure. Drawn as a HAIRLINE along the trigger's bottom edge,
   *  so the pill reports progress without being opened. A fraction is a fill, not an animation: a
   *  permanent motion in the corner of a reading surface pulls the eye off the document. Indeterminate
   *  work sweeps a short segment, because a still bar there reads as stuck, and that work is short. */
  progress?: PillProgress | null;
  ariaLabel: string;
  title?: string;
  sections: PillSection[];
}) {
  const [open, setOpen] = useState(false);
  // One submenu open at a time; closing the pill closes it.
  const [openSub, setOpenSub] = useState<string | null>(null);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => { if (!open) setOpenSub(null); }, [open]);

  useEffect(() => {
    if (!open) return;
    const onDoc = (e: MouseEvent) => { if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false); };
    const onEsc = (e: KeyboardEvent) => { if (e.key === "Escape") setOpen(false); };
    document.addEventListener("mousedown", onDoc); document.addEventListener("keydown", onEsc);
    return () => { document.removeEventListener("mousedown", onDoc); document.removeEventListener("keydown", onEsc); };
  }, [open]);

  return (
    <div className={"mw-selpill" + (open ? " open" : "")} ref={ref}>
      {/* `aria-haspopup="true"`, not "listbox": the popover holds submenus and a checkable item, so it is
          a menu of controls rather than one list of options. */}
      {/* The hairline is painted from `--run-pct`, set only while running and only when there is a
          figure to state — an unset property leaves the track empty rather than claiming 0% progress,
          which is a different assertion (`SPEC-METRIC`: absence is stated, never rendered as a zero). */}
      <button className="mw-selpill-trigger" data-running={running || undefined}
        data-progress={running && progress === "indeterminate" ? "indeterminate" : undefined}
        style={running && typeof progress === "number"
          ? { "--run-pct": `${Math.round(progress * 100)}%` } as React.CSSProperties : undefined}
        onClick={() => setOpen((v) => !v)}
        aria-haspopup="true" aria-expanded={open} aria-label={ariaLabel} title={title ?? ariaLabel}>
        {label != null && <span className="lbl" aria-hidden="true">{label}</span>}
        <span className="caret" aria-hidden="true"><ChevronDown size={14} /></span>
      </button>
      {open && (
        <div className="mw-selpill-list" aria-label={ariaLabel}>
          {sections.map((s) => s.kind === "list" ? (
            <div key={s.label} role="listbox" aria-label={s.label}>
              {s.options.map((o) => (
                <PillRow key={o.id} o={o} active={o.id === s.value}
                  onPick={() => { s.onChange(o.id); setOpen(false); }} />
              ))}
            </div>
          ) : s.kind === "check" ? (
            <button key={s.label} className={"mw-selpill-row mw-selpill-check" + (s.checked ? " on" : "")}
              role="menuitemcheckbox" aria-checked={s.checked}
              onClick={() => { s.onChange(!s.checked); setOpen(false); }}>
              <span className="tx"><span className="nm">{s.label}</span>{s.blurb && <span className="bl">{s.blurb}</span>}</span>
              {s.checked && <span className="tick" aria-hidden="true"><Check size={13} /></span>}
            </button>
          ) : (
            <PillSubmenu key={s.label} s={s} open={openSub === s.label}
              onToggle={() => setOpenSub((v) => (v === s.label ? null : s.label))}
              onPicked={() => setOpen(false)} />
          ))}
        </div>
      )}
    </div>
  );
}

/** A submenu's options: one listbox. */
function PillOptions({ s, onPicked }: { s: PillSubmenuSection; onPicked: () => void }) {
  if (s.options.length === 0 && s.empty) return <div className="mw-selpill-empty" role="status">{s.empty}</div>;
  return (
    <div role="listbox" aria-label={s.label}>
      {s.options.map((o) => (
        <PillRow key={o.id} o={o} active={o.id === s.value} onPick={() => { s.onChange(o.id); onPicked(); }} />
      ))}
    </div>
  );
}

/** SUBMENU: one row naming its label and the selected option; the options open beside the popover.
 *  Click-only: opening on hover as well made the click that followed the pointer close it again. */
function PillSubmenu({ s, open, onToggle, onPicked }: {
  s: PillSubmenuSection; open: boolean; onToggle: () => void; onPicked: () => void;
}) {
  const current = s.options.find((o) => o.id === s.value);
  const value = current?.label ?? (s.value || "None available");
  return (
    <div className="mw-selpill-subwrap">
      <button className={"mw-selpill-row mw-selpill-subrow" + (open ? " open" : "")} aria-haspopup="listbox"
        aria-expanded={open} aria-label={`${s.label}: ${value}`} onClick={onToggle}>
        <span className="tx"><span className="hd">{s.label}</span><span className="val">{value}</span></span>
        <span className="more" aria-hidden="true"><ChevronRight size={13} /></span>
      </button>
      {open && <div className="mw-selpill-sub"><PillOptions s={s} onPicked={onPicked} /></div>}
    </div>
  );
}

function PillRow({ o, active, onPick }: { o: PillOption; active: boolean; onPick: () => void }) {
  return (
    <button className={"mw-selpill-row" + (active ? " on" : "")} data-status={o.status ?? "none"} role="option"
      aria-selected={active} onClick={onPick}>
      {/* A dot only where there is a STATE to report. An option that is a plain value gets none — a gray
          dot claiming otherwise is colour as decoration (design-system section 6). */}
      {o.status && <Dot status={o.status} />}
      <span className="tx"><span className="nm">{o.label}</span>{o.blurb && <span className="bl">{o.blurb}</span>}</span>
      {active && <span className="tick" aria-hidden="true"><Check size={13} /></span>}
    </button>
  );
}

function Dot({ status }: { status: PillStatus }): ReactNode {
  return <span className={"dot" + (status === "none" ? " none" : "")} data-status={status} aria-hidden="true" />;
}
