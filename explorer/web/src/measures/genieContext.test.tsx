// APP-GENIE-PANEL, APP-EXPLORER-URL — the Specification Explorer's context reaches Genie One as text at the top of the question.

import { describe, expect, it } from "vitest";
import { contextLabel, contextLines, withContext } from "./genieContext.ts";

const OPEN = {
  environment: "uat",
  library: "HypertensionBPControl",
  version: "1.0.0",
  title: "Hypertension: blood pressure below 140/90",
  location: "folder:/Workspace/Users/someone/cql",
  define: "Numerator",
  periodStart: "2026-01-01",
  periodEnd: "2026-12-31",
  link: "https://ui.example/explorer/define?env=uat&open=HypertensionBPControl@1.0.0&crit=Numerator",
};

describe("the context block", () => {
  it("states each value on its own line, as the tools take it", () => {
    expect(contextLines(OPEN)).toEqual([
      "environment: uat",
      'library: HypertensionBPControl@1.0.0 ("Hypertension: blood pressure below 140/90")',
      "location: folder:/Workspace/Users/someone/cql",
      "define: Numerator",
      "period: 2026-01-01 to 2026-12-31",
      `link: ${OPEN.link}`,
    ]);
  });

  it("puts the context first and the reader's words last", () => {
    const sent = withContext("What does it count?", OPEN);
    expect(sent.split("\n")[0]).toBe("Context from the Specification Explorer (use these values as tool arguments):");
    expect(sent.endsWith("\n\nQuestion: What does it count?")).toBe(true);
  });

  it("sends only what is set, and the question alone when nothing is", () => {
    expect(contextLines({ library: "Lib" })).toEqual(["library: Lib"]);
    expect(withContext("Hello?", {})).toBe("Hello?");
    expect(withContext("Hello?", null)).toBe("Hello?");
  });

  it("names a library once when its title is its name", () => {
    expect(contextLines({ library: "Lib", version: "1", title: "Lib" })).toEqual(["library: Lib@1"]);
  });

  it("labels the chip with the narrowest true thing", () => {
    expect(contextLabel(OPEN)).toBe("Numerator");
    expect(contextLabel({ library: "Lib", version: "1" })).toBe("Lib 1");
    expect(contextLabel({})).toBe("");
  });
});
