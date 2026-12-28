// APP-EXPLORER-HOST, APP-MODULE-URLS — the Explorer's shell: it owns the URL's first segment, which names a module, and the chrome
// every module shares (the theme and the intro). The modules it renders are the ones it is given (`modules.ts`).
//
// `/` opens the intro the first time, and the home module after that. A path whose first segment names no module says
// so and lists the modules; nothing else opens in its place. A module reaches another only by a URL (`APP-MODULE-LINKS`).
//
// EXPLORER-TOP-BAR — appearance has ONE owner and one store, and survives a switch between modules and a reload.

import { useCallback, useEffect, useMemo, useState } from "react";
import { Navigate, useLocation, useNavigate } from "react-router-dom";
import { type Chrome, type Module, modulePath } from "../kit/contract.ts";
import { loadTheme, saveTheme, themeAttr, type ThemeChoice } from "../kit/theme.ts";

/** APP-WELCOME — set once `/` has opened the intro, so first run shows it and later runs open the home module. */
export const INTRO_SEEN_KEY = "cql.welcomeSeen";

function introSeen(): boolean {
  try { return Boolean(localStorage.getItem(INTRO_SEEN_KEY)); } catch { return true; }
}

function markIntroSeen() {
  try { localStorage.setItem(INTRO_SEEN_KEY, "1"); } catch { /* private mode */ }
}

/** Where the intro was opened from, so closing it returns there. */
interface IntroState { from?: string }

export function Shell({ modules, home, intro }: { modules: Module[]; home: string; intro: string | null }) {
  const location = useLocation();
  const navigate = useNavigate();
  const id = location.pathname.split("/").filter(Boolean)[0] ?? "";
  const current = modules.find((m) => m.id === id);
  const introModule = intro ? modules.find((m) => m.id === intro) : undefined;

  const [theme, setTheme] = useState<ThemeChoice>(loadTheme);
  const onThemeChange = useCallback((t: ThemeChoice) => { setTheme(t); saveTheme(t); }, []);

  const atIntro = introModule !== undefined && id === introModule.id;
  const toggleIntro = useCallback(() => {
    if (!introModule) return;
    if (atIntro) {
      const from = (location.state as IntroState | null)?.from;
      navigate(from ?? modulePath(home), { replace: true });
    } else {
      navigate(modulePath(introModule.id), { state: { from: `${location.pathname}${location.search}` } satisfies IntroState });
    }
  }, [introModule, atIntro, location, navigate, home]);

  const chrome: Chrome = useMemo(() => ({
    theme, onThemeChange,
    intro: introModule ? { title: introModule.title, open: atIntro, onToggle: toggleIntro } : undefined,
  }), [theme, onThemeChange, introModule, atIntro, toggleIntro]);

  // APP-WELCOME — `/` opens the intro once. Marked when `/` sends the reader there, so a reader who leaves the tour
  // by one of its links is not sent back to it.
  const firstRun = id === "" && introModule !== undefined && !introSeen();
  useEffect(() => { if (firstRun) markIntroSeen(); }, [firstRun]);

  if (id === "") return <Navigate to={modulePath(firstRun ? introModule!.id : home)} replace />;
  if (!current) return <NoSuchModule id={id} modules={modules} theme={theme} />;
  const { Screen } = current;
  return <Screen chrome={chrome} />;
}

/** APP-MODULE-URLS — a path that names no module fails in the page, saying what it named and which modules there are. */
function NoSuchModule({ id, modules, theme }: { id: string; modules: Module[]; theme: ThemeChoice }) {
  return (
    <div className="mw" data-mw-theme={themeAttr(theme)}>
      <main className="mw-no-module" role="alert">
        <h1>No page at /{id}</h1>
        <p>This App serves:</p>
        <ul>{modules.map((m) => <li key={m.id}><a href={modulePath(m.id)}>{m.title}</a></li>)}</ul>
      </main>
    </div>
  );
}
