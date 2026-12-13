// APP-UI-CONTRACT — what a UI's web package gives the UI App's shell, and what the shell gives it.
//
// A UI's package exports one `ui` value. The shell bundles every UI `uis.json` lists (`ui/web/vite.config.ts`), so the
// shell's code imports no UI by name. The shell owns the URL's first segment, which is the UI's id (`APP-UI-URLS`), and
// renders that UI's `Screen` for every path under it. A UI reaches another UI only by a URL (`APP-UI-LINKS`).

import type { ComponentType } from "react";
import type { ThemeChoice } from "./theme.ts";

/** The intro the shell opens on first run (`uis.json`'s `intro`), as the bar's toggle for it. */
export interface IntroToggle {
  /** The intro's title, which names its button. */
  title: string;
  /** Whether the intro is on screen. The button is a toggle, so it shows its state. */
  open: boolean;
  onToggle: () => void;
}

/** What the shell hands every UI's screen: the parts of the bar every UI shares (`VISUALIZER-TOP-BAR`). */
export interface Chrome {
  theme: ThemeChoice;
  onThemeChange: (t: ThemeChoice) => void;
  /** Absent when the deploy lists no intro. */
  intro?: IntroToggle;
}

export interface UiScreenProps { chrome: Chrome }

/** One UI's web side (`APP-UI-CONTRACT`). `id` must match its entry in `uis.json`. */
export interface UiModule {
  id: string;
  Screen: ComponentType<UiScreenProps>;
}

/** APP-UI-URLS — the path of UI `id`, with an optional rest (`/visualizer`, `/visualizer/define`). */
export function uiPath(id: string, rest = ""): string {
  return `/${id}${rest ? (rest.startsWith("/") ? rest : `/${rest}`) : ""}`;
}

/** APP-UI-URLS — the shared API routes (`/api/<name>`), and a UI's own (`/api/<id>/<name>`). */
export function apiPath(name: string): string;
export function apiPath(ui: string, name: string): string;
export function apiPath(a: string, b?: string): string {
  return b === undefined ? `/api/${a}` : `/api/${a}/${b}`;
}
