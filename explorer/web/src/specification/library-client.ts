// KNOWLEDGE-LAKE-DIRECT — the SPA's client for library discovery (via the BFF).
//
// Home's catalog fetches /api/explorer/libraries/discover which queries Knowledge Source UC tables
// directly — no server-side cache. Each record maps to the UI's `Definition` shape so the
// Browse/Home/Detail components are unchanged.

import { cachedGet, cachedPost, postKey, peek } from "../kit/data-cache.ts";
import { currentEnvironment, withEnvironment } from "./environment.ts";
import { reportStaleSelection } from "./stale-selection.ts";
import type { Category, Definition, MeasureFacts, Status } from "./catalog.ts";
import type { MeasureMetricsDto } from "./measures/specMetrics.ts";
import type { CohortFlowDto, FlowGateRequest } from "./measures/specFlow.ts";
import type { DefineProfile, ResultSetAddress } from "./wire.ts";
import type { ComparisonDto, DefineRef, MemberWindowsDto, RateAtRiskDto, StratumCombinationsResponse, FitnessDto, MemberDetailDto, MemberPageDto, MovementDto, StandingDefine,
              StandingsDto, StrataDto, TimelineDto, ValueSetHitsResponse, ValueSetReadDto,
              WindowAddress } from "./measures/analytics.ts";
import type { RecordReadDto, TypeReadDto } from "./measures/analyticsReads.ts";

/** RUN-CLIENT-REQUEST-REOPEN — compilation request context belongs in the POST body. */
export interface ResultReadScope {
  /** DOC-ENVIRONMENT-PICKER — the environment the calculation ran in. */
  environment: string;
  periodStart?: string;
  periodEnd?: string;
  draft?: string;
  resultSet?: ResultSetAddress;
  /** APP-COMPUTE-TARGET — the SQL warehouse to read on; omitted means the deployment's. */
  warehouseId?: string;
}

/** The record shape returned by GET /api/explorer/libraries/discover (PERF-DISCOVER-LIGHTWEIGHT). */
interface LibraryRecordDto {
  id: { name: string; version: string };
  /** RUN-ADDRESS-LOCATION — the store or folder this copy is read from. */
  location: string;
  kind: "measure" | "library";
  status: "draft" | "published";
  /** The FHIR model name from the ``using`` directive (e.g. "FHIR"). */
  model?: string;
  /** Human-readable title from the FHIR Measure resource (e.g. "Example Measure"). */
  title?: string;
  metadata: { description: string; tags: string[]; author: string };
  updated: string;
  /** BIND-DISCOVER-MEASURE-FACTS — present on a measure's record only. */
  measure?: MeasureFacts;
}

function shortDate(iso: string): string {
  const t = Date.parse(iso);
  return Number.isFinite(t) ? new Date(t).toLocaleDateString(undefined, { month: "short", year: "numeric" }) : "";
}

/** Map a library record to the catalog's `Definition` (the components' shape).
 *  PERF-DISCOVER-LIGHTWEIGHT — source is NOT included; lazy-loaded via fetchLibrarySource. */
export function toDefinition(r: LibraryRecordDto): Definition {
  const cat: Category = r.kind === "library" ? "lib" : "measure";
  const status: Status = r.status === "published" ? "pub" : "draft";
  const qualitative =
    r.kind === "library" ? "reusable" : r.status === "published" ? "Ready to run" : "Not calculated";
  const base = `${r.kind === "library" ? "Shared library" : "Measure"} · v${r.id.version}`;
  return {
    id: `${r.id.name}@${r.id.version}`,
    name: r.id.name,
    version: r.id.version,
    location: r.location,
    title: r.title || undefined,
    src: r.model ? `${base} · ${r.model}` : base,
    model: r.model || undefined,
    cat,
    status,
    stat: qualitative,
    statk: "",
    mine: r.metadata.author === "you",
    meta: `Updated ${shortDate(r.updated)}${r.metadata.author ? ` · ${r.metadata.author}` : ""}`,
    desc: r.metadata.description,
    ...(r.measure ? { facts: r.measure } : {}),
    // source omitted — lazy-loaded by fetchLibrarySource (PERF-DISCOVER-LIGHTWEIGHT).
  };
}

/** RUN-ADDRESS-LOCATION — `url` read at `location`, in the picked environment (`DOC-ENVIRONMENT-PICKER`). A folder
 *  is never served from the page's cache: the server's revision tracks the environment's knowledge, and a workspace
 *  file changes without moving it. */
