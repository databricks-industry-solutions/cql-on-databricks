// DOC-ENVIRONMENT-PICKER — the environment the Specification Explorer runs in: the one picked in the compute pill or named in
// the URL's `env` (APP-EXPLORER-URL), or the default when neither names one. Every knowledge read, compile, run and
// assistant question names it, so the server reads that environment's content (`CLIENT-ENVIRONMENT`). Held here,
// outside any component, because the readers of knowledge are many and the picker is one. It is not stored: the URL
// carries it, so a reload and a shared link open the same environment, and a link with none opens the default.

let picked: string | null = null;

/** The picked environment's name; null is the default (`CLIENT-ENVIRONMENT`). */
export function currentEnvironment(): string | null {
  return picked;
}

/** DOC-ENVIRONMENT-PICKER — pick `name`; null is the default. */
export function setCurrentEnvironment(name: string | null): void {
  picked = name;
}

/** `url` with the picked environment as its `environment` query parameter; unchanged for the default. */
export function withEnvironment(url: string): string {
  if (picked === null) return url;
  return `${url}${url.includes("?") ? "&" : "?"}environment=${encodeURIComponent(picked)}`;
}
