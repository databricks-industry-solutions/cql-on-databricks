// APP-GENIE-PANEL — what the Specification Explorer tells Genie One about the screen, as text.
//
// `view_ask` takes only `question` and `conversation_id`: Genie One refuses any other argument and ignores
// `_meta`. So the context goes at the top of the question, one value per line, and the agent's tools take
// those values as arguments. The link is the page's own address, which opens what is on screen
// (`APP-EXPLORER-URL`), so Genie can hand it back to the reader.

/** What is open in the Specification Explorer. Every field is optional; only the fields that are set are sent. */
export interface GenieContext {
  /** The environment the Specification Explorer has picked. */
  environment?: string;
  library?: string;
  version?: string;
  /** What the screen calls the library, for Genie's prose. Not a tool argument. */
  title?: string;
  /** RUN-ADDRESS-LOCATION — where the library is read: `store:<catalog>.<schema>` or `folder:<path>`. */
  location?: string;
  /** The selected define. */
  define?: string;
  periodStart?: string;
  periodEnd?: string;
  /** The Specification Explorer link to what is on screen. */
  link?: string;
}

const HEADER = "Context from the Specification Explorer (use these values as tool arguments):";

/** The context lines, or none when nothing is open. */
export function contextLines(c: GenieContext): string[] {
  const lines: string[] = [];
  if (c.environment) lines.push(`environment: ${c.environment}`);
  if (c.library) {
    const id = c.version ? `${c.library}@${c.version}` : c.library;
    lines.push(`library: ${id}${c.title && c.title !== c.library ? ` ("${c.title}")` : ""}`);
  }
  if (c.location) lines.push(`location: ${c.location}`);
  if (c.define) lines.push(`define: ${c.define}`);
  if (c.periodStart && c.periodEnd) lines.push(`period: ${c.periodStart} to ${c.periodEnd}`);
  if (c.link) lines.push(`link: ${c.link}`);
  return lines;
}

/** The question as sent: the context block, then the reader's own words. Without context, their words alone. */
export function withContext(question: string, c: GenieContext | null): string {
  const lines = c ? contextLines(c) : [];
  if (lines.length === 0) return question;
  return [HEADER, ...lines, "", `Question: ${question}`].join("\n");
}

/** What the context chip prints: the narrowest true thing about what is open. */
export function contextLabel(c: GenieContext): string {
  if (c.define) return c.define;
  if (c.library) return c.version ? `${c.library} ${c.version}` : c.library;
  return "";
}