function readAt<T>(path: string, location: string | null | undefined,
                   parse: (res: Response) => Promise<T>): Promise<T> {
  const url = withEnvironment(path);
  if (!location) return cachedGet(url, parse);
  const at = `${url}${url.includes("?") ? "&" : "?"}location=${encodeURIComponent(location)}`;
  return location.startsWith("folder:") ? fetch(at).then(parse) : cachedGet(at, parse);
}

/** Fetch the definitions in the picked environment's knowledge (KNOWLEDGE-LAKE-DIRECT), or those at one
 *  location (RUN-ADDRESS-LOCATION): the environment's knowledge, or one folder. */
export async function fetchDefinitions(location?: string | null): Promise<Definition[]> {
  return readAt("/api/explorer/libraries/discover", location, async (res) => {
    if (!res.ok) throw new Error(`library discover failed: ${res.status}`);
    const records = (await res.json()) as LibraryRecordDto[];
    return records.map(toDefinition);
  });
}

/** Lazy-load a single library's CQL source (PERF-DISCOVER-LIGHTWEIGHT), from its location. */
export async function fetchLibrarySource(name: string, version: string, location?: string | null): Promise<string> {
  return readAt(
    `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/source`, location,
    async (res) => {
      if (!res.ok) throw new Error(`library source fetch failed: ${res.status}`);
      const body = (await res.json()) as { source: string };
      return body.source;
    });
}

/** KNOWLEDGE-LINK-IDENTIFIER — the version a link naming `name` alone opens: the newest at `location`, else in the
 *  picked environment's knowledge. Fails with the server's reason when there is no such library. */
export async function fetchCurrentVersion(name: string, location?: string | null): Promise<string> {
  return readAt(`/api/explorer/libraries/${encodeURIComponent(name)}/current`, location, async (res) => {
    const body = (await res.json().catch(() => ({}))) as { version?: string; error?: string };
    if (!res.ok || !body.version) throw new Error(body.error ?? `no current version of ${name}: ${res.status}`);
    return body.version;
  });
}

/** DOC-OPEN-SAVE — where a library can be opened from: the picked environment's knowledge, with its schema and that
 *  schema's comment when it has one, and folders to browse from. */
export interface Locations {
  knowledge: { catalog: string; schema: string; description?: string };
  folders: { location: string; label: string }[];
}

export async function fetchLocations(): Promise<Locations> {
  const res = await fetch(withEnvironment("/api/explorer/locations"));
  if (!res.ok) throw new Error(`locations failed: ${res.status}`);
  return (await res.json()) as Locations;
}

/** DOC-OPEN-SAVE — one workspace folder: its subfolders, and the libraries it holds when it holds CQL. */
export interface FolderListing {
  path: string;
  location: string;
  folders: { name: string; path: string }[];
  libraries: Definition[];
}

export async function fetchFolder(path: string): Promise<FolderListing> {
  const res = await fetch(`/api/explorer/folders?path=${encodeURIComponent(path)}`);
  if (!res.ok) {
    const body = await res.json().catch(() => null) as { error?: string } | null;
    throw new Error(body?.error ?? `folder failed: ${res.status}`);
  }
  const body = (await res.json()) as Omit<FolderListing, "libraries"> & { libraries: LibraryRecordDto[] };
  return { ...body, libraries: body.libraries.map(toDefinition) };
}

// ── SPEC-MEASURE-METADATA — the Specification's prose for a measure ─────────
//
// Hand-mirrors the server dataclasses in `cql_databricks_explorer/specification/document/model.py`, which in turn mirror
// `schema/specification.xsd` (SPEC-XSD). When these three disagree, the XSD is right.
//
// PROSE ONLY, keyed library-qualified. Structure, polarity, metrics, source links and the Appendix
// are derived from the ELM in `specDocument.ts`; a second copy of them here could disagree with the
// first, so there isn't one.
//
// The server composes two sources into this one payload — the measure's published FHIR resource
// (`authored`, quoted verbatim and attributed) and the hand-written narration instance (`narrated`).
// Which one a field came from is on the field, so the page can say so.

/** One prose element. `provenance` decides how it renders: prose its author published is an
 *  assertion, prose interpreted about the measure is a draft, and a reader must never have to guess
 *  which they are reading (APP-NARRATIVE-PROVENANCE). */
/** SPEC-NARRATIVE-DEVICES — one line of a rule set, with its own citation.
 *
 *  SPEC-READ-REF — and its own `segments`, present only when the bullet holds something that is not
 *  prose. A bullet is where a read is most often named ("recorded on the problem list or as an
 *  encounter diagnosis"), so the binding has to work inside one and not only in the lead sentence. */
export interface SpecListItem { text: string; sourceSpan?: string; segments?: SpecSegment[] }

