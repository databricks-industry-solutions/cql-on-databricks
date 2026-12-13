// APP-WELCOME — the welcome tour's tests. The shell builds it (ui/web).
/// <reference types="vitest/config" />
import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  test: {
    environment: "jsdom",
    globals: true,
    // One test setup for every UI (APP-UI-CONTRACT): jest-dom, a cold data cache per test, the jsdom gaps.
    setupFiles: ["../ui/kit/src/test/setup.ts"],
    include: ["src/**/*.test.tsx"],
  },
});
