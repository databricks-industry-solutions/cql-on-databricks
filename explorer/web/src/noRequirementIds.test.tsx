// PROC-NO-ID-IN-UI — a requirement ID is for the people who build the product, never for the people who use it.
// Every UI's source is scanned with its comments removed. What is left is code and the text it renders, so an ID
// left there can reach the screen. The IDs come from the requirement registries, so a code system's name such as
// ICD-10 is not mistaken for one.

import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";

// The tests run from explorer/web.
const ROOT = "../..";
const REGISTRIES = ["docs", "compiler/docs", "agent/docs", "explorer/docs", "ui/docs", "welcome/docs"]
  .map((d) => join(ROOT, d, "requirements.md"));
const SOURCES = ["explorer/web/src", "ui/web/src", "ui/kit/src", "welcome/src"].map((d) => join(ROOT, d));

function registered(): Set<string> {
  const ids = new Set<string>();
  for (const file of REGISTRIES) {
    for (const m of readFileSync(file, "utf8").matchAll(/^\| `([A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+)` \|/gm)) ids.add(m[1]!);
  }
  return ids;
}

function sources(dir: string): string[] {
  return readdirSync(dir, { recursive: true, encoding: "utf8" })
    .filter((f) => /\.tsx?$/.test(f) && !/\.test\.tsx?$/.test(f) && !f.includes("node_modules"))
    .map((f) => join(dir, f));
}

/** The source with every comment blanked, line breaks kept, so a match still has its line number. */
export function withoutComments(src: string): string {
  return src
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, " "))
    .replace(/(^|[^:"'`\\])\/\/.*$/gm, "$1");
}

describe("no requirement ID reaches the screen (PROC-NO-ID-IN-UI)", () => {
  it("finds the registered IDs, and blanks comments only", () => {
    expect(registered().has("APP-ANALYTICS")).toBe(true);
    expect(withoutComments("a // APP-X\n/* APP-Y */ b <p>APP-Z</p>")).toContain("APP-Z");
    expect(withoutComments("a // APP-X\n/* APP-Y */ b")).not.toMatch(/APP-[XY]/);
  });

  it("finds none in any UI's source outside a comment", () => {
    const ids = registered();
    const found: string[] = [];
    for (const file of SOURCES.flatMap(sources)) {
      withoutComments(readFileSync(file, "utf8")).split("\n").forEach((line, i) => {
        for (const m of line.matchAll(/\b[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+\b/g)) {
          if (ids.has(m[0])) found.push(`${file.slice(ROOT.length + 1)}:${i + 1} ${m[0]}`);
        }
      });
    }
    expect(found).toEqual([]);
  });
});