/** A rule set. Whether it includes or excludes is the tag it sits in (`@include`, `@exclude`,
 *  `@criteria`), and whether every item must hold is the author's own sentence. */
export interface SpecListBlock {
  block: "list";
  title?: string;
  items: SpecListItem[];
  /** The author numbered the items. The numbers carry no order of evaluation (`SPEC-RULES`). */
  numbered?: boolean;
}

/** SPEC-NARRATIVE-NOTATION — a paragraph after the lead, kept in its place among the other blocks. */
export interface SpecParagraphBlock { block: "paragraph"; segments: SpecSegment[] }

/** SPEC-NARRATIVE-NOTATION — a fenced code block, verbatim. */
export interface SpecCodeBlock { block: "code"; text: string; lang?: string }

/** A code table — the most checkable device there is. `checkAgainst` names what the rows must match
 *  (a value set, or the define whose ELM literal they transcribe). */
export interface SpecTableBlock {
  block: "table";
  columns: string[];
  rows: string[][];
  rowSpans?: (string | null)[];
  title?: string;
  checkAgainst?: string;
}

export type SpecBlock = SpecListBlock | SpecTableBlock | SpecParagraphBlock | SpecCodeBlock;

/** SPEC-METRIC-REF — a figure CITED in prose, substituted by the renderer from the metric set.
 *
 *  The instance carries the reference and never the number, which is what makes a narrated quantity
 *  falsifiable: a narrator who may only cite a figure cannot state a wrong one, and prose built around
 *  a reference does not go stale when the next run moves it. */
export interface SpecMetricRef {
  kind: "metric";
  library: string;
  define: string;
  /** Which of the metric's two grains the sentence means (`SPEC-METRIC`). */
  grain: "subject" | "element";
  /** `count` is the figure; `share` is it as a percentage of the define's base. */
  as: "count" | "share";
  /** The embed's alt text, shown in place of the absence mark when the run has no figure. */
  alt?: string;
}

/** SPEC-READ-REF — a phrase in the prose that NAMES A READ, bound to the retrieve it names.
 *
 *  The same discipline as `SpecMetricRef`, applied to data requirements: the instance carries the
 *  BINDING and the words, never a count. The renderer resolves the binding against the retrieve model
 *  derived from the ELM — the same model the CQL's own retrieve tokens resolve through — so a chip in
 *  the prose and a token in the code can never mean different reads.
 *
 *  `text` is the PROSE ("the problem list"), because the sentence has to go on reading as a sentence;
 *  `profile` is the identifier the compiler emits as `templateId`. A binding that resolves to no
 *  retrieve renders as plain prose: degraded, never wrong. */
export interface SpecReadRef {
  kind: "read";
  text: string;
  /** QICore / US Core profile, last segment only — `qicore-condition-encounter-diagnosis`. */
  profile?: string;
  /** Unqualified FHIR type, for an unprofiled read. Resolves to the first read of that type. */
  type?: string;
  /** SPEC-INLINE-ANCHOR — the line of the enclosing define where this read is issued, so a bullet naming
   *  two reads anchors each to its own line instead of carrying one widened span over both. */
  sourceSpan?: string;
}

/** SPEC-DEFINE-REF — a phrase in the prose that NAMES ANOTHER ELEMENT, bound to the define it names.
 *
 *  The third and last of the inline bindings, and the one that closes the asymmetry the other two made
 *  visible: a define was followable inside a CQL block and inert in the sentence explaining it, which is
 *  backwards for a document whose premise is that the reader does not need the code
 *  (`SPEC-EXPLAIN-ACCOUNTING`). `ConceptRef` / `RuleRef` had been in the schema for exactly this since
 *  the first draft; the loader flattened them until now.
 *
 *  `text` is the PROSE ("primary example condition diagnosis"), not the declared name — substituting the
 *  latter would put `Example Condition Diagnosis` in title case mid-sentence. Library-qualified,
 *  because two libraries may declare one name. Resolving to nothing renders as plain prose. */
export interface SpecDefineRef {
  kind: "define";
  text: string;
  library: string;
  define: string;
  /** The narrator's assertion of what kind of element this is, for the type chip. The document's own
   *  structure wins where they disagree — this is a pointer, not a second definition. */
  elementKind: "concept" | "rule";
  /** SPEC-INLINE-ANCHOR — the reference site's line. ABSENT for a transitive mention: a phrase naming
   *  something two steps down the chain has no line in this body, and the reference is its own anchor. */
  sourceSpan?: string;
}

/** A stretch of plain prose between citations. */
export interface SpecTextRun { kind: "text"; text: string }

