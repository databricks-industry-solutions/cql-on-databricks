// SPEC-EXPORT-PDF — the Specification as a PDF, through the browser's own print and its "Save as PDF".
//
// One document, two ways in: the bar's Export PDF button and the browser's own Print. Both raise `beforeprint`, and the
// page answers it the same way: every section, card, library, define, read and CQL block opens, the theme turns light,
// and a header line names what the figures are from. The print stylesheet (`measures.css`, `@media print`) leaves only
// the reading column. `afterprint` puts the view back as the reader left it. The charts are HTML, so they print as
// they look on screen.

import { createContext, useContext, useEffect, useState } from "react";
import { flushSync } from "react-dom";
import { ExportPdf } from "@cql-databricks/ui-kit/icons.tsx";

/** True while the page prints. Every collapsible of the Specification reads it and renders open. */
export const PrintContext = createContext(false);
export const usePrinting = () => useContext(PrintContext);

/** The page title while it prints, which a browser's "Save as PDF" suggests as the file name. */
export function printTitle(name: string, version: string | null | undefined): string {
  const safe = (s: string) => s.replace(/[\\/:*?"<>|\s]+/g, "-");
  return `${safe(name)}${version ? `-${safe(version)}` : ""}-specification`;
}

/** The print-only line above the title: the library and version, then what the figures are from, then the date. */
export function printHeaderText({ name, version, environment, refreshedAt, printedAt }: {
  name: string; version: string | null | undefined;
  /** The environment the shown results come from, or null when the page shows none. */
  environment: string | null;
  /** When the shown results were computed, in the execution pill's words, or null when none are shown. */
  refreshedAt: string | null;
  printedAt: Date;
}): string {
  const printed = printedAt.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" });
  return [
    version ? `${name} ${version}` : name,
    environment && refreshedAt ? `Environment ${environment}, last data refresh ${refreshedAt}` : "No results shown",
    `Printed ${printed}`,
  ].join("  ·  ");
}

/** Whether the page is printing. `title` is the page title to print under, or null to keep the current one. The state
 *  is committed synchronously in `beforeprint`, so the browser lays out the opened document, not the folded one. */
export function usePrintMode(title: string | null): boolean {
  const [printing, setPrinting] = useState(false);
  useEffect(() => {
    let saved: string | null = null;
    const before = () => {
      saved = document.title;
      if (title) document.title = title;
      flushSync(() => setPrinting(true));
    };
    const after = () => {
      if (saved !== null) document.title = saved;
      saved = null;
      setPrinting(false);
    };
    window.addEventListener("beforeprint", before);
    window.addEventListener("afterprint", after);
    return () => {
      window.removeEventListener("beforeprint", before);
      window.removeEventListener("afterprint", after);
    };
  }, [title]);
  return printing;
}

/** SPEC-EXPORT-PDF — the button in the bar's view options. It opens the browser's print dialog, where the reader picks
 *  "Save as PDF". It stays in its place, disabled, with the CQL source on and while a run or its figures are in progress, so
 *  the bar does not move (`APP-STABLE-LAYOUT`) and a PDF never holds half a run. */
export function ExportPdfButton({ disabledReason }: {
  /** Why a press does nothing now, or null when it prints. */
  disabledReason: string | null;
}) {
  const label = "Export PDF";
  return (
    <button className="mw-icon-btn" aria-label={label}
      title={disabledReason ? `${label}: ${disabledReason}` : label}
      disabled={disabledReason !== null} onClick={() => window.print()}>
      <ExportPdf size={16} aria-hidden="true" />
    </button>
  );
}
