// APP-UI-HOST, APP-UI-URLS — the UI App's shell: it owns the URL's first segment, which names a UI, and the chrome
// every UI shares (the theme and the intro). It names no UI: `uis` is the list `uis.json` gives (`virtual:cql-uis`).
//
// `/` opens the intro the first time, and the home UI after that. A path whose first segment names no UI says so and
// lists the UIs; nothing else opens in its place. A UI reaches another only by a URL (`APP-UI-LINKS`).
//
// VISUALIZER-TOP-BAR — appearance has ONE owner and one store, and survives a switch between UIs and a reload.

import { useCallback, useEffect, useMemo, useState } from "react";
import { Navigate, useLocation, useNavigate } from "react-router-dom";
import { type Chrome, uiPath } from "@cql-databricks/ui-kit/contract.ts";
import { loadTheme, saveTheme, themeAttr, type ThemeChoice } from "@cql-databricks/ui-kit/theme.ts";
import type { ListedUi } from "virtual:cql-uis";

/** APP-WELCOME — set once `/` has opened the intro, so first run shows it and later runs open the home UI. */
export const INTRO_SEEN_KEY = "cql.welcomeSeen";

function introSeen(): boolean {
  try { return Boolean(localStorage.getItem(INTRO_SEEN_KEY)); } catch { return true; }
}

function markIntroSeen() {
  try { localStorage.setItem(INTRO_SEEN_KEY, "1"); } catch { /* private mode */ }
}

/** Where the intro was opened from, so closing it returns there. */
interface IntroState { from?: string }

export function Shell({ uis, home, intro }: { uis: ListedUi[]; home: string; intro: string | null }) {
  const location = useLocation();
  const navigate = useNavigate();
  const id = location.pathname.split("/").filter(Boolean)[0] ?? "";
  const current = uis.find((u) => u.id === id);
  const introUi = intro ? uis.find((u) => u.id === intro) : undefined;

  const [theme, setTheme] = useState<ThemeChoice>(loadTheme);
  const onThemeChange = useCallback((t: ThemeChoice) => { setTheme(t); saveTheme(t); }, []);

  const atIntro = introUi !== undefined && id === introUi.id;
  const toggleIntro = useCallback(() => {
    if (!introUi) return;
    if (atIntro) {
      const from = (location.state as IntroState | null)?.from;
      navigate(from ?? uiPath(home), { replace: true });
    } else {
      navigate(uiPath(introUi.id), { state: { from: `${location.pathname}${location.search}` } satisfies IntroState });
    }
  }, [introUi, atIntro, location, navigate, home]);

  const chrome: Chrome = useMemo(() => ({
    theme, onThemeChange,
    intro: introUi ? { title: introUi.title, open: atIntro, onToggle: toggleIntro } : undefined,
  }), [theme, onThemeChange, introUi, atIntro, toggleIntro]);

  // APP-WELCOME — `/` opens the intro once. Marked when `/` sends the reader there, so a reader who leaves the tour
  // by one of its links is not sent back to it.
  const firstRun = id === "" && introUi !== undefined && !introSeen();
  useEffect(() => { if (firstRun) markIntroSeen(); }, [firstRun]);

  if (id === "") return <Navigate to={uiPath(firstRun ? introUi!.id : home)} replace />;
  if (!current) return <NoSuchUi id={id} uis={uis} theme={theme} />;
  const { Screen } = current.ui;
  return <Screen chrome={chrome} />;
}

/** APP-UI-URLS — a path that names no UI fails in the page, saying what it named and which UIs there are. */
function NoSuchUi({ id, uis, theme }: { id: string; uis: ListedUi[]; theme: ThemeChoice }) {
  return (
    <div className="mw" data-mw-theme={themeAttr(theme)}>
      <main className="mw-no-ui" role="alert">
        <h1>No page at /{id}</h1>
        <p>This App serves:</p>
        <ul>{uis.map((u) => <li key={u.id}><a href={uiPath(u.id)}>{u.title}</a></li>)}</ul>
      </main>
    </div>
  );
}
