// APP-EXPLORER-HOST — the Explorer's web SPA: one build of the shell and every module (`src/shell/modules.ts`).
//
// The SPA calls the Explorer App's backend over HTTP (`../server`); in dev, /api is proxied to it.

/// <reference types="vitest/config" />
import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  // Keep the SPA on its own port so it can run alongside the backend; proxy /api to it so every module reaches the
  // backend in dev exactly as in the deployed App (same-origin /api). The backend defaults to PORT 3000
  // (`python -m cql_databricks_explorer`).
  server: {
    port: 5173,
    // Proxy to the LITERAL IPv4 loopback, not "localhost". `python -m cql_databricks_explorer` binds 127.0.0.1
    // (IPv4-only) for local dev, but Node resolves "localhost" to ::1 (IPv6) first, so a "localhost" target makes every
    // /api call hit ECONNREFUSED ::1:3000.
    proxy: { "/api": { target: "http://127.0.0.1:3000", changeOrigin: true } },
  },
  build: { outDir: "dist" },
  test: {
    environment: "jsdom",
    globals: true,
    // One test setup for every module (APP-MODULE-CONTRACT): jest-dom, a cold data cache per test, the jsdom gaps.
    setupFiles: ["./src/kit/test/setup.ts"],
    include: ["src/**/*.test.tsx"],
  },
});
