// APP-WAIT-INDICATOR — the one mark for a wait with no measured progress: the breathing arc.
//
// A lava arc on a faint track grows and shrinks as it turns. Every wait in the Explorer uses it, so a load, a
// compile and a read look like the same kind of thing. A run is the exception: it has measured progress, and
// its bar shows how far it has got (`APP-COMPUTE-ACTIVITY`). The arc is drawn, not spoken: the words beside it
// say what is being waited for, so the mark is hidden from assistive technology.

import type { ReactNode } from "react";

/** The breathing arc. `inline` (14px) sits before words in a line. `page` (30px) sits above them. */
export function Spinner({ size = "inline" }: { size?: "inline" | "page" }) {
  return (
    <svg className={`mw-spinner ${size}`} viewBox="0 0 48 48" aria-hidden="true" focusable="false">
      <circle className="track" cx="24" cy="24" r="20" />
      <circle className="arc" cx="24" cy="24" r="20" />
    </svg>
  );
}

/** A wait that fills a page or pane: the arc at page size, above its words. */
export function PageWait({ children }: { children: ReactNode }) {
  return (
    <div className="mw-empty mw-page-wait">
      <Spinner size="page" />
      <span>{children}</span>
    </div>
  );
}
