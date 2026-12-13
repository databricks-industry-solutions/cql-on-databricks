// APP-UI-HOST — the UI App's shell: one build of every UI `uis.json` lists.
//
// The list is the server's own (`ui/server/src/cql_databricks_ui/uis.json`), so the browser and the server serve the
// same UIs. The `virtual:cql-uis` module below turns it into imports of each UI's web package, so no file in the shell
// names a UI. The shell calls the UI App's backend over HTTP (`ui/server`); in dev, /api is proxied to it.

/// <reference types="vitest/config" />
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { defineConfig, type Plugin } from "vitest/config";
import react from "@vitejs/plugin-react";
import { uisModule, type Listing } from "./uis-module.ts";

export const UIS_FILE = fileURLToPath(new URL("../server/src/cql_databricks_ui/uis.json", import.meta.url));


function cqlUis(): Plugin {
  const id = "virtual:cql-uis";
  return {
    name: "cql-uis",
    resolveId: (source) => (source === id ? `\0${id}` : null),
    load(resolved) {
      if (resolved !== `\0${id}`) return null;
      this.addWatchFile(UIS_FILE);
      return uisModule(JSON.parse(readFileSync(UIS_FILE, "utf8")) as Listing);
    },
  };
}

export default defineConfig({
  plugins: [react(), cqlUis()],
  // Keep the SPA on its own port so it can run alongside the backend; proxy /api to it so every UI reaches the backend
  // in dev exactly as in the deployed App (same-origin /api). The backend defaults to PORT 3000
  // (`python -m cql_databricks_ui`).
  server: {
    port: 5173,
    // Proxy to the LITERAL IPv4 loopback, not "localhost". `python -m cql_databricks_ui` binds 127.0.0.1 (IPv4-only)
    // for local dev, but Node resolves "localhost" to ::1 (IPv6) first, so a "localhost" target makes every /api call
    // hit ECONNREFUSED ::1:3000.
    proxy: { "/api": { target: "http://127.0.0.1:3000", changeOrigin: true } },
  },
  build: { outDir: "dist" },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["../kit/src/test/setup.ts"],
    include: ["src/**/*.test.tsx"],
  },
});