/** SPEC-PARAMETER-REF — an execution parameter's VALUE cited in prose.
 *
 *  The only inline reference that needs no run: a parameter is an execution INPUT selected in the compute
 *  pill (`APP-EXEC-PARAMS`), so `the <ref/> measurement period` renders as *the 2026 measurement period*
 *  in Static exactly as in Live. It carries the CQL parameter's name and never its value, because a typed
 *  year is wrong the moment anyone steps the period. Unresolved, it renders nothing. */
export interface SpecParameterRef {
  kind: "parameter";
  /** The CQL parameter's declared name — `Measurement Period`. */
  name: string;
  /** The embed's alt text, shown when the parameter has no value. */
  alt?: string;
}

/** SPEC-TERMINOLOGY-REF — a phrase in the prose that NAMES A VALUE SET or a DIRECT REFERENCE CODE.
 *
 *  The last gap in `SPEC-EXPLAIN-ACCOUNTING`'s outward coverage, and the one a clinical reviewer is most
 *  likely to want: terminology decides which patients match, and it was the only linkable thing accounted
 *  for in prose alone — the OID sat in the Appendix with no way to reach it from the sentence naming it,
 *  while the identical name inside the CQL block was followable.
 *
 *  ONE KIND FOR BOTH, resolved out of the Appendix by `(library, name)`; whether it is a value set or a
 *  code is DERIVED there rather than declared here, because that is a fact the ELM states and
 *  `SPEC-EXPLAIN-INPUTS` forbids a narrator to write identifiers the compiler established.
 *
 *  `text` is the PROSE ("an example condition diagnosis"), `name` is the DECLARATION (`Example Condition Diagnoses`).
 *  Library-qualified, because value-set names repeat across an include closure and resolving to the wrong
 *  OID is a clinical error, not a navigation one. Never carries the OID. Unresolved, it renders as prose. */
export interface SpecTerminologyRef {
  kind: "terminology";
  text: string;
  library: string;
  name: string;
  /** SPEC-INLINE-ANCHOR — the line where this define USES the terminology, not the header that declares
   *  it: the declaration is what the reference already leads to. */
  sourceSpan?: string;
}

/** SPEC-INLINE-ANCHOR — a phrase bound to lines of its own define (`[readings in the period](#L3-L5)`).
 *  The words stay prose, and the citation after them opens the define's CQL with those lines marked. */
export interface SpecSpanRef { kind: "span"; text: string; sourceSpan: string }

/** SPEC-INLINE-CHART — a small chart cited in prose. It names a define and never carries a number: the
 *  renderer fills it from the run, as it fills a `SpecMetricRef`. `progress` is the define's figure against
 *  its base. `histogram` is the `by` cut of the define's subjects from its data profile. */
export interface SpecChartRef {
  kind: "chart";
  chart: "progress" | "histogram";
  library: string;
  define: string;
  grain: "subject" | "element";
  by?: string;
  /** The embed's alt text, shown in place of the absence mark when the run has no figure. */
  alt?: string;
}

export type SpecSegment =
  SpecTextRun | SpecMetricRef | SpecReadRef | SpecDefineRef | SpecParameterRef | SpecTerminologyRef
  | SpecSpanRef | SpecChartRef;

/** SPEC-NARRATIVE-TAGS — the tags read above a `define`. `include`, `exclude` and `criteria` each hold
 *  one rule set. */
export type ElementTag =
  "title" | "description" | "include" | "exclude" | "criteria" | "comment" | "rationale" | "guidance";

/** SPEC-NARRATIVE-NOTATION — one library's authored prose, parsed on the server from its tags and sent
 *  with the ELM on `/api/explorer/translate`. The client renders it and never parses a tag. */
export interface LibraryNarrative {
  library: string;
  version: string;
  /** Root tags by tag name (`description`, `intent`, `clinicalRationale`, …), plus `nonGoals`. */
  overview: Partial<Record<"description" | "intent" | "clinicalRationale" | "clinicalRecommendation"
    | "scope" | "guidance" | "howToRead", NarratedText>> & { nonGoals?: NarratedText[] };
  /** Define name to its element tags. */
  elements: Record<string, Partial<Record<ElementTag, NarratedText>>>;
}

