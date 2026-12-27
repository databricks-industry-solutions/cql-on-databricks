// SPEC-NARRATIVE-NOTATION: one markdown dialect. Tags are parsed on the server and a `Measure` resource's
// markdown fields here, so the two block parsers must agree. The server's test runs the same cases
// (`test_narrative.py`, `test_the_block_grammar_matches_markdown_tsx`).
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { blocks } from "./markdown.tsx";

const cases = JSON.parse(readFileSync("src/specification/__fixtures__/markdown-dialect.json", "utf8")) as
  { name: string; text: string; blocks: unknown[] }[];

describe("the markdown dialect both parsers read (SPEC-NARRATIVE-NOTATION)", () => {
  for (const c of cases) {
    it(c.name, () => { expect(blocks(c.text)).toEqual(c.blocks); });
  }
});
