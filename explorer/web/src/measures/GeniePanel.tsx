// APP-GENIE-PANEL — Genie One inside the Specification Explorer, as a panel at the right edge of the workspace.
//
// Each question is one `view_ask` turn, rendered by Genie One's own View (`GenieView`). Follow-ups continue the
// same Genie conversation. What is open in the Specification Explorer goes at the top of the question as text
// (`genieContext.ts`), behind a removable chip: removing it asks without the context. Genie One runs as the
// reader, and reaches the agent's tools when the agent is connected (`DEPLOY-AGENT-REGISTRATION`).
//
// THE PANEL OVERLAYS, IT DOES NOT REFLOW (`APP-STABLE-LAYOUT`): it sits over the inspector and is out of flow,
// so opening it moves nothing in the document. Escape dismisses, like every other overlay.
//
// OFF, IT SAYS SO (`DEPLOY-WITHOUT-ADMIN`): a deployment that did not set Genie up shows that sentence where the
// conversation would be, rather than hiding the door.

import { useCallback, useEffect, useRef, useState } from "react";
import { askGenie, fetchGenieStatus, turnConversation, type GenieStatus, type GenieTurnStart }
  from "../genie-client.ts";
import { Genie, X } from "@cql-databricks/ui-kit/icons.tsx";
import { contextLabel, withContext, type GenieContext } from "./genieContext.ts";
import { GenieView } from "./GenieView.tsx";

/** APP-GENIE-PANEL — Control+` opens and closes the panel.
 *
 *  Control rather than the platform's command key: macOS reserves ⌘` for cycling windows, so the browser would
 *  never deliver it. Matched on `event.code`, so a layout with no backtick on that key still has a `Backquote`.
 *  `enabled` is the condition that shows the panel's button: with no measure open there is nothing to ask about. */
export function useGenieShortcut(enabled: boolean, toggle: () => void) {
  useEffect(() => {
    if (!enabled) return;
    const onKey = (e: KeyboardEvent) => {
      if (!e.ctrlKey || e.metaKey || e.altKey || e.code !== "Backquote") return;
      e.preventDefault();
      toggle();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [enabled, toggle]);
}

interface Turn {
  question: string;
  start?: GenieTurnStart;
  error?: string;
}

export interface GeniePanelProps {
  open: boolean;
  onClose: () => void;
  /** What is open in the Specification Explorer. Shown as a removable chip. */
  context: GenieContext;
  /** The workspace's resolved theme, which the View takes. */
  theme: "light" | "dark";
}

export function GeniePanel({ open, onClose, context, theme }: GeniePanelProps) {
  const [status, setStatus] = useState<GenieStatus | null>(null);
  const [statusError, setStatusError] = useState<string | null>(null);
  const [turns, setTurns] = useState<Turn[]>([]);
  const [conversationId, setConversationId] = useState<string | undefined>(undefined);
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState(false);
  const [scoped, setScoped] = useState(true);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const endRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open || status) return;
    fetchGenieStatus().then(setStatus, (e: Error) => setStatusError(e.message));
  }, [open, status]);

  const ask = useCallback(async (question: string) => {
    const trimmed = question.trim();
    if (!trimmed || busy) return;
    setDraft("");
    setBusy(true);
    setTurns((prev) => [...prev, { question: trimmed }]);
    const last = (update: Partial<Turn>) =>
      setTurns((prev) => prev.map((t, i) => (i === prev.length - 1 ? { ...t, ...update } : t)));
    try {
      const start = await askGenie(withContext(trimmed, scoped ? context : null), conversationId);
      last({ start });
      const { conversationId: id } = turnConversation(start);
      if (id) setConversationId(id);
    } catch (e) {
      last({ error: (e as Error).message });
    } finally {
      setBusy(false);
    }
  }, [busy, context, conversationId, scoped]);

  const restart = useCallback(() => {
    setTurns([]);
    setConversationId(undefined);
    setScoped(true);
    inputRef.current?.focus();
  }, []);

  const onKeyDown = useCallback((e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      e.stopPropagation();
      onClose();
    }
  }, [onClose]);

  useEffect(() => {
    if (open && status?.enabled) inputRef.current?.focus();
  }, [open, status]);

  useEffect(() => {
    endRef.current?.scrollIntoView?.({ block: "end" });
  }, [turns]);

  if (!open) return null;
  const label = contextLabel(context);
  const enabled = status?.enabled === true;

  return (
    <section className="mw-genie" aria-label="Genie" onKeyDown={onKeyDown}>
      <header className="mw-genie-head">
        <span className="t">Genie</span>
        {enabled && scoped && label && (
          <button className="mw-genie-scope" onClick={() => setScoped(false)} title="Ask without this context">
            <span className="nm">{label}</span>
            <X size={12} aria-hidden="true" />
          </button>
        )}
        <span className="end">
          {enabled && (
            <button className="mw-genie-new" onClick={restart} disabled={busy || turns.length === 0}>
              New conversation
            </button>
          )}
          <button className="mw-icon-btn" onClick={onClose} aria-label="Close Genie">
            <X size={16} aria-hidden="true" />
          </button>
        </span>
      </header>

      <div className="mw-genie-body">
        {statusError && <p className="mw-genie-err" role="alert">{statusError}</p>}
        {status && !status.enabled && (
          <div className="mw-genie-empty"><p role="status">{status.reason}</p></div>
        )}
        {enabled && turns.length === 0 && (
          <div className="mw-genie-empty">
            <Genie size={18} aria-hidden="true" />
            <p>Ask Genie One about this measure and its data.</p>
            <p className="sub">
              It runs as you, and sees what is open here. It uses the CQL tools when they are connected to Genie One.
            </p>
          </div>
        )}
        {turns.map((turn, i) => {
          const deepLink = turn.start ? turnConversation(turn.start).deepLink : undefined;
          return (
            <article className="mw-genie-turn" key={i}>
              <p className="mw-genie-q">{turn.question}</p>
              {turn.error
                ? <p className="mw-genie-err" role="alert">{turn.error}</p>
                : turn.start
                  ? <>
                    <GenieView start={turn.start} theme={theme} />
                    {deepLink && (
                      <p className="mw-genie-link">
                        <a href={deepLink} target="_blank" rel="noopener noreferrer">Open in Genie One</a>
                      </p>
                    )}
                  </>
                  : <p className="mw-genie-wait" role="status">Asking Genie One…</p>}
            </article>
          );
        })}
        <div ref={endRef} />
      </div>

      {enabled && (
        <form className="mw-genie-form" onSubmit={(e) => { e.preventDefault(); void ask(draft); }}>
          <textarea ref={inputRef} className="mw-genie-input" rows={1} value={draft}
            aria-label="Ask Genie" placeholder={conversationId ? "Ask a follow-up…" : "Ask about this measure…"}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              // Enter sends; Shift+Enter is a newline.
              if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); void ask(draft); }
            }} />
          <button className="mw-genie-send" type="submit" disabled={busy || !draft.trim()}>Ask</button>
        </form>
      )}
    </section>
  );
}