export interface NarratedText {
  /** The PLAIN-TEXT projection — a nav summary, a catalogue row, a title attribute. A cited figure
   *  reads as "—" here, because a one-line summary has no metric set to resolve against. */
  text: string;
  /** The inline content, present ONLY where some of it is not prose. Prose with nothing to resolve is
   *  fully described by `text`, so the wire does not carry a single-run copy of every sentence; the
   *  renderer normalises the absent case to one run and therefore still has one path. */
  segments?: SpecSegment[];
  /** Device blocks following the lead prose, in document order. */
  blocks?: SpecBlock[];
  /** SPEC-NARRATIVE-DEVICES — the lines of the define's CQL this prose is ABOUT ("2-5"). Provenance
   *  says whose words these are; this says what they describe, which is what makes them checkable. */
  sourceSpan?: string;
  provenance: "authored" | "narrated" | "derived";
  /** WHO asserted it — set on `authored` prose ("Example Measure Steward"). */
  author?: string;
  /** WHERE it was quoted from, `canonical|version`. What makes the quotation checkable. */
  sourceRef?: string;
  /** A separate axis UNDER `narrated` — how the prose was produced, not what it is. */
  method?: "ai-drafted" | "human-written";
  reviewState?: "unreviewed" | "reviewed" | "accepted";
  reviewedBy?: string;
  reviewedOn?: string;
  /** SPEC-NARRATIVE-TAGS — the CQL annotation tag this prose belongs in (`intent`, `guidance`, …).
   *  What Accept writes back to, and what makes the tag alignment machine-checkable. */
  sourceTag?: string;
}

/** The narration triple (+ title) for one define, whatever role it plays in the document. A reader
 *  asks the same three questions of a population, a Concept and a Rule (explorer/docs/design.md#narrative-tags). */
export interface SpecNarrationDto {
  title?: NarratedText;
  /** WHAT it is. */
  description?: NarratedText;
  /** WHY it matters clinically. */
  rationale?: NarratedText;
  /** HOW TO READ IT — boundaries, tie-breaks, the misreading people actually make. */
  guidance?: NarratedText;
}

/** `Overview/Intent` — why the measure exists, the clinical reasoning behind it, and the guideline it
 *  operationalises. Three separately authored fields, never concatenated. */
export interface SpecIntent {
  statement?: NarratedText;
  clinicalRationale?: NarratedText;
  recommendation?: NarratedText;
}

/** `Overview/ScopeNonGoals` — the boundary. `nonGoals` is a list because each is cited and reviewed
 *  on its own; an absent list means nobody wrote one down, not that there are none. */
export interface SpecScopeNonGoals {
  inScope?: NarratedText;
  nonGoals?: NarratedText[];
}

export interface SpecOverview {
  description?: NarratedText;
  intent?: SpecIntent;
  scope?: SpecScopeNonGoals;
  /** The measure AUTHOR's "how to read it" (`Measure.usage`) — how the logic is meant to be applied.
   *  Distinct from `howToRead`, which is about this document and is the product's voice. */
  guidance?: NarratedText;
  howToRead?: NarratedText;
}

/** One `Measure.relatedArtifact` — the evidence the measure cites. */
export interface SpecCitation { label?: string; citation?: string; url?: string }

/** One measure's prose, ready to join onto the derived document by `"<library>::<define>"`. */
export interface SpecificationOverlay {
  library: string;
  version: string;
  title?: string;
  /** SPEC-SCORING-METHODOLOGY — the DECLARED scoring type (`Identity/@scoring`). The document explains
   *  how the measure is scored from this rather than inferring it from which populations exist; absent
   *  means it says nothing about scoring. */
  scoring?: string;
  generated?: string;
  /** Which artifact wins when this document and the CQL appear to disagree. */
  precedence?: string;
  overview: SpecOverview;
  /** "<library>::<define>" -> that define's narration. Library-qualified because two libraries may
   *  declare one name, and an unqualified key attaches the wrong prose to the wrong define. */
  elements: Record<string, SpecNarrationDto>;
  libraryOverviews: Record<string, NarratedText>;
  /** SPEC-LICENSE — the steward's terms, verbatim. Shown with the document, never summarised. */
  copyright?: NarratedText;
  disclaimer?: NarratedText;
  citations?: SpecCitation[];
}

/** SPEC-ANCHOR — the overlay's join key. Must match `element_key()` on the server exactly. */
export function overlayKey(library: string, define: string): string {
  return `${library}::${define}`;
}

/** Fetch the Specification overlay for a library. Null when none is published for it — most
 *  libraries have none, and the document then renders from the CQL alone. */
export async function fetchSpecification(name: string, version: string,
                                         location?: string | null): Promise<SpecificationOverlay | null> {
  return readAt(
    `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/specification`, location,
    async (res) => (res.ok ? ((await res.json()) as SpecificationOverlay) : null));
}

