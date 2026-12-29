// RUN-CLIENT-REQUEST-REOPEN — a figure read found that the complete selection the page holds no longer stands.
//
// A refresh rewrites a calculation's result tables under the same names, so a page that opened the selection before
// the refresh, in another tab or in a view since left, reads tables that are being replaced or were replaced. The
// server's refusal then says `stale` (`routes/runs.py`). The figure reads report it here, and the measure page,
// which holds the selection, reopens the calculation for its current one. A report names the selection it read, so
// a late answer about a selection the page no longer shows changes nothing.

type Listener = (selectionId: string, reason: string) => void;

const listeners = new Set<Listener>();

/** Report that a read of the selection `selectionId` found it no longer standing, with the server's reason. */
export function reportStaleSelection(selectionId: string, reason: string): void {
  for (const listener of listeners) listener(selectionId, reason);
}

/** Hear every stale selection reported. Returns the function that stops listening. */
export function onStaleSelection(listener: Listener): () => void {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
