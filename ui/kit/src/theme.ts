// VISUALIZER-TOP-BAR — appearance is a per-USER preference, so it has ONE owner (the UI App's shell) and ONE store,
// shared by every UI and surviving a reload. Every UI reads it from the chrome the shell hands it (`contract.ts`).
export type ThemeChoice = "system" | "light" | "dark";

const THEME_KEY = "cql-databricks:theme";

export function loadTheme(): ThemeChoice {
  try {
    const v = localStorage.getItem(THEME_KEY);
    return v === "light" || v === "dark" ? v : "system";
  } catch { return "system"; } // private mode
}

export function saveTheme(t: ThemeChoice) {
  try {
    if (t === "system") localStorage.removeItem(THEME_KEY); else localStorage.setItem(THEME_KEY, t);
  } catch { /* quota / private mode */ }
}

/** The `data-mw-theme` attribute value for a choice — ABSENT for `system`, which is what lets the
 *  `prefers-color-scheme` media query decide (chrome.css keys dark off `.mw:not([data-mw-theme="light"])`). */
export function themeAttr(t: ThemeChoice): "light" | "dark" | undefined {
  return t === "system" ? undefined : t;
}