/** SPEC-DATA-REQUIREMENTS — one `Library.dataRequirement` entry: what the logic READS.
 *
 *  Mirrors the FHIR element, not a shape of our own, because that is what the CQL translator emits and
 *  what the published eCQM package ships. The grain is one per (type, profile, filter) TRIPLE, not one
 *  per resource type: a QI-Core measure reads Condition twice — as problems-health-concerns and as
 *  encounter-diagnosis — and those are different data with different bindings. */
export interface DataRequirement {
  /** FHIR resource type: `Condition`, `Encounter`, `Observation`. */
  type: string;
  /** QICore / US Core profile canonicals. What distinguishes two reads of one resource type. */
  profile?: string[];
  /** Element paths the logic actually touches — what a binding has to supply. Not recoverable from a
   *  source scan, and the reason this comes from the translator rather than a regex. */
  mustSupport?: string[];
  codeFilter?: { path?: string; valueSet?: string; code?: { code?: string; system?: string; display?: string }[] }[];
  dateFilter?: { path?: string; valuePeriod?: { start?: string; end?: string } }[];
}

/** Fetch what a library reads. `[]` is a real answer — a library of pure type conversions reads
 *  nothing — so it is not distinguished from a library whose resource carries none. A failed read REJECTS
 *  with the server's reason (`KNOWLEDGE-FAIL-LOUD`): an empty list there would claim the library reads nothing. */
export async function fetchDataRequirements(name: string, version: string,
                                            location?: string | null): Promise<DataRequirement[]> {
  return readAt(
    `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/data-requirements`, location,
    async (res) => {
      if (!res.ok) {
        const body = await res.json().catch(() => null) as { error?: string } | null;
        throw new Error(body?.error ?? `data requirements failed: ${res.status}`);
      }
      const body = (await res.json()) as { dataRequirements: DataRequirement[] };
      return body.dataRequirements;
    });
}

// ── APP-DATA-PROFILE — one define's data profile ───────────────────────────────────────────────

/** Fetch the data profile for one define: the sample of returned values, the value profile, code-hit
 *  frequency, temporal spread, and the demographic and date stratifications.
 *
 *  Library-qualified because two libraries may declare one name (`SPEC-ANCHOR`), so an unqualified
 *  request would profile the wrong define.
 *
 *  THE SCOPE IS PART OF THE QUESTION, as it is for the metric set: a profile is a fact about ONE
 *  evaluation — one data source over one measurement period — so the same define has different true
 *  distributions per scope, and the server cannot locate the result relation without it. A profile read
 *  from a different evaluation than the figures rendered above it is the two-surfaces-disagreeing
 *  failure `APP-SPEC-MODEL` names, which is why the scope is required rather than defaulted.
 *
 *  Returns `null` rather than throwing: the profile is an ENRICHMENT of a document that reads without
 *  it, so its absence is a section that does not render, not a page that fails
 *  (the same split `/data-requirements` and `/specification` already draw). That includes the 409 for a
 *  define this evaluation never materialized. The provenance on the payload — now per BLOCK, since some
 *  are derived and some are still sampled — is the caller's to surface, never this function's to hide. */
function defineProfileUrl(
  name: string, version: string, define: string,
): string {
  return `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}`
    + `/defines/${encodeURIComponent(define)}/profile`;
}

export async function fetchDefineProfile(
  name: string, version: string, define: string, defineLibrary: string,
  scope: ResultReadScope,
): Promise<DefineProfile | null> {
  return cachedPost(
    defineProfileUrl(name, version, define), { defineLibrary, ...scope },
    // A 409 still reads as no profile, after a stale one is reported (`figures`); any other failure too.
    async (res) => (res.ok ? ((await res.json()) as DefineProfile)
      : res.status === 409 ? figures<DefineProfile>(scope)(res) : null));
}

/** What the data cache already holds for this profile, synchronously, or `undefined` on a miss
 *  (`PERF-CLIENT-REVISION`).
 *
 *  Exported from HERE, beside the fetch, because both derive the key from ONE url builder. A caller
 *  that rebuilt the URL to peek would be a second definition of the cache key, free to drift from the
 *  one the fetch writes under — and the failure would be a permanent miss that looks like a cold cache.
 *
 *  `undefined` for a miss, never `null`: a cached profile may legitimately BE `null` (a define this
 *  evaluation never materialized, the 409), and collapsing the two would refetch that absence forever.
 */
export function peekDefineProfile(
  name: string, version: string, define: string, defineLibrary: string,
  scope: ResultReadScope,
): DefineProfile | null | undefined {
  return peek<DefineProfile | null>(
    postKey(defineProfileUrl(name, version, define), JSON.stringify({ defineLibrary, ...scope })));
}

// ── every figure the Specification renders ────────────────────────────────

