// APP-MODULE-CONTRACT — what a module of the Explorer gives the shell, and what the shell gives it.
//
// A module's `index.tsx` exports one `Module` value, and the shell lists it in `shell/modules.ts`. The shell owns the
// URL's first segment, which is the module's id (`APP-MODULE-URLS`), and renders that module's `Screen` for every path under
// it. A module reaches another module only by a URL (`APP-MODULE-LINKS`).

import type { ComponentType } from "react";
import type { ThemeChoice } from "./theme.ts";

/** The intro the shell opens on first run (`shell/modules.ts`' `intro`), as the bar's toggle for it. */
export interface IntroToggle {
  /** The intro's title, which names its button. */
  title: string;
  /** Whether the intro is on screen. The button is a toggle, so it shows its state. */
  open: boolean;
  onToggle: () => void;
}

/** What the shell hands every module's screen: the parts of the bar every module shares (`EXPLORER-TOP-BAR`). */
export interface Chrome {
  theme: ThemeChoice;
  onThemeChange: (t: ThemeChoice) => void;
  /** Absent when the shell lists no intro. */
  intro?: IntroToggle;
}

export interface ScreenProps { chrome: Chrome }

/** One module's web side (`APP-MODULE-CONTRACT`). A module with routes has the same `id` on its server. */
export interface Module {
  id: string;
  /** What the shell calls the module: the intro's button and the list of modules on a path that names none. */
  title: string;
  Screen: ComponentType<ScreenProps>;
}

/** APP-MODULE-URLS — the path of module `id`, with an optional rest (`/explorer`, `/explorer/define`). */
export function modulePath(id: string, rest = ""): string {
  return `/${id}${rest ? (rest.startsWith("/") ? rest : `/${rest}`) : ""}`;
}

/** APP-MODULE-URLS — the shared API routes (`/api/<name>`), and a module's own (`/api/<id>/<name>`). */
export function apiPath(name: string): string;
export function apiPath(module: string, name: string): string;
export function apiPath(a: string, b?: string): string {
  return b === undefined ? `/api/${a}` : `/api/${a}/${b}`;
}
