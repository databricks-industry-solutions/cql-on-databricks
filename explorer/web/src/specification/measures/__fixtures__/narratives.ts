// SPEC-NARRATIVE-NOTATION: a TEST stand-in for the server's `narratives`, for fixtures whose tags are plain
// text. Production never reads tags in the client: the server parses them (`explain/narrative.py`) and the
// translate response carries the result. A fixture that builds ELM by hand has no server, so this reads its
// `annotation[].t[]` and emits what the server emits for a tag with no references: one text run.
import type { LibraryNarrative, NarratedText } from "../../library-client.ts";

const ROOT = new Set(["description", "intent", "clinicalRationale", "clinicalRecommendation", "scope",
  "guidance", "howToRead"]);
const ELEMENT = new Set(["title", "description", "include", "exclude", "criteria", "comment", "rationale", "guidance"]);

function tags(annotation: unknown): [string, string][] {
  const out: [string, string][] = [];
  for (const a of Array.isArray(annotation) ? annotation : []) {
    const t = (a as { type?: string; t?: unknown }).t;
    if ((a as { type?: string }).type !== "Annotation" || !Array.isArray(t)) continue;
    for (const tag of t as { name?: unknown; value?: unknown }[]) {
      if (typeof tag.name === "string" && typeof tag.value === "string") out.push([tag.name, tag.value.trim()]);
    }
  }
  return out;
}

const text = (tag: string, value: string): NarratedText => ({ text: value, provenance: "authored", sourceTag: tag });

/** Every fixture library's tags, as the server's narrative for each. */
export function narrativesFromElm(elmByLibrary: Map<string, unknown>): LibraryNarrative[] {
  const out: LibraryNarrative[] = [];
  for (const elm of elmByLibrary.values()) {
    const lib = (elm as { library?: Record<string, unknown> }).library ?? {};
    const id = (lib["identifier"] ?? {}) as { id?: string; version?: string };
    const n: LibraryNarrative = { library: id.id ?? "?", version: id.version ?? "?", overview: {}, elements: {} };
    for (const [tag, value] of tags(lib["annotation"])) {
      if (tag === "nonGoal") (n.overview.nonGoals ??= []).push(text(tag, value));
      else if (ROOT.has(tag) && !(tag in n.overview)) (n.overview as Record<string, NarratedText>)[tag] = text(tag, value);
    }
    const defs = ((lib["statements"] as { def?: Record<string, unknown>[] } | undefined)?.def) ?? [];
    for (const stmt of defs) {
      const name = stmt["name"];
      if (typeof name !== "string" || n.elements[name]) continue;
      const fields: Record<string, NarratedText> = {};
      for (const [tag, value] of tags(stmt["annotation"])) {
        if (ELEMENT.has(tag) && !fields[tag] && value) fields[tag] = text(tag, value);
      }
      if (Object.keys(fields).length) n.elements[name] = fields;
    }
    out.push(n);
  }
  return out;
}