/** The figure reads' shared status handling, for a read of `scope`'s selection (null for a read of none).
 *
 *  A 409 is the server's refusal for this scope — most often "nothing computed here yet" — and is a
 *  real answer: the document reads without figures, so it is `null` and renders as absence. A STALE
 *  refusal says more: the selection the page holds no longer stands, because a refresh replaced its
 *  results or is replacing them now (RUN-CLIENT-REQUEST-REOPEN). That is reported (`stale-selection.ts`),
 *  so the measure page reopens the calculation for its current selection instead of showing nothing.
 *  Any other failure is a fault and throws with the server's error text, so the caller can show it. */
function figures<T>(scope: ResultReadScope | null): (res: Response) => Promise<T | null> {
  return async (res) => {
    if (res.ok) return (await res.json()) as T;
    const body = await res.json().catch(() => null) as { error?: string; stale?: boolean } | null;
    if (res.status === 409) {
      const selection = scope?.resultSet?.selection_id;
      if (body?.stale && selection) reportStaleSelection(selection, body.error ?? "the results are unavailable");
      return null;
    }
    throw new Error(body?.error ?? `figures failed: ${res.status}`);
  };
}

/** APP-COHORT-ALGEBRA — where the cohort went at each gate, and which criterion was decisive.
 *
 *  A POST for the same reason the metric read is one: the GATES ARE THE QUESTION. The client owns the
 *  decomposition (`SPEC-CONCEPTS`, `specDocument.ts`) and re-reads it into the body; the server has no
 *  ELM graph and adds only figures. Null on a 409 — the rail simply does not render (`figures`).
 */
export async function fetchCohortFlow(
  name: string, version: string,
  gates: FlowGateRequest[],
  scope: ResultReadScope,
): Promise<CohortFlowDto | null> {
  if (gates.length === 0) return null;
  return cachedPost(
    `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/flow`,
    { gates, ...scope },
    figures<CohortFlowDto>(scope));
}

/** Fetch the whole measure's metric set: the two grains per define, plus the evaluated-subject total.
 *
 *  ONE REQUEST FOR THE WHOLE DOCUMENT, not one per define. `SPEC-ATTRITION` renders each figure beside
 *  its base, so the numbers have to be coherent — a Denominator larger than the Initial Population it
 *  narrows is not a rounding difference — and coherence cannot be assembled from independent requests.
 *
 *  A POST because the body IS the question: the client sends the defines and their ELM result types,
 *  since it owns that determination (`APP-SPEC-MODEL`) and a server-side re-derivation could
 *  disagree with it.
 *
 *  THE SCOPE IS PART OF THE QUESTION TOO. A figure is a fact about one complete selection — one data source
 *  over one measurement period — so the same measure has different true numbers per scope, and the server
 *  cannot even locate the result tables without it (`RUN-CLIENT-RESULT-SETS`). Required, not optional:
 *  a request without it has no answer rather than a default one.
 *
 *  `null` for the 409 the server returns when it has no figures for this scope (`figures`).
 *  Any other failure throws with the server's error. */
export async function fetchMeasureMetrics(
  name: string, version: string,
  defines: {
    name: string; library: string; resultType: string | null;
    /** SPEC-POPULATION-CASCADE — the cohort the define is counted among (`specMetrics.MetricCohort`). */
    cohort: { allOf: { name: string; library: string }[]; noneOf: { name: string; library: string }[] };
  }[],
  scope: ResultReadScope,
  /** RUN-CLIENT-MEASURE-SCORE — the declared scoring the server scores under; null returns no score. */
  scoring: string | null = null,
): Promise<MeasureMetricsDto | null> {
  return cachedPost(
    `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/metrics`,
    { defines, ...scope, scoring },
    figures<MeasureMetricsDto>(scope));
}

// ── APP-ANALYTICS — the Analytics view's reads ─────────────────────────────────────────────────

const libraryPath = (name: string, version: string, rest: string) =>
  `/api/explorer/libraries/${encodeURIComponent(name)}/${encodeURIComponent(version)}/${rest}`;

/** APP-RATE-BY-STRATUM — the measure scored in each bin of each subject cut. Null on a 409 (`figures`). */
export async function fetchStrata(name: string, version: string, scope: ResultReadScope,
                                  scoring: string): Promise<StrataDto | null> {
  return cachedPost(libraryPath(name, version, "strata"), { ...scope, scoring }, figures<StrataDto>(scope));
}

/** APP-COMPARE-DEFINES — who meets `a` only, both, and `b` only, within `within` when it is given. */
export async function fetchComparison(name: string, version: string, scope: ResultReadScope,
                                      a: DefineRef, b: DefineRef, within: DefineRef | null): Promise<ComparisonDto | null> {
  return cachedPost(libraryPath(name, version, "compare"), { ...scope, a, b, within }, figures<ComparisonDto>(scope));
}

