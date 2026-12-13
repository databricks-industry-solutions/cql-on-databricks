// APP-UI-HOST — the shell builds its UIs from uis.json and names none in its own code.

import { readdirSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { uisModule } from "../uis-module.ts";

/** The list the server serves and vite.config.ts reads. The tests run from ui/web. */
const UIS_FILE = "../server/src/cql_databricks_ui/uis.json";

describe("the shell names no UI (APP-UI-HOST)", () => {
  it("builds its UIs from uis.json, in the list's order", () => {
    const listing = JSON.parse(readFileSync(UIS_FILE, "utf8"));
    const code = uisModule(listing);
    const order = listing.uis.map((u: { web: string }) => code.indexOf(`from ${JSON.stringify(u.web)}`));
    expect(order.every((at: number) => at >= 0)).toBe(true);
    expect([...order].sort((a, b) => a - b)).toEqual(order);
    expect(code).toContain(`export const home = ${JSON.stringify(listing.home)}`);
  });

  it("imports no UI's package in its own code", () => {
    const listing = JSON.parse(readFileSync(UIS_FILE, "utf8"));
    for (const file of readdirSync("src").filter((f) => /\.tsx?$/.test(f) && !f.endsWith(".test.tsx"))) {
      const text = readFileSync(`src/${file}`, "utf8");
      for (const u of listing.uis) expect(text, file).not.toContain(u.web);
    }
  });
});
