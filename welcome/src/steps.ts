// APP-WELCOME — the welcome tour's steps, and where each one's "Explore now" goes.

import { uiPath } from "@cql-databricks/ui-kit/contract.ts";

/** APP-UI-LINKS — a step that opens the Specification Explorer names it by URL, never by import: the Specification Explorer's id, a view and
 *  the execution mode the link opens in (`APP-EXPLORER-URL`). With no `open`, the Specification Explorer opens the example
 *  measure (`APP-DEFAULT-EXAMPLE`). */
export interface ExampleTarget { view: "define" | "cql"; mode: "static" | "deck" }

/** The Specification Explorer URL an example target opens. */
export function exampleUrl(t: ExampleTarget): string {
  return uiPath("explorer", `${t.view}?mode=${t.mode}`);
}

/** SVC-EXAMPLE-NOTEBOOKS / SVC-EXAMPLE-INDEX — where every deploy publishes the runnable notebooks. Mirrored by
 *  `scripts/deploy/publish-examples.sh`, which writes them; this is the address the product links to. */
export const NOTEBOOKS_PATH = "/Shared/cql_databricks/examples";
/** The index page that is the notebooks folder's front door. */
export const EXAMPLES_PATH = `${NOTEBOOKS_PATH}/00_start_here`;

/** The browser URL of a workspace object — `https://<host>/#workspace<path>`. The host comes from the
 *  BFF (`GET /api/workspace-host`) because a Databricks App is served from `*.databricksapps.com`,
 *  a different origin from the workspace it was deployed into: the page cannot derive it. */
export function workspaceObjectUrl(host: string, path: string): string {
  return `${host.replace(/\/+$/, "")}/#workspace${path}`;
}

/** One way out of a welcome step into the product: the example measure in a view and mode, or a published
 *  notebook in the workspace (a different origin, so it opens in a new tab once the host is known). */
export type WelcomeExplore =
  | { label: string; example: ExampleTarget }
  | { label: string; notebook: string };

export interface WelcomeStep {
  id: string;
  /** The step's tab label: two or three words. */
  tab: string;
  eyebrow: string;
  title: string;
  dek: string;
  /** The figure file name under `src/figures/`, its alt text and its caption. */
  figure: { file: string; alt: string; caption: string };
  /** The first action is the primary "Explore now". */
  explore: WelcomeExplore[];
}

// APP-WELCOME — the welcome page walks through the launch story one step at a time, in its words: what CQL is,
// the three scenarios, and how it runs. Every step ends in a real place in the product. Nothing here describes a
// capability the product does not have today.
export const WELCOME_STEPS: WelcomeStep[] = [
  {
    id: "cql", tab: "What CQL is", eyebrow: "Clinical Quality Language",
    title: "Clinical rules people can read and computers can run.",
    dek: "CQL is the HL7 standard language that CMS, NCQA, the CDC and WHO use to publish clinical logic. A clinician can read a CQL rule and tell you whether it is right. CQL on Databricks compiles it to Spark and evaluates every patient at once, in your own workspace.",
    figure: { file: "cql-example.svg", alt: "A CQL library with one define that checks for an HbA1c result over 9%",
              caption: "A CQL rule that finds patients with an HbA1c result over 9% in the measurement period." },
    explore: [{ label: "Read the example measure", example: { view: "define", mode: "static" } },
              { label: "Learn the language", notebook: `${NOTEBOOKS_PATH}/02_cql_language_tour` }],
  },
  {
    id: "quality", tab: "Quality management", eyebrow: "Quality management",
    title: "Watch the rate all year, not once a year.",
    dek: "The measure you report can run every night over the whole population. The run already knows which part of the measure each member fails, so the rate and the outreach list come from one run, and care teams work from the same definition the plan reports.",
    figure: { file: "rate-all-year.svg", alt: "A measure rate tracked month by month against its target",
              caption: "A continuously refreshed dQM rate." },
    explore: [{ label: "Trace a count to one patient", example: { view: "define", mode: "deck" } },
              { label: "Run a measure in a notebook", notebook: `${NOTEBOOKS_PATH}/07_quality_measurement` }],
  },
  {
    id: "models", tab: "Open medical models", eyebrow: "Open medical models",
    title: "Share a model with the definitions of its inputs.",
    dek: "When one organization shares a model with another, the consumer rebuilds each input in its own system, and each rebuild drifts a little. The model still returns a score, but its accuracy is compromised. Define each feature in CQL and share it with the weights.",
    figure: { file: "open-medical-models-population.svg",
              alt: "Two counts of the patients who get outreach, one per definition of ED visits",
              caption: "The same 10,000 patients, scored twice by the same model. Only the definition of ED visits changed." },
    explore: [{ label: "Build a cohort and a model", notebook: `${NOTEBOOKS_PATH}/08_clinical_research` }],
  },
  {
    id: "agents", tab: "Agents", eyebrow: "The agentic learning health system",
    title: "A language agents can compute and people can check.",
    dek: "In healthcare a person reviews what an agent writes before anyone acts on it. Plain language is ambiguous, and SQL was built to query tables, not to verify clinical intent. CQL is precise and readable, and each rule is a named definition that agents and people can find and reuse.",
    figure: { file: "sql-vs-cql.svg", alt: "One rule written as AI-generated SQL beside the same rule in CQL",
              caption: "The same rule written as AI-generated SQL and as CQL." },
    explore: [{ label: "Write CQL in a notebook", notebook: `${NOTEBOOKS_PATH}/03_authoring_libraries` }],
  },
  {
    id: "how", tab: "How it works", eyebrow: "How it works",
    title: "It runs where your data already is.",
    dek: "CQL on Databricks runs as the signed-in user. Results land as Delta tables in Unity Catalog under your grants, so lineage, tags, row filters and column masks apply. Use it from %%cql cells in notebooks, Lakeflow Jobs, and Genie or any MCP client. Then point a measure at your own data.",
    figure: { file: "architecture.svg", alt: "Your tables flow through the compiler on Spark into governed result tables",
              caption: "CQL on Databricks, from your tables to governed results." },
    explore: [{ label: "Map your own data", notebook: `${NOTEBOOKS_PATH}/06_mapping_your_data` },
              { label: "All the notebooks", notebook: EXAMPLES_PATH }],
  },
];

