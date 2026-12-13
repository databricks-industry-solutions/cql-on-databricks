// APP-UI-HOST — `virtual:cql-uis`, built from uis.json: the list the server serves, as imports of each UI's web
// package. Its own module, apart from vite.config.ts, so a test can check it without loading the build tool.

export interface Listing { home: string; intro?: string; uis: { id: string; title: string; web: string }[] }

/** `virtual:cql-uis` — each listed UI's `ui` export, with its title from the list, and the home and intro ids. */
export function uisModule(listing: Listing): string {
  const imports = listing.uis.map((u, i) => `import { ui as ui${i} } from ${JSON.stringify(u.web)};`);
  const entries = listing.uis.map((u, i) =>
    `{ id: ${JSON.stringify(u.id)}, title: ${JSON.stringify(u.title)}, ui: ui${i} }`);
  return [...imports,
    `export const uis = [${entries.join(", ")}];`,
    `export const home = ${JSON.stringify(listing.home)};`,
    `export const intro = ${JSON.stringify(listing.intro ?? null)};`].join("\n");
}