/** APP-MEMBER-LIST — one page of the Initial Population, with the criteria of one gate. */
export async function fetchMembers(name: string, version: string, scope: ResultReadScope, query: {
  scoring: string; criteria: DefineRef[]; landing: string | null; search: string | null; limit: number; offset: number;
}): Promise<MemberPageDto | null> {
  return cachedPost(libraryPath(name, version, "members"), { ...scope, ...query }, figures<MemberPageDto>(scope));
}

/** APP-MEMBER-DETAIL — one patient's result at each define. The id goes in the body, never in the URL. */
export async function fetchMemberDetail(name: string, version: string, scope: ResultReadScope, subject: string,
                                        defines: DefineRef[]): Promise<MemberDetailDto | null> {
  return cachedPost(libraryPath(name, version, "members/detail"), { ...scope, subject, defines },
                    figures<MemberDetailDto>(scope));
}

/** APP-VALUESET-HITS — the codes the environment's data carries for each value set the measure reads. */
export async function fetchValueSetHits(environment: string, warehouseId: string | null | undefined,
                                        reads: ValueSetReadDto[]): Promise<ValueSetHitsResponse | null> {
  return cachedPost("/api/explorer/valueset-hits", { environment, warehouseId, reads }, figures<ValueSetHitsResponse>(null));
}

/** APP-RATE-MOVEMENT — how many patients moved between each pair of landings from one window to a later one. */
export async function fetchMovement(name: string, version: string, environment: string,
                                    warehouseId: string | null | undefined, scoring: string,
                                    earlier: WindowAddress, later: WindowAddress): Promise<MovementDto | null> {
  return cachedPost(libraryPath(name, version, "movement"), { environment, warehouseId, scoring, earlier, later },
                    figures<MovementDto>(null));
}

/** APP-PATIENT-TIMELINE — one patient's records of each type the measure reads. The id travels in the body. */
export async function fetchTimeline(name: string, version: string, scope: ResultReadScope, subject: string,
                                    reads: RecordReadDto[], defines: DefineRef[]): Promise<TimelineDto | null> {
  return cachedPost(libraryPath(name, version, "members/timeline"), { ...scope, subject, reads, defines },
                    figures<TimelineDto>(scope));
}

/** APP-PATIENT-STANDING — where one patient's values sit among the Initial Population's. */
export async function fetchStanding(name: string, version: string, scope: ResultReadScope, subject: string,
                                    defines: StandingDefine[]): Promise<StandingsDto | null> {
  return cachedPost(libraryPath(name, version, "members/standing"), { ...scope, subject, defines },
                    figures<StandingsDto>(scope));
}

/** APP-DATA-FITNESS — the environment's data for each type the measure reads. */
export async function fetchFitness(environment: string, warehouseId: string | null | undefined, reads: TypeReadDto[],
                                   periodEnd: string, months: number, reaches: string | null): Promise<FitnessDto | null> {
  return cachedPost("/api/explorer/fitness", { environment, warehouseId, reads, periodEnd, months, reaches },
                    figures<FitnessDto>(null));
}

/** APP-RATE-AT-RISK — of the not-met patients, those whose every failed Numerator criterion is one of `risky`. */
export async function fetchRateAtRisk(name: string, version: string, scope: ResultReadScope, query: {
  scoring: string; criteria: DefineRef[]; polarity: string; risky: number[];
}): Promise<RateAtRiskDto | null> {
  return cachedPost(libraryPath(name, version, "at-risk"), { ...scope, ...query }, figures<RateAtRiskDto>(scope));
}

/** APP-FAILURE-COMBINATIONS-BY-STRATUM — one gate's failure sets within each bin of each subject cut. */
export async function fetchStratumCombinations(name: string, version: string, scope: ResultReadScope,
                                               gate: FlowGateRequest): Promise<StratumCombinationsResponse | null> {
  return cachedPost(libraryPath(name, version, "strata/combinations"), { ...scope, gate },
                    figures<StratumCombinationsResponse>(scope));
}

/** APP-PATIENT-WINDOWS — one patient's landing in each swept window. The id travels in the body. */
export async function fetchMemberWindows(name: string, version: string, environment: string,
                                         warehouseId: string | null | undefined, scoring: string, subject: string,
                                         windows: WindowAddress[]): Promise<MemberWindowsDto | null> {
  return cachedPost(libraryPath(name, version, "members/windows"),
                    { environment, warehouseId, scoring, subject, windows }, figures<MemberWindowsDto>(null));
}
