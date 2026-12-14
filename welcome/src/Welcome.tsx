// APP-WELCOME — the welcome tour, the UI App's intro: the launch story, one step at a time, each step a figure and an
// "Explore now" into the real product. `/` opens it on first run, an install links to /welcome (DEPLOY-FIRST-RUN), and
// the bar's welcome button opens it. Generated from WELCOME_STEPS: add a step there and it appears here.

import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { X } from "@cql-databricks/ui-kit/icons.tsx";
import { fetchWorkspaceHost } from "@cql-databricks/ui-kit/workspace-client.ts";
import { WELCOME_STEPS, exampleUrl, workspaceObjectUrl, type WelcomeExplore } from "./steps.ts";

/** Each figure's bundled URL, by file name. Vite resolves the glob at build time. */
const FIGURES = import.meta.glob("./figures/*.svg", { eager: true, query: "?url", import: "default" }) as
  Record<string, string>;

export function figureUrl(file: string): string {
  const url = FIGURES[`./figures/${file}`];
  if (!url) throw new Error(`APP-WELCOME: no figure ${file} under welcome/src/figures`);
  return url;
}

export function Welcome({ onClose, theme }: {
  onClose: () => void;
  /** EXPLORER-TOP-BAR — the reader's appearance, stamped on the `.mw` root as every UI's screen does. */
  theme?: "light" | "dark";
}) {
  const [index, setIndex] = useState(0);
  const step = WELCOME_STEPS[index]!;

  // The workspace this App was deployed into, for the steps whose destination is a published notebook: a
  // different origin from the App. Null until it answers, and null forever when the deployment has none, in
  // which case the step states the notebook's path instead of a link.
  const [wsHost, setWsHost] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    fetchWorkspaceHost()
      .then((h) => { if (live) setWsHost(h); })
      .catch((e) => console.warn("no workspace to link into:", e));
    return () => { live = false; };
  }, []);

  // Escape closes; the arrow keys move between steps.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
      if (e.key === "ArrowRight") setIndex((i) => Math.min(i + 1, WELCOME_STEPS.length - 1));
      if (e.key === "ArrowLeft") setIndex((i) => Math.max(i - 1, 0));
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [onClose]);

  const explore = useCallback((x: WelcomeExplore, primary: boolean) => {
    const cls = primary ? "mw-welcome-primary" : "mw-welcome-ghost";
    // APP-UI-LINKS — into the Specification Explorer by its URL, as any link would.
    if ("example" in x) {
      return <Link key={x.label} className={cls} to={exampleUrl(x.example)}>{x.label} →</Link>;
    }
    if (!wsHost) return <p key={x.label} className="mw-welcome-path">{x.label}: {x.notebook}</p>;
    return (
      <a key={x.label} className={cls} href={workspaceObjectUrl(wsHost, x.notebook)} title={x.notebook}
         target="_blank" rel="noreferrer noopener">{x.label} →</a>
    );
  }, [wsHost]);

  const last = index === WELCOME_STEPS.length - 1;
  return (
    <div className="mw mw-welcome" data-mw-theme={theme} role="dialog" aria-label="Welcome" aria-modal="true">
      <button className="mw-welcome-close" onClick={onClose} aria-label="Close welcome"><X size={20} /></button>
      <div className="mw-welcome-scroll">
        <header className="mw-welcome-page mw-welcome-hero">
          <span className="mw-welcome-wordmark">CQL on Databricks<span className="dot">.</span></span>
          <h1>Run CQL as easily as SQL.</h1>
          <p className="mw-welcome-lede">Clinical Quality Language is how CMS and other standards bodies publish
            clinical logic. Here it runs over every patient at once, in your workspace, and writes governed tables.
            The example measures and synthetic patients are already loaded.</p>
        </header>

        <nav className="mw-welcome-page mw-welcome-tabs" role="tablist" aria-label="Welcome steps">
          {WELCOME_STEPS.map((s, i) => (
            <button key={s.id} role="tab" aria-selected={i === index} aria-controls={`mw-welcome-${s.id}`}
                    className={"mw-welcome-tab" + (i === index ? " on" : "")} onClick={() => setIndex(i)}>
              <span className="n">{i + 1}</span>{s.tab}
            </button>
          ))}
        </nav>

        <section id={`mw-welcome-${step.id}`} role="tabpanel" aria-label={step.tab}
                 className="mw-welcome-page mw-welcome-step">
          <div className="mw-welcome-copy">
            <span className="mw-welcome-eyebrow">{step.eyebrow}</span>
            <h2>{step.title}</h2>
            <p className="mw-welcome-dek">{step.dek}</p>
            <div className="mw-welcome-actions">
              {step.explore.map((x, i) => explore(x, i === 0))}
            </div>
          </div>
          <figure className="mw-welcome-figure">
            <img src={figureUrl(step.figure.file)} alt={step.figure.alt} />
            <figcaption>{step.figure.caption}</figcaption>
          </figure>
        </section>

        <footer className="mw-welcome-page mw-welcome-foot">
          <button className="mw-welcome-ghost" onClick={() => setIndex(index - 1)} disabled={index === 0}>
            ← Back</button>
          <span className="mw-welcome-count">{index + 1} of {WELCOME_STEPS.length}</span>
          {last
            ? <button className="mw-welcome-primary" onClick={onClose}>Start exploring</button>
            : <button className="mw-welcome-primary" onClick={() => setIndex(index + 1)}>Next →</button>}
        </footer>
      </div>
    </div>
  );
}
