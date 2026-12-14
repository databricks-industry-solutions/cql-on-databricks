// The Specification Explorer web package's tests. The UI App's shell builds it (ui/web/vite.config.ts).
/// <reference types="vitest/config" />
import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  test: {
    environment: "jsdom",
    globals: true,
    // One test setup for every UI (APP-UI-CONTRACT): jest-dom, a cold data cache per test, the jsdom gaps.
    setupFiles: ["../../ui/kit/src/test/setup.ts"],
    include: ["src/**/*.test.tsx"],
  },
});
