// DOC-ENVIRONMENT-PICKER — the picked environment, which every knowledge read and request names.

import { afterEach, describe, expect, it, vi } from "vitest";
import { currentEnvironment, setCurrentEnvironment, withEnvironment } from "./environment.ts";

afterEach(() => { setCurrentEnvironment(null); vi.unstubAllGlobals(); });

describe("DOC-ENVIRONMENT-PICKER environment", () => {
  it("leaves a URL alone for the default, and names a picked environment", () => {
    expect(withEnvironment("/api/libraries/discover")).toBe("/api/libraries/discover");
    setCurrentEnvironment("team a");
    expect(currentEnvironment()).toBe("team a");
    expect(withEnvironment("/api/libraries/discover")).toBe("/api/libraries/discover?environment=team%20a");
    expect(withEnvironment("/api/folders?path=x")).toBe("/api/folders?path=x&environment=team%20a");
  });

  it("is not stored: the URL carries the environment, so a fresh load starts on the default", () => {
    // APP-VISUALIZER-URL — a link with no `env` opens the default, whatever the reader picked last time.
    const held = new Map<string, string>();
    vi.stubGlobal("localStorage", { getItem: (k: string) => held.get(k) ?? null,
      setItem: (k: string, v: string) => { held.set(k, v); }, removeItem: (k: string) => { held.delete(k); } });
    setCurrentEnvironment("example");
    expect(held.size).toBe(0);
  });
});
