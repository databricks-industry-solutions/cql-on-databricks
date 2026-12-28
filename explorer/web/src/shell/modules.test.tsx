// APP-EXPLORER-HOST, APP-MODULE-LINKS, DEPLOY-FIRST-RUN — the shell's list of modules, and the walls between the modules.
//
// The modules share one package, so nothing but this test keeps one module from importing another: a module imports
// only its own files and the kit, and reaches another module by a URL. The kit imports no module and not the shell.

import { readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, normalize, relative, sep } from "node:path";
import { describe, expect, it } from "vitest";
import { home, intro, modules } from "./modules.ts";

/** Every source file under `dir`, tests included: a test that reaches into another module is a crossing too. */
function sources(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) return name === "__fixtures__" ? [] : sources(path);
    return /\.tsx?$/.test(name) ? [path] : [];
  });
}

/** The top-level folder under `src/` that each relative import of `file` resolves into. */
function importedAreas(file: string): string[] {
  const text = readFileSync(file, "utf8");
  const specifiers = [...text.matchAll(/(?:from\s+|import\s+|import\()\s*["'](\.{1,2}\/[^"']+)["']/g)].map((m) => m[1]!);
  return specifiers.map((s) => relative("src", normalize(join(dirname(file), s))).split(sep)[0]!);
}

const AREAS = readdirSync("src").filter((name) => statSync(join("src", name)).isDirectory());
const MODULE_AREAS = AREAS.filter((a) => a !== "kit" && a !== "shell");

describe("the shell's modules (APP-EXPLORER-HOST)", () => {
  it("lists every module folder, each once, and opens listed ones on its own", () => {
    const ids = modules.map((m) => m.id);
    expect(new Set(ids).size).toBe(ids.length);
    expect(modules).toHaveLength(MODULE_AREAS.length);
    expect(ids).toContain(home);
    expect(intro === null || ids.includes(intro)).toBe(true);
  });

  it("opens the welcome tour as the intro, at the /welcome an install prints (DEPLOY-FIRST-RUN)", () => {
    expect(intro).toBe("welcome");
    expect(modules.find((m) => m.id === intro)?.title).toBe("Welcome");
  });

  it("keeps the Specification's URLs at /explorer, and opens it at / once the intro is seen", () => {
    expect(home).toBe("explorer");
  });
});

describe("a module reaches another only by a URL (APP-MODULE-LINKS)", () => {
  for (const area of MODULE_AREAS) {
    it(`${area} imports only its own files and the kit`, () => {
      for (const file of sources(join("src", area))) {
        for (const to of importedAreas(file)) expect([area, "kit"], `${file} imports from ${to}`).toContain(to);
      }
    });
  }

  it("the kit imports no module and not the shell", () => {
    for (const file of sources("src/kit")) {
      for (const to of importedAreas(file)) expect(to, `${file} imports from ${to}`).toBe("kit");
    }
  });
});
