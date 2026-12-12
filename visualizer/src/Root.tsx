// VISUALIZER-ONE-MODULE — the top-level app frame. The Measures workspace is the one module
// (VISUALIZER-ONE-MODULE). Settings is removed by VISUALIZER-ONE-MODULE.
// APP-URL-ROUTING — every path renders the one module; the workspace owns its own query state.
//
// VISUALIZER-TOP-BAR — this frame owns the chrome every screen shares: the theme and the welcome page.
// Each screen renders ONE `TopBar` from the `chrome` bundle it is handed, so the bar
// exists once in the codebase. This avoids duplicating theme state across multiple screens that
// would need resetting whenever the reader switched module.

import { useCallback, useEffect, useState } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { MeasureWorkspace } from "./measures/MeasureWorkspace.tsx";
import type { TopBarChrome } from "./measures/TopBar.tsx";
import { Welcome } from "./welcome/Welcome.tsx";
import {
  loadTheme, pathForModule, saveTheme,
  type DeepLink, type ExampleTarget, type ThemeChoice,
} from "./measures/model.ts";

/** APP-WELCOME — set once the reader has closed the welcome page, so first run shows it and later runs do not. */
export const WELCOME_SEEN_KEY = "cql.welcomeSeen";
/** APP-WELCOME, DEPLOY-FIRST-RUN — the path an install links to; it always opens the welcome page. */
export const WELCOME_PATH = "/welcome";

function welcomeSeen(): boolean {
  try { return Boolean(localStorage.getItem(WELCOME_SEEN_KEY)); } catch { return true; }
}

export function Root() {
  const navigate = useNavigate();
  const atWelcome = useLocation().pathname === WELCOME_PATH;

  // APP-WELCOME — an "Explore now" deep-links into the workspace.
  const [deepLink, setDeepLink] = useState<DeepLink | null>(null);
  // Shown on first run and at /welcome, and re-openable from the bar's welcome button (APP-WELCOME).
  const [welcomeOpen, setWelcomeOpen] = useState(() => atWelcome || !welcomeSeen());
  useEffect(() => { if (atWelcome) setWelcomeOpen(true); }, [atWelcome]);
  // VISUALIZER-TOP-BAR — appearance has ONE owner and one store, and survives a module switch and a reload.
  const [theme, setTheme] = useState<ThemeChoice>(loadTheme);
  const changeTheme = useCallback((t: ThemeChoice) => { setTheme(t); saveTheme(t); }, []);

  // APP-WELCOME — every way out of the page ends here: it is marked seen, and /welcome gives way to the workspace's
  // own path, so a reload does not reopen it.
  const closeWelcome = useCallback(() => {
    setWelcomeOpen(false);
    try { localStorage.setItem(WELCOME_SEEN_KEY, "1"); } catch { /* ignore */ }
    if (atWelcome) navigate(pathForModule("measures"), { replace: true });
  }, [atWelcome, navigate]);

  const openExample = useCallback((t: ExampleTarget) => {
    setDeepLink({ lens: t.lens, mode: t.mode });
    closeWelcome();
    navigate(pathForModule("measures"));
  }, [navigate, closeWelcome]);

  const toggleWelcome = useCallback(() => {
    if (welcomeOpen) closeWelcome(); else setWelcomeOpen(true);
  }, [welcomeOpen, closeWelcome]);

  /** The chrome bundle for a screen — the bar's invariants. */
  const chrome: TopBarChrome = {
    onToggleWelcome: toggleWelcome,
    welcomeOpen,
    theme,
    onThemeChange: changeTheme,
  };

  return (
    <>
      <MeasureWorkspace chrome={chrome} deepLink={deepLink ?? undefined} />
      {welcomeOpen && <Welcome onOpenExample={openExample} onClose={closeWelcome} />}
    </>
  );
}
