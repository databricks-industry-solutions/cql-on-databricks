// APP-MEASURE-DOC / APP-LIVING-MEASURE — the Narrative view: the specification rendered as a
// published measure technical spec (spec register — serif on oat). Long-form and readable; toggled
// Live, run figures are computed in surgically: a compact figure + bar beside each population heading.
// Static reads as the pure published spec (no numbers).
//
// APP-SPEC-MODEL — WHAT the document contains is not decided here. This component renders the spec
// model it is handed (specModel.ts) — the same object the left nav renders — so the two surfaces cannot
// disagree. Overload groups arrive already collapsed to one entry carrying its variants, and eliminated
// defines are already filtered. NO dependency-graph chrome here — that lives in the classic authoring
// Narrative.
//
// SPEC-NARRATIVE-TAGS — every criterion answers THREE questions, not one. "What is this" alone is what
// makes a document unreadable to a clinician: `Initial Population` renders as "the eligible
// cohort before any exclusions", which restates the name and tells a reviewer nothing they can act on.
// So a population, a Concept and a Rule all render the same triple — WHAT it is, WHY it matters, HOW
// TO READ IT — and the prose arrives already merged from the CQL's own tags and the Specification
// overlay (`specDocument.ts`), each field carrying its own provenance.
//
// ONLY THE AUTHOR'S WORDS (APP-NARRATIVE-PROVENANCE, DOC-EXPLAIN-REMOVE). Every sentence on the page is
// one the measure's author published — a CQL `@` tag, or a field of the FHIR `Measure` resource, which
// carries a byline. Nothing interpreted is shown; Genie One explains on request, in the Genie panel.

import { Fragment, useCallback, useEffect, useLayoutEffect, useMemo,
  useRef, useState, type ReactNode, type MouseEvent } from "react";
import { createPortal } from "react-dom";
import type { Definition } from "../catalog.ts";
import type { ElmLibraryInfo } from "../authoring/elmDefines.ts";
import { overlayKey, type NarratedText, type SpecBlock, type SpecChartRef, type SpecDefineRef,
  type SpecListBlock, type SpecificationOverlay, type SpecMetricRef, type SpecReadRef,
  type SpecParameterRef, type SpecSegment, type SpecSpanRef, type SpecTerminologyRef } from "../library-client.ts";
import type { SpecRetrieve } from "./specRetrieves.ts";
import { terminologyAnchor as termAnchor, useSpecLens, type ReadLens, type TermLens }
  from "./specLens.ts";
import { Markdown, MarkdownInline } from "../markdown.tsx";
import { CqlCode, type CqlLinker } from "../authoring/cqlHighlight.tsx";
import { Play, Copy, Focus, Genie, ChevronDown, OpenRef, Pin } from "@cql-databricks/ui-kit/icons.tsx";
import { FunnelView } from "./Funnel.tsx";
import { cqlBlockOpen, useCqlFold } from "./cqlFold.tsx";
import { usePrinting } from "./specPrint.tsx";
import { ALL_PATIENTS, isDefineSelected, isRetrieveSelected, periodLabel, selectionToken, type Funnel, type Selection } from "./model.ts";
import type { ProfileStratum } from "../wire.ts";
import { formatShare, metricKey, metricTitle, resolveMetric, type MetricSet } from "./specMetrics.ts";
import { readValue } from "./defineValue.ts";
import { readoutText, scoringLabel, scoringMethodology, type Readout } from "./specScoring.ts";
import { entriesByName, type SpecEntry, type SpecLibrary, type SpecModel } from "./specModel.ts";
// SPEC-REF-LENS — the lens renders the INSPECTOR's own body rather than a summary of it, so the pane's
// three tabs, its scope identity and its profile fetch are imported rather than re-expressed here. The
// edge is one-way (this document reads the inspector; the inspector never reads the document), which is
// what keeps it a shared component and not a cycle.
import { InspectorIdentity, InspectorScope, useDefineProfile, useInspectorTab,
  type InspectorContext, type ProfileScope } from "./Workbench.tsx";
import {
  isNarrated, proseRuns,
  type SpecDefineView, type SpecDocument,
  type SpecMetric, type SpecNarration, type SpecProse, type SpecScope,
} from "./specDocument.ts";

type SectionKey = "overview" | "libraries" | "datareq" | "terminology" | "terms" | "howto" | `inc-${string}`;

export function MeasureNarrative({ definition, metrics, readCounts, funnel, live, selected, onSelect, onNavigate, onRunCell, results, spec, elmInfo, overlay, doc, retrieves = [], dataRequirementsError = null, namedTerminology, parameters = {}, profileScope = null }: {
  definition: Definition;
  /** SPEC-REF-LENS / APP-DATA-PROFILE — which evaluation a reference lens profiles when a reader opens
   *  one. The lens renders the inspector's own tabs, and a profile is a fact about ONE evaluation, so the
   *  document has to be told which — exactly as the pane is.
   *
   *  NAMED `profileScope` RATHER THAN `scope`: this document already has a `scope`, and it is a different
   *  thing entirely (`SpecScope` — the measure's in-scope statement and its non-goals, rendered as prose).
   *  Two meanings for one word in one file is how the wrong one gets read.
   *
   *  Null with no data source selected, and then the lens asks for nothing and its tabs say so — the same
   *  degradation the pane makes, because it IS the pane. */
  profileScope?: ProfileScope | null;
  /** APP-SPEC-MODEL — every figure this document renders, from one payload. The nav reads the
   *  same set through the same resolver, so a row and its section cannot print different numbers. */
  metrics: MetricSet | null;
  /** SPEC-READ-REF — subjects behind each READ, keyed by the retrieve key. A read this evaluation did
   *  not materialize is ABSENT from the map rather than zero (`SPEC-METRIC`), which is what lets a
   *  bound phrase render its words with no chip instead of claiming nothing matched. */
  readCounts?: Map<string, number> | null;
  /** SPEC-REPORTED-RESULT — the population funnel, derived from the same figures. */
  funnel: Funnel | null;
  /** APP-LIVING-MEASURE — false = the pure published spec; true = figures computed into it. */
  live: boolean;
  /** APP-LOGIC-VIEW — the criterion selected across nav ↔ Spec (persistent). */
  selected: Selection | null;
  onSelect: (sel: Selection) => void;
  /** SPEC-REF-LENS — follow a reference: select it AND scroll to the section that renders it.
   *  Distinct from `onSelect`, which toggles selection in place — clicking a reference is navigation
   *  and leaving the reader where they were is the bug this exists to fix. */
  onNavigate: (sel: Selection) => void;
  /** APP-SPEC-CELLS — a cell "Run" (compute so this criterion's figure appears). */
  onRunCell: (name: string) => void;
  /** APP-DEBUG — the per-subject results from the run, keyed by subject id → define → value.
   *  Passed through to each SpecCell so it can render a "View results" output table. */
  results?: Record<string, Record<string, unknown>> | null;
  /** APP-SPEC-MODEL — the specification to render, already collapsed and filtered. The left nav
   *  renders this same object; nothing about membership is re-derived here. */
  spec: SpecModel;
  /** APP-CQL-AUTHORITATIVE — library identity from the compiler's ELM output. */
  elmInfo: ElmLibraryInfo;
  /** The Specification overlay (null when none is published). Only
   *  the Overview, the library overviews and the Appendix are read from it HERE; per-define prose has
   *  already been merged into `doc` by `buildSpecDocument`, so the two cannot disagree. */
  overlay?: SpecificationOverlay | null;
  /** SPEC-DOCUMENT — the derived structure: populations → Concepts → Rules, plus COMMON. Derived from
   *  `spec`, so the two cannot disagree (APP-SPEC-MODEL). */
  doc: SpecDocument;
  /** SPEC-DATA-REQUIREMENTS — every read the VISIBLE logic performs, one row per (type, profile,
   *  filter) triple, each carrying the reachable defines that issue it and the anchor back to their
   *  CQL. Derived from the ELM so elimination governs it, enriched with `mustSupport` from the
   *  published resource (`specRetrieves.ts`). */
  retrieves?: SpecRetrieve[];
  /** SPEC-DATA-REQUIREMENTS — why the published resource could not be read, so `mustSupport` is absent (`KNOWLEDGE-FAIL-LOUD`).
   *  The reads themselves come from the ELM and still render; the section says what is missing and why. */
  dataRequirementsError?: string | null;
  /** SPEC-DERIVED-APPENDIX — the terminology the VISIBLE logic names, `library::name`. Elimination
   *  governs terminology exactly as it governs defines and reads: a value set only an unreachable
   *  define mentions is one this measure does not use, and listing it invites a reader to expand
   *  codes for a rule that never fires.
   *
   *  REQUIRED, and deliberately so. Optional with `?? true` behind it, "over-listing beats dropping a
   *  real binding" is the reasoning, and it is wrong in the way permissive defaults usually are: the
   *  prop is never wired to this component, the fallback lists all 34 declarations, and the page looks
   *  exactly as it would if the filter worked. The nav, which does receive it, quietly disagrees. A
   *  required prop makes the same mistake a compile error. */
  namedTerminology: { valueSets: Set<string>; codes: Set<string> };
  /** SPEC-PARAMETER-REF — the execution parameters this document is scoped to, by CQL parameter name.
   *  Run INPUTS, not results (`APP-EXEC-PARAMS`), so prose citing one resolves with no data source. */
  parameters?: Record<string, string>;
}) {
  const header = { name: elmInfo.name, version: elmInfo.version, fhir: elmInfo.fhirVersion };
  const populations = spec.populations;
  const isMeasure = definition.cat !== "lib";

  // APP-SPEC-COLLAPSE — every top-level section (overview, populations, supporting, plumbing) is
  // individually collapsible, driven by one set of collapsed keys. The Overview always shows
  // (description + how-to lead the doc). There is no Collapse/Expand-all control — sections toggle one at a time.
  const [collapsed, setCollapsed] = useState<Set<SectionKey>>(new Set());
  const toggle = (k: SectionKey) => setCollapsed((s) => { const n = new Set(s); if (n.has(k)) n.delete(k); else n.add(k); return n; });

  // A selection must land on a VISIBLE section, so the card that holds it opens
  // when the selection is made: tinting a row the reader cannot see is not landing on it. Every define
  // and population renders under Libraries and every read under Data requirements, so the selection's
  // KIND names its card.
  //
  // KEYED ON THE SELECTION OBJECT, not on a holds-boolean transition (the nav's `useRevealOnSelect`).
  // Selection is persistent, so "a define is selected" is true almost always and a boolean edge would
  // fire only on the first selection ever made — collapse the card, pick a DIFFERENT define in the nav,
  // and nothing opened. The object is the workspace's memo over the URL token (`APP-URL-ROUTING`),
  // so its identity changes exactly when the SELECTION changes — between two criteria of one card
  // included, which is the case the boolean misses. Re-selecting the same criterion changes no state
  // at all (the URL is the state and it is already there); the reader can still shut a card that holds
  // the selection, and it stays shut until the selection next changes.
  //
  // A LAYOUT effect, as are the two reveals below it. The workspace scrolls to the selection one frame
  // after the click (`selectFromNav`), and a passive effect commits the expansion asynchronously —
  // sometimes after that frame, so the scroll either finds nothing to scroll to or sets off smoothly
  // toward a position the expansion then moves. A layout effect commits in the same flush as the
  // selection render, before anything paints or scrolls, so the scroll always measures the final page.
  const openSection = useCallback((k: SectionKey) => setCollapsed((s) => {
    if (!s.has(k)) return s;
    const n = new Set(s); n.delete(k); return n;
  }), []);
  useLayoutEffect(() => {
    if (selected) openSection(selected.kind === "retrieve" ? "datareq" : "libraries");
  }, [selected, openSection]);

  // SPEC-DEFINITIONS — a catalogue row's one-liner is the SAME narration the criteria sections show,
  // looked up library-qualified. One narration per define, reused wherever the define appears, so the
  // catalogue and the criteria can never state different things about it. There is no generic blurb
  // map behind this: a define nobody has narrated shows nothing, which is honest, where
  // "computed over the population by the measure logic" is noise dressed as information.
  const defBlurb = (library: string, name: string): string | null =>
    overlay?.elements[overlayKey(library, name)]?.description?.text ?? null;

  const overview = overlay?.overview;

  // SPEC-NARRATIVE-TAGS — Scope & Non-Goals is ONE lane of prose: `@scope` states the boundary and each
  // `@nonGoal` states a piece of it, in that order. Ordering them into one list is what lets them share
  // one EXPLAIN chip (`proseRuns`), and the `kind` is only how each item renders — a paragraph or a
  // bullet — never what it is for provenance.
  const scopeItems: ScopeItem[] = [
    ...(overview?.scope?.inScope ? [{ kind: "scope", prose: overview.scope.inScope } as const] : []),
    ...(overview?.scope?.nonGoals ?? []).map((prose) => ({ kind: "nonGoal", prose }) as const),
  ];
  const scopeRuns = proseRuns(scopeItems, (it) => toProse(it.prose));
  const firstNonGoalRun = scopeRuns.findIndex((r) => r.items.some((it) => it.kind === "nonGoal"));

  // SPEC-DEFINITIONS — the measure and what it includes are two different things to a reader, so they
  // are two sections. The root library is the artifact under review; the rest are dependencies.
  const rootLib = spec.libraries.find((l) => l.isRoot) ?? null;
  const includeLibs = spec.libraries.filter((l) => !l.isRoot);

  // SPEC-REF-LENS — everything an inline reference resolves against, built by the SHARED hook
  // (`specLens.ts`) rather than here, so a define named in a sentence and a define named in the CQL are
  // one object with one resolution. A second copy of these resolvers is how two surfaces come to
  // disagree about what a reference means, with both still rendering a plausible link.
  const lens = useSpecLens({
    definitionId: definition.id, spec, doc, metrics, live, funnel, profileScope, retrieves,
    namedTerminology, readCounts: readCounts ?? null, parameters, selected, onSelect, onNavigate,
  });
  const { byName, defineEntry, resolveRetrieve, terminology, inspector: inspectorCtx,
    reads: readLens } = lens;


  // SPEC-CQL-LINKS — a quoted name in the CQL is a reference to something the document renders, so
  // it is followable. Defines get the lens; a value set gets a jump to the Appendix row that states
  // its OID. A name that resolves to neither stays plain syntax rather than becoming a dead link.
  // Everything else the Appendix states: value sets, direct reference codes, parameters. Each is a
  // real declaration the reader can look up, so each is followable to the row that states its OID,
  // its code or its type.
  const appendixRefs = useMemo(() => {
    const out = new Map<string, string>();
    for (const v of doc.appendix.valuesets) out.set(v.name, "mw-app-vs");
    for (const c of doc.appendix.codes) out.set(c.name, "mw-app-codes");
    for (const p of doc.appendix.parameters) out.set(p.name, "mw-app-params");
    return out;
  }, [doc.appendix]);

  // SPEC-DERIVED-APPENDIX — Terminology is the REGISTRY: every code and value set the visible logic
  // names, with its OID stated once. Nothing is subtracted for also appearing under Data requirements
  // — the two answer different questions ("what terminology does this measure bind?" versus "what
  // does this read filter by?") and a value set legitimately appears in both. Hiding the filters here
  // made the registry incomplete, which is worse than the repetition it avoided.
  //
  // What IS subtracted is anything only unreachable logic mentions: elimination governs terminology
  // exactly as it governs defines and reads, so a value set no live rule names is not listed.
  // SPEC-DATA-REQUIREMENTS — grouped by RESOURCE, because that is the level a reader navigates at:
  // "what does this take from Condition" is the question, and forty ungrouped rows answer it only by
  // being read end to end. Grouping also gives the section real headings, which is what lets the nav
  // point INTO it rather than only at it.
  const retrievesByType = useMemo(() => {
    const out = new Map<string, SpecRetrieve[]>();
    for (const r of retrieves) out.set(r.type, [...(out.get(r.type) ?? []), r]);
    return [...out.entries()];
  }, [retrieves]);

  const cqlLink = useCallback<CqlLinker>((name, raw) => {
    const entry = byName.get(name);
    if (entry) {
      return (
        <DefineLink entry={entry} ctx={inspectorCtx} selected={isDefineSelected(selected, name)}
          onSelect={onSelect} className="cql-link">
          {raw}
        </DefineLink>
      );
    }
    const retrieve = resolveRetrieve(name);
    if (retrieve) {
      return <RetrieveLink token={raw} retrieve={retrieve} ctx={inspectorCtx}
        selected={isRetrieveSelected(selected, retrieve.key)} onSelect={onSelect} />;
    }
    const anchor = appendixRefs.get(name);
    if (anchor) {
      return (
        <button className="cql-link vs" title="Declared in the Appendix"
          onClick={(e) => {
            e.stopPropagation();
            document.getElementById(anchor)?.scrollIntoView({ behavior: "smooth", block: "start" });
          }}>
          {raw}
        </button>
      );
    }
    return null;
  }, [byName, appendixRefs, inspectorCtx, onSelect, selected, resolveRetrieve]);

  return (
    <article className="mw-spec">
      <div className="mw-spec-eyebrow">
        {isMeasure ? "eCQM measure specification" : "CQL library specification"}
        {!live && <span className="mw-spec-static"> · static</span>}
      </div>
      <h1 className="mw-spec-title">{definition.title ?? definition.name}</h1>
      {/* SPEC-DOCUMENT-HEADER — what a clinician needs before reading: the scoring type in words, the data
          model and version, the library version and the measurement period. Each comes from the document or
          the run. Nothing is stated that the document does not declare.

          SPEC-SCORING-METHODOLOGY — the scoring type is DECLARED, never assumed. It comes from `overlay.scoring`
          (`Measure.scoring`, falling back to `Identity/@scoring`), and the header prints NOTHING where neither
          declares one. A fixed "Proportion measure" would be a false statement in a clinical document.

          IMPROVEMENT DIRECTION IS OMITTED. The overlay and the model carry no `improvementNotation`, so the
          header has no value to print and prints none rather than guess one from the scoring. */}
      <div className="mw-spec-meta">
        {[
          isMeasure && scoringTypeLabel(overlay?.scoring),
          definition.src,
          header.fhir && `FHIR ${header.fhir}`,
          isMeasure && measurementPeriodText(parameters),
        ].filter(Boolean).join("  ·  ")}
      </div>
      {/* SPEC-DOCUMENT-HEADER — the key figures, when a run is available. Each is read from the set the page
          reads; a figure the run did not compute is the absence mark, never a zero (`SPEC-METRIC`). Sample
          figures are not shown here: they carry their own mark below the Summary, and they are not a run. */}
      {isMeasure && live && metrics?.provenance === "run" && (
        <KeyFigures metrics={metrics} funnel={funnel} />
      )}

      {/* APP-NARRATIVE-PROVENANCE — NO MASTHEAD LEGEND. The per-run signature carries the whole claim;
          the toolbar's Explain control carries the toggle. */}

      {/* ── Summary — what the measure IS and what it PRODUCED, the two things a reader wants first.
             (SPEC-NARRATIVE-TAGS, explorer/docs/narrative-tags.md for the root-tag alignment.)

             THE EYEBROW IS "SUMMARY" AND THE CARD IS "OVERVIEW". The word `overview` names this prose
             everywhere it is modelled — `doc.overview`, `OverviewHeading`, `#mw-sec-overview` — and it means
             what it says: description, intent, rationale, guidance. The CARD keeps `Overview`; the section
             above it — which also holds the result — takes the broader name. `Summary` covers both:
             a summary figure and a summary description.

             THE RESULT LIVES IN THIS SECTION, not on the ground above it. It is the figure every reader of
             an eCQM specification comes for, and on the ground it would be a card belonging to no section,
             which is also the one thing the reader could not fold away. One period, one rate: the TREND is
             Analyze's, and it is gated on accumulated run history this document does not have. ── */}
      <SpecSection id="overview" title="Summary" cards collapsed={collapsed.has("overview")} onToggle={toggle}>
      {/* NO CARD WRAPPER AND NO TITLE. `.mw-spec-result` is a card with same fill, border, radius and
          shadow, so `SpecCard` around it would draw a card inside a card. The figure and its label say
          what it is; a header is chrome introducing something already visible. It is the one card that
          folds only with its section. */}
      {isMeasure && <ReportedResult funnel={funnel} metrics={metrics} />}
      <SpecCard title="Overview">
        <OverviewHeading id="mw-ovr-desc" title="Description" />
        {overview?.description
          ? <OverviewProse prose={overview.description} metrics={metrics} reads={readLens} />
          : <p>{definition.desc || "No description is recorded for this definition."}</p>}

        {/* SPEC-OVERVIEW-HEADINGS — one heading per question, all at the same level.
            Clinical rationale and clinical recommendation are separately authored fields answering
            different questions (why the measure exists vs which guideline it implements), and nesting
            them under "Intent" made two substantial pieces of the steward's own prose read as footnotes to a
            sentence we wrote. */}
        {overview?.intent?.statement && (
          <>
            <OverviewHeading id="mw-ovr-intent" title="Intent" />
            <OverviewProse prose={overview.intent.statement} metrics={metrics} reads={readLens} />
          </>
        )}
        {overview?.intent?.clinicalRationale && (
          <>
            <OverviewHeading id="mw-ovr-rationale" title="Clinical Rationale" />
            <OverviewProse prose={overview.intent.clinicalRationale} metrics={metrics} reads={readLens} />
          </>
        )}
        {overview?.intent?.recommendation && (
          <>
            <OverviewHeading id="mw-ovr-recommendation" title="Clinical Recommendation" />
            <OverviewProse prose={overview.intent.recommendation} metrics={metrics} reads={readLens} />
          </>
        )}

        {/* @scope + @nonGoal — the boundary. An absent non-goal list means nobody wrote one down,
            which is not the same claim as "there are none", so the lane is omitted rather than empty. */}
        {scopeRuns.length > 0 && (
          <>
            <OverviewHeading id="mw-ovr-scope" title="Scope & Non-Goals" />
            {/* ONE SECTION, ONE RUN. `@scope` and the `@nonGoal`s are adjacent prose under one heading,
                so they group like any other adjacent prose — two chips here said one thing twice, which
                is the failure the run exists to fix, and the bullets under a chip of their own read as a
                second kind of claim when they are the other half of the same one.

                Each field keeps its OWN provenance and the run still breaks on it: a steward who states
                a boundary in the measure resource and one we inferred from the logic are different
                claims, so an authored `@nonGoal` leaves the run and the chip stops covering it. */}
            {scopeRuns.map((run, i) => (
              <NarratedRun key={i} run={run}>
                {run.items.filter((it) => it.kind === "scope").map((it, j) => (
                  <OverviewBody key={j} prose={it.prose} metrics={metrics} reads={readLens} />
                ))}
                {/* The label goes on the first bullet group in the SECTION, not the first in each run —
                    it names the list, and a run that happens to start midway has not started a new one. */}
                {run.items.some((it) => it.kind === "nonGoal") && (
                  <div className="mw-narr-block">
                    {i === firstNonGoalRun && <span className="mw-narr-label">Not what this measure does</span>}
                    <ul className="mw-nongoals">
                      {/* SPEC-PARAMETER-REF — a non-goal is a sentence like any other, so it renders
                          through the one inline renderer. Printing `prose.text` would drop both
                          its markdown and any reference it names. */}
                      {run.items.filter((it) => it.kind === "nonGoal").map((it, j) => (
                        <li key={j}>
                          <Segments segments={it.prose.segments ?? [{ kind: "text", text: it.prose.text }]}
                            metrics={metrics} reads={readLens} cite={noCite} />
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
              </NarratedRun>
            ))}
          </>
        )}

        {/* @guidance at ROOT level — the author's own instructions for applying the logic
            (`Measure.usage`). Typically the most useful authored field there is: an example reading
            measure's would state which readings may be counted at all. Kept apart from "How to read this
            document" below, which is the product's voice about the document, not the measure. */}
        {overview?.guidance && (
          <>
            <OverviewHeading id="mw-ovr-guidance" title="Guidance" />
            <OverviewProse prose={overview.guidance} metrics={metrics} reads={readLens} />
          </>
        )}

        {/* NO PRECEDENCE PARAGRAPH. The instances author "The CQL is authoritative for what the measure
            computes. This Specification is a derived overlay…" — a true, load-bearing statement about
            THIS DOCUMENT rather than the measure. The Overview is where a clinician reads what the measure
            is. A reader who came for the numerator does not need a paragraph about which artifact wins a
            disagreement; reviewers and implementers meet the rule where enforced. The FIELD persists:
            `overlay.precedence` still arrives and survives `withoutNarrated` (`specDocument.ts`). Only
            the reading column stops printing it. */}
      </SpecCard>
      </SpecSection>

      {/* ── Libraries — EVERY library the artifact is made of, its own first (SPEC-DEFINITIONS).
             One section, mirroring the nav (APP-SPEC-MODEL): a row exists exactly when a section does,
             and two surfaces disagreeing about the document's SHAPE is the same defect as two disagreeing
             about a number. Provenance is a fact ABOUT a library, not a reason to give it a different shape.

             What the root keeps is FIRST PLACE: it is the artifact the reader opened. ── */}
      {/* APP-STYLE-GUIDE — `bare`, because EACH LIBRARY IS A CARD. Libraries is the one section whose
          children are cards, so it carries none of its own: a run of cards with a label on the ground
          above them. A card edge ranks the library label louder than a label inside a card could; the
          GROUP still reads as a group and the nav still has one target. */}
      <SpecSection id="libraries" title="Libraries" cards collapsed={collapsed.has("libraries")} onToggle={toggle}>
        {/* NO SECTION BLURB (`SPEC-NO-UI-PROSE`). A `.mw-desc` paragraph here would explain what
            the section holds, written in the document's own voice. The heading names it; what is
            under it says the rest. */}

        {/* The ROOT, as a library group like any other. It has a heading, although its name is the
            document's title two lines up: leaving the heading off would cost the reader the alignment
            that one group per library gives.

            Its POPULATIONS lead, as `lead`, and are not subject to the density toggle: a population
            criterion is the document's spine and has no compact form. The toggle governs what it
            governs everywhere else — the library's ordinary defines — so the control means one thing
            on every group rather than being absent on one.

            NO library overview, deliberately: `Overview` at the top of the page IS the root's, so
            rendering `libraryOverviews[root]` here would describe the artifact a second time. Opens
            VERBOSE because the measure's own logic is what is under review. */}
        {rootLib && (
          <LibraryDefines lib={rootLib} doc={doc} live={live} metrics={metrics} reads={readLens}
            overview={null} defaultVerbose
            count={doc.populations.length + rootLib.entries.length}
            leadHolds={doc.populations.some((p) => isDefineSelected(selected, p.name))}
            lead={doc.populations.map((scope) => (
              <ScopeBlock key={scope.name} scope={scope} live={live} metrics={metrics} reads={readLens}
                selected={selected} onSelect={onSelect} onRunCell={onRunCell}
                results={results}
                link={cqlLink} />
            ))}
            selected={selected} onSelect={onSelect} link={cqlLink} />
        )}

        {includeLibs.map((lib) => (
          <LibraryDefines key={lib.name} lib={lib} doc={doc} live={live} metrics={metrics} reads={readLens}
            overview={overlay?.libraryOverviews?.[lib.name] ?? null}
            defaultVerbose={false}
            selected={selected} onSelect={onSelect}
            link={cqlLink} />
        ))}

      </SpecSection>

      {/* ── Data requirements — what the logic READS (SPEC-DATA-REQUIREMENTS).
             ONE section, not three. A value set that filters a read is stated INSIDE that read rather
             than in a table of its own, because "what does this measure take from Condition, and what
             counts as a hit" is one question and answering it in two places made the reader join them.
             What is left over — terminology the logic compares against but never reads with — keeps a
             section below, because folding it in here would delete it (see `comparedAgainst`). ── */}
      {(retrieves.length > 0 || doc.appendix.parameters.length > 0 || dataRequirementsError) && (
        <SpecSection id="datareq" title="Data requirements" cards collapsed={collapsed.has("datareq")} onToggle={toggle}>
        {/* NO SECTION BLURB (`SPEC-NO-UI-PROSE`). A `.mw-desc` paragraph here would explain what
            the section holds. It would be written in a component, in the reading column, in the
            document's own voice — indistinguishable from the measure's authored prose to the reader
            it is for. The heading names the section; what is under it says the rest. */}
          {/* SPEC-DATA-REQUIREMENTS / APP-STYLE-GUIDE — THE READS GET A HEADING OF THEIR OWN.
              The section states its two halves at `h2` — the reads, and the parameters — and a
              resource is an `h3` INSIDE the first. The resource headings KEEP THEIR IDS: the nav points
              at `mw-dr-<type>` (APP-SPEC-MODEL — the nav points INTO the section, not merely at it).

              The value set that filters a read is stated in that read's own row, not in a table of its own.
              The heading names both halves of what a reader will find under it. */}
          {dataRequirementsError && (
            <p className="mw-dreq-unavailable" role="status">Data requirements unavailable: {dataRequirementsError}</p>
          )}
          {retrieves.length > 0 && (
            <SpecCard title="Retrieves" id="mw-dr-reads">
              {/* APP-STYLE-GUIDE — "Retrieves" is a CARD: one of the two kinds of requirement this section
                  states, alongside Parameters. A value set which filters a read is stated in that read's row,
                  and the rows show it (`code in …`). */}
              {retrievesByType.map(([type, rows]) => (
                <div key={type}>
                  {/* A HEADING, and it names the thing it looks like. A mark was considered, on the reasoning
                      that a resource type says where the rows came from — true, and it lost the argument to a
                      simpler one: a reader is scanning for `Condition` the way they scan for a define, so it
                      should read like one. The card title is not an `h2`, so this `h3` does not repeat it, and
                      the eyebrow above marks the subdivision. */}
                  <h3 id={dataReqTypeId(type)}>{type}<span className="mw-dreq-n">{rows.length}</span></h3>
                  <div className="mw-dreq" role="list">
                    {rows.map((r) => (
                      <RetrieveRow key={r.key} retrieve={r} reads={readLens}
                        selected={isRetrieveSelected(selected, r.key)} onSelect={onSelect} />
                    ))}
                  </div>
                </div>
              ))}
            </SpecCard>
          )}

          {/* SPEC-DATA-REQUIREMENTS — PARAMETERS ARE A DATA REQUIREMENT, not a bare heading at the foot of Libraries.
              WHY THEY ARE HERE. A parameter is a value the logic cannot run WITHOUT — a required binding
              supplied at execution, exactly like a read is a required binding supplied by the data. Under
              Libraries they answered a question that section does not ask ("what is this measure made
              of"), and they got there by a weaker argument: that they sit near the definitions they
              parameterise.
              WHAT IT FIXES BEYOND PLACEMENT. A heading with no section would be the one heading in the
              document that could not collapse and the one whose indent answers to nothing — a reader
              could fold every part of the specification except this table. A subsection of `datareq` is a
              home: it collapses with its section, it aligns with its siblings, and it is reachable by the
              same route. The table's own `Library` column still shows that these span more than one
              library.

              THE EYEBROW, NOT AN `h2`. Parameters is one of the card's two SUBDIVISIONS — requirements
              supplied at execution, against requirements supplied by data. The eyebrow marks that
              distinction. It keeps `mw-app-params`, which is a live nav target (`DefineNav`). */}
          {doc.appendix.parameters.length > 0 && (
            <SpecCard title="Parameters" id="mw-app-params">
              <table className="mw-narr-table">
                <thead><tr><th>Name</th><th>Type</th><th>Library</th></tr></thead>
                <tbody>
                  {doc.appendix.parameters.map((prm) => (
                    <tr key={`${prm.library}::${prm.name}`}>
                      <td>{prm.name}</td><td className="mono">{prm.type}</td><td>{prm.library}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </SpecCard>
          )}
        </SpecSection>
      )}

      {/* ── Terminology — DERIVED from the ELM declarations (SPEC-DERIVED-APPENDIX). Hand-written
             rows are how an OID goes stale with nothing to catch it; these are read from the same
             compiled libraries the document above is built from, so they cannot drift from it. The
             Library column is not decoration: two libraries may bind one value-set name to different
             OIDs, and a table that collapsed them would hide the disagreement.

             WHAT STAYS HERE. Terminology that FILTERS a read lives in that read's own
             row under Data requirements. What remains here is terminology the logic COMPARES AGAINST:
             `"Example Reading A"` decides what a returned component means, and filters nothing. A published
             closure can declare many direct reference codes of which only a few filter a retrieve, so
             this section is where the rest would otherwise have been deleted. ── */}
      {(terminology.valuesets.length > 0 || terminology.codes.length > 0) && (
        <SpecSection id="terminology" title="Terminology" cards collapsed={collapsed.has("terminology")} onToggle={toggle}>
        {/* NO SECTION BLURB (`SPEC-NO-UI-PROSE`). A `.mw-desc` paragraph here would explain what
            the section holds, written in the document's own voice. The heading names it; what is
            under it says the rest. */}
          {terminology.codes.length > 0 && (
            <SpecCard title="Codes and concepts" id="mw-app-codes">
              <table className="mw-narr-table">
                <thead><tr><th>Name</th><th>System</th><th>Code</th><th>Library</th></tr></thead>
                <tbody>
                  {/* SPEC-TERMINOLOGY-REF — every ROW is an anchor, so a phrase bound to a code lands on
                      the code rather than at the top of the table (`SPEC-REF-LENS`). */}
                  {terminology.codes.map((c) => (
                    <tr key={`${c.library}::${c.name}`} id={termAnchor(c.library, c.name)}>
                      <td>{c.display ?? c.name}</td><td>{c.system}</td>
                      <td className="mono">{c.code}</td><td>{c.library}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </SpecCard>
          )}
          {terminology.valuesets.length > 0 && (
            <SpecCard title="Value sets" id="mw-app-vs">
              <table className="mw-narr-table">
                <thead><tr><th>Name</th><th>OID</th><th>Library</th></tr></thead>
                <tbody>
                  {terminology.valuesets.map((vs) => (
                    <tr key={`${vs.library}::${vs.name}`} id={termAnchor(vs.library, vs.name)}>
                      <td>{vs.name}</td><td className="mono">{vs.oid}</td><td>{vs.library}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </SpecCard>
          )}
        </SpecSection>
      )}

      {/* ── References & terms — the steward's citations and licence, verbatim (SPEC-LICENSE).
             Displayed, never summarised: for a steward's content the copyright notice states the terms
             under which the measure may be reproduced at all, so a document that carries the measure
             and drops the notice is not redistributable. ── */}
      {(overlay?.copyright || overlay?.disclaimer || overlay?.citations?.length) && (
        <SpecSection id="terms" title="Notices &amp; references" collapsed={collapsed.has("terms")} onToggle={toggle}>
          {/* The steward's citations sit with the steward's licence, not in a technical appendix:
              `relatedArtifact` is their evidence for the measure, the same kind of thing as their
              copyright notice, and neither is derived from the logic. */}
          {overlay?.citations && overlay.citations.length > 0 && (
            <>
              <h2 id="mw-app-refs">References</h2>
              <ul className="mw-refs">
                {overlay.citations.map((c, i) => (
                  <li key={i}>
                    <MarkdownInline text={c.citation ?? c.label ?? c.url ?? ""} />
                    {c.url && <> <a href={c.url} target="_blank" rel="noreferrer noopener">{c.label ?? "link"}</a></>}
                  </li>
                ))}
              </ul>
            </>
          )}
          {overlay?.copyright && (
            <>
              <h2 id="mw-app-copyright">Copyright</h2>
              <Markdown text={overlay.copyright.text} className="mw-spec-terms" />
            </>
          )}
          {overlay?.disclaimer && (
            <>
              <h2 id="mw-app-disclaimer">Disclaimer</h2>
              <Markdown text={overlay.disclaimer.text} className="mw-spec-terms" />
            </>
          )}
        </SpecSection>
      )}

      {/* ── How to read this document — LAST, after every definition, read and notice (SPEC-HOW-TO-READ-LAST).
             A reader comes to the Specification for the measure, so the document's own instructions sit at the
             end where a reader who wants them can find them, and not between the Overview and the definitions.
             The scoring rules sit here too (SPEC-SCORING-METHODOLOGY): they explain how to read the figures the
             rest of the page reports.

             NO HARDCODED FALLBACK (`SPEC-NO-UI-PROSE`). The product's copy about the page does not render when
             `@howToRead` is absent: copy about the page is narration of a measure as far as the reader can tell,
             and fallback copy goes stale exactly where it claims authority. The field has a real home,
             `@howToRead` at root level and `Overview/HowToRead` in the XSD (`explorer/docs/narrative-tags.md`).
             The section renders when the field does, or when the scoring block below has something to state;
             with neither, it is absent rather than empty. */}
      {(overview?.howToRead || scoringMethodology(overlay?.scoring ?? null, populations.map((p) => p.name))) && (
        <SpecSection id="howto" title="How to read this document" collapsed={collapsed.has("howto")} onToggle={toggle}>
          {overview?.howToRead && (
            <OverviewProse prose={overview.howToRead} metrics={metrics} reads={readLens} />
          )}
          {/* SPEC-SCORING-METHODOLOGY — the scoring rules, DERIVED from the populations the logic declares and
              identical for every measure of this shape. It is NOT narration, and `clinical-explain/SKILL.md` forbids
              writing it as prose: a measure that explains its own rate formula spends a clinical paragraph on
              arithmetic and invites getting the exception rule subtly wrong. Renders under Explain-off too:
              methodology is published, not interpreted. */}
          <ScoringBlock scoring={overlay?.scoring ?? null} populations={populations.map((p) => p.name)} />
        </SpecSection>
      )}
    </article>
  );
}

/** The two-density control, DISABLED. Every library renders Verbose.
 *
 *  Compact hid authored prose: a Compact row shows narration as a one-liner, and the default
 *  measured narration coverage (ours) rather than authored coverage (theirs). A library with the
 *  most author prose would open Compact precisely because nobody had narrated it, so readers looking
 *  for authored text would not find it.
 *
 *  Rather than swap one heuristic for another, the control is off — libraries read at one density
 *  and readers collapse what they are not reading (`APP-SPEC-COLLAPSE`, which reaches every group
 *  and section). Collapsing is the reader's own act on a section they can see; a density
 *  default is a guess made for them about one they cannot.
 *
 *  THE CODE STAYS BEHIND `DENSITY_CONTROL`. It is one flag flip to restore if needed. The compact
 *  row is still the right shape for large declaration groups. Nothing branches at runtime. */
const DENSITY_CONTROL = false;

/** SPEC-DEFINITIONS — one library group: its declarations, each as a full section.
 *
 *  Every define gets prose, its own CQL and its figure. A define is a clinical concept in its own right
 *  (a CDS tool can consume `Qualifying Reading` on its own) and a function carries its
 *  author's `@description` just as often, so neither is ranked as unimportant here.
 *
 *  COLLAPSIBLE, and that is what pays for the length (`APP-SPEC-COLLAPSE`). A group of 251 overloads
 *  of `ToString` is one line when the reader shuts it, and every declaration in full when they open it —
 *  which is the same choice a density control makes, made by the person reading rather than for them.
 *  Open by default, everywhere: a library that opens shut hides its contents. */
function LibraryDefines({ lib, overview, defaultVerbose, lead, count, leadHolds, selected, onSelect, doc, live, metrics, reads, link }: {
  lib: SpecLibrary;
  overview: NarratedText | null;
  /** The density this library WOULD open at. Inert while `DENSITY_CONTROL` is
   *  off; kept wired so restoring the control is a flag flip rather than re-deriving its default. */
  defaultVerbose: boolean;
  /** Blocks rendered ABOVE this library's own declarations, outside the density control's reach.
   *
   *  The root's POPULATION CRITERIA, and nothing else so far. They belong to this library and lead it —
   *  a measure is read populations-first — but they are not subject to Compact: a population criterion
   *  is the document's spine and has no one-row form. Passing them in rather than special-casing the
   *  root inside this component keeps the control meaning ONE thing on every group.
   *
   *  They ARE inside the group's collapse, deliberately — collapsing a library group means "not reading
   *  this library", and the populations are that library's declarations. */
  lead?: ReactNode;
  /** What the group's heading COUNTS — everything it lists, `lead` included. Defaults to the library's
   *  own declarations, which is the whole list wherever there is no lead. Explicit for the root because
   *  its populations are listed here but held in `doc.populations`, and a heading that counted only
   *  `lib.entries` would say 2 over a group showing 5 — the nav counts them (APP-SPEC-MODEL). */
  count?: number;
  /** Whether `lead` holds the selection. The reveal below opens a collapsed
   *  group when the selection lands inside it, and this group can only see its own `lib.entries`;
   *  the root's populations arrive rendered, so the caller states whether one of them is selected. */
  leadHolds?: boolean;
  selected: Selection | null; onSelect: (sel: Selection) => void;
  doc: SpecDocument; live: boolean; metrics: MetricSet | null;
  /** SPEC-READ-REF — passed through to each define's prose. */
  reads?: ReadLens;
  link: CqlLinker;
}) {
  const [verbose, setVerbose] = useState(DENSITY_CONTROL ? defaultVerbose : true);
  const [shut, setCollapsed] = useState(false);
  // SPEC-EXPORT-PDF — a printed page opens every group.
  const printing = usePrinting();
  const collapsed = shut && !printing;
  // Open a collapsed group when a selection lands inside it. Without this a nav
  // click targets a section this collapse has unmounted, and the scroll finds nothing. Keyed on the
  // selection OBJECT and committed as a LAYOUT effect, for the reasons the card-level reveal states:
  // a boolean edge misses the selection moving between two defines of this same group, and a passive
  // commit races the workspace's scroll.
  useLayoutEffect(() => {
    if (leadHolds || lib.entries.some((e) => isDefineSelected(selected, e.name))) setCollapsed(false);
  }, [selected, leadHolds, lib]);
  // The split is by DENSITY, not by kind. Functions are not kept as rows in Verbose: that would leave
  // the control doing nothing at all in FHIRHelpers and the other helper libraries, the ones that are
  // entirely functions and the exact ones a reader reaches for it in. A toggle that silently no-ops on a third of the page is worse than no toggle.
  const sections = verbose ? lib.entries : [];
  const rows = verbose ? [] : lib.entries;
  return (
    <div className={"mw-defs-lib" + (collapsed ? " collapsed" : "")}>
      {/* THE CARD (`APP-STYLE-GUIDE`). A library is a SECTION of the specification — its own name,
          count, collapse, and nav target — rendered as a subdivision it does not belong to. As a card
          it gets the mechanism this design ranks sections by; the boundary becomes a card edge, not
          a label. THE CARD ALWAYS RENDERS; only its body collapses. The header carries NAME and
          anchor, both surviving a collapse. */}
      <div className="mw-defs-lib-card">
        {/* THE CARD HEADER, whose title is the library's name. `mw-defs-lib-title` is NOT A HEADING.
            A card title is not a rung in the document's outline ladder. THE ANCHOR rides the title
            span; the nav scrolls to `lib.domId`, and the header renders open or shut, so a collapsed
            library is still a scroll target. */}
        <div className="mw-defs-lib-head">
          <button className="mw-defs-lib-toggle" aria-expanded={!collapsed}
            onClick={() => setCollapsed((v) => !v)}>
            {/* The SAME caret the section's ground eyebrow draws, hung in the same gutter — the header is
                what knows where the content edge is, so the caret is placed against it (see the
                `position: static` note on `.mw-defs-lib-toggle`). */}
            <ChevronDown size={13} className={"mw-collapse-chevron" + (collapsed ? " collapsed" : "")}
              aria-hidden="true" />
            <span className="mw-defs-lib-title" id={lib.domId}>{lib.name}</span>
          </button>
          <span className="n">{count ?? lib.entries.length}</span>
          {/* Density control disabled (see `DENSITY_CONTROL`). Kept in place, unrendered. */}
          {DENSITY_CONTROL && (
            <div className="mw-lib-actions" role="group" aria-label={`${lib.name} detail level`}>
              <button className="mw-seg-btn" aria-pressed={!verbose} onClick={() => setVerbose(false)}
                title="Compact — one row per declaration, detail on demand">Compact</button>
              <button className="mw-seg-btn" aria-pressed={verbose} onClick={() => setVerbose(true)}
                title="Verbose — a full section per define, with its prose and CQL">Verbose</button>
            </div>
          )}
        </div>
        {!collapsed && (
          <>
          {overview && (
            <NarratedRun run={toProse(overview)}>
              {/* SPEC-PARAMETER-REF — through the segments, for the same reason the Overview's fields are:
                  a library overview that names a read or the period had the reference flattened away. */}
              <p className="mw-desc">
                <Segments segments={overview.segments ?? [{ kind: "text", text: overview.text }]}
                  metrics={metrics} reads={reads} cite={noCite} />
              </p>
            </NarratedRun>
          )}
          {!lib.resolved && <p className="mw-desc">Source for <b>{lib.name}</b> is not in the registry yet.</p>}
          {lead}
          {sections.map((e) => (
            <DefineSection key={e.key} entry={e} view={doc.byDefine[e.key]} live={live} metrics={metrics} reads={reads}
              selected={isDefineSelected(selected, e.name)} onSelect={onSelect}
              link={link} />
          ))}
          {rows.length > 0 && (
            <div className="mw-defs-rows" role="list">
              {rows.map((e) => (
                <DefinitionRow key={e.key} entry={e} link={link}
                  summary={doc.byDefine[e.key]?.narration?.text?.text ?? null}
                  selected={isDefineSelected(selected, e.name)} onSelect={onSelect} />
              ))}
            </div>
          )}
          </>
        )}
      </div>
    </div>
  );
}

/** SPEC-DEFINE-SECTIONS — one define, rendered the way a population criterion is.
 *
 *  Every define is potentially a clinical concept and nothing here decides otherwise: an
 *  "intermediate" calculation is a judgement we are not in a position to make, and the corpus does
 *  not support the guess anyway — an example reading measure can express its entire selection chain as
 *  defines, not functions. So each gets the same treatment: what it is, what it returns, the CQL it
 *  is, and what it depends on. */
function DefineSection({ entry, view, live, metrics, reads, selected, onSelect, link }: {
  entry: SpecEntry; view: SpecDefineView | undefined;
  live: boolean; metrics: MetricSet | null;
  /** SPEC-READ-REF — what a read named in this define's prose resolves against. */
  reads?: ReadLens;
  selected: boolean; onSelect: (sel: Selection) => void;
  link: CqlLinker;
}) {
  const cites = useCitations();
  // APP-SPEC-COLLAPSE — every define section is collapsible. A library group is full sections all the
  // way down, so the reader needs a per-section shut as well as a per-group one. The HEADING STAYS
  // VISIBLE when collapsed — the name, the kind chip and the figure — so a shut section degrades to the
  // catalogue line rather than to nothing.
  const [shut, setCollapsed] = useState(false);
  // SPEC-EXPORT-PDF — a printed page opens every define.
  const printing = usePrinting();
  const collapsed = shut && !printing;
  // A section shut by the reader opens again when the selection lands on it: a
  // nav click promises the criterion's content, and a heading-only row does not keep it. A boolean
  // edge suffices HERE, unlike at the card and group levels: this section is ONE name, so "is it me"
  // flips false when the selection leaves and true when it returns. Shutting it is untouched until
  // then, because the chevron changes no selection. A LAYOUT effect, so the body is in the page
  // before the workspace's scroll measures it (see the card-level reveal).
  useLayoutEffect(() => {
    if (selected) setCollapsed(false);
  }, [selected]);
  // A FUNCTION IS NOT A DEFINE. The kind chip is derived from the model, as the nav's is, because two
  // surfaces disagreeing about what a thing IS is precisely what APP-SPEC-MODEL exists to prevent.
  const kind = entry.kind === "function" ? "fn" : "def";
  // SPEC-METRIC — a function has no figure and never will. It is evaluated per call site with
  // arguments, not once per subject, so there is no population it counts; "not computed" implied a
  // number was pending and would arrive after a run, and it never can.
  const countable = entry.kind !== "function";
  // The declared parameter list, stated the way the Compact row states it. `CqlPane` renders the BODY
  // ONLY — `params` is a separate field and `stripHeader` drops the `define …:` line the body was
  // sliced out of — so a function's signature showed at one density and vanished at the other, and
  // `ToString` read in Verbose as if it took nothing. Density decides how much of a declaration shows,
  // never what the declaration IS.
  const signature = entry.variants[0]?.params || null;
  // Copy the WHOLE entry — every declaration of the name, so an overload group copies as the group.
  const copy = () => {
    void navigator.clipboard?.writeText(
      entry.variants.map((v) => `define "${entry.name}"${v.params ? `(${v.params})` : ""}:\n  ${v.body}`.trim()).join("\n\n"),
    );
  };
  // APP-LOGIC-VIEW — a define section is selectable IN PLACE, the same gesture a population cell
  // takes. Selection is the thread that ties the nav, the page and the run figures together, and a
  // section that the nav can select but the page cannot is a one-way binding the reader has no way
  // to see. Inner controls (citations, CQL links, the reference lens) stop propagation, so clicking
  // one follows it rather than selecting the section around it.
  return (
    <section className={"mw-define" + (selected ? " selected" : "") + (entry.eliminated ? " eliminated" : "")
        + (collapsed ? " collapsed" : "")}
      id={entry.domId} data-crit-name={entry.name}
      onClick={() => onSelect({ kind: "define", name: entry.name })} aria-current={selected || undefined}>
      {/* APP-SPEC-CELLS — the same action bar a population carries. A define is a reusable clinical
          asset, so the actions apply: copy its CQL, focus it. Run is absent — a define is computed
          by running the measure. HIDDEN, pending a decision on the control. The bar surfaced on
          hover and stuck open on selection, making selected sections hard to read. Code and CSS stay
          in place; restoring is uncommenting, not rebuilding.
      <div className="mw-cell-actions" role="toolbar" aria-label={`${entry.name} actions`}
        onClick={(e) => e.stopPropagation()}>
        <button title="Copy CQL" onClick={copy}><Copy size={15} /></button>
        <button title="Focus" onClick={() => onSelect({ kind: "define", name: entry.name })}><Focus size={15} /></button>
        <button title="Ask Genie" disabled><Genie size={15} /></button>
      </div>
      */}
      <div className="mw-define-head">
        {/* APP-SPEC-COLLAPSE — the chevron leads the row, where the Compact catalogue row's does and
            where a top-level section's does, so one gesture means one thing everywhere in the document.
            It STOPS PROPAGATION: the section around it selects on click (`APP-LOGIC-VIEW`), and
            shutting a section is not a statement about which criterion the reader is reviewing. */}
        <button className="mw-define-toggle" aria-expanded={!collapsed}
          aria-label={`${collapsed ? "Expand" : "Collapse"} ${entry.name}`}
          onClick={(e) => { e.stopPropagation(); setCollapsed((v) => !v); }}>
          <ChevronDown size={12} className={"mw-collapse-chevron" + (collapsed ? " collapsed" : "")}
            aria-hidden="true" />
        </button>
        <span className={`mw-spec-kind ${kind}`}>{kind}</span>
        {/* SPEC-ELEMENT-GLOSS — THE HEADING IS THE DEFINE'S NAME, always. It is not the narrated
            `Title`, which would make the document rename the thing it describes: the nav row, the anchor, the
            selection key, the CQL and a reviewer's grep all say `Example Condition Diagnosis` while
            the heading said "identified example condition", so the label would change under a reader who clicked
            from one to the other. Measured across this instance the renames also lose information — "at
            goal" for `Has Reading A Below Threshold` drops the threshold the criterion is
            about — and one would change the clinical claim, since *primary* condition is initial rather
            than secondary and *identified* means documented-and-ongoing. Serif, not mono: this is a
            heading, and the name is the element's name rather than a quoted code fragment. */}
        <h3 className="mw-define-title">{entry.name}</h3>
        {signature && <span className="sig">({signature})</span>}
        {view && countable && <Metric metric={view.metric} metrics={metrics} library={entry.library} />}
        {entry.eliminated && (
          <span className="mw-define-unused" title="Not reachable from any population criterion">
            unused
          </span>
        )}
      </div>
      {/* SPEC-ELEMENT-GLOSS — the ONE LINE a reader needs that the name does not carry. It is the narration's
          `Title`, with a stricter contract: it may not paraphrase the name, so it is ABSENT for
          most elements and that is the correct output rather than a gap to fill. `encounterFor` earns one;
          `Has Reading A Below Threshold` does not. */}
      {!collapsed && view?.narration?.title && <div className="mw-define-gloss">{view.narration.title.text}</div>}
      {!collapsed && (
        <>
          <NarrationBody narration={view?.narration ?? null} lede="el" metrics={metrics} reads={reads} cite={cites.cite} />
          {/* APP-SPEC-MODEL — an overload group's declarations, the same table the Compact row opens.
              `CqlPane` renders `variants[0]` alone (its cited line spans are anchored to that one body), so
              without this the other declarations of the name — and the parameters and return types that are
              the only thing distinguishing them — had no surface at all in Verbose. */}
          {entry.variants.length > 1 && <VariantsTable entry={entry} />}
          <CqlPane entry={entry} link={link} cites={cites} hasProse={isNarrated(view?.narration ?? null)} />
        </>
      )}
    </section>
  );
}

/** One catalogue row: kind chip · name · signature · variant count, expanding in place to its CQL. */
function DefinitionRow({ entry, summary, selected, onSelect, link }: {
  entry: SpecEntry; summary: string | null; selected: boolean; onSelect: (sel: Selection) => void;
  /** SPEC-CQL-LINKS — the SAME linker the full sections use. A compact row rendering its CQL without
   *  one would make a name followable in one density and dead in the other — the density control
   *  silently changing what the document could DO, not just how much of it showed at once. */
  link: CqlLinker;
}) {
  const [opened, setOpen] = useState(false);
  // SPEC-EXPORT-PDF — a printed page opens every row.
  const printing = usePrinting();
  const open = opened || printing;
  const kind = entry.kind === "function" ? "fn" : "def";
  const signature = entry.variants[0]?.params || null;
  return (
    <div className={"mw-defrow" + (selected ? " selected" : "") + (entry.eliminated ? " eliminated" : "")}
      id={entry.domId} data-crit-name={entry.name} role="listitem">
      <button className="mw-defrow-head" aria-expanded={open}
        onClick={() => { setOpen((v) => !v); onSelect({ kind: "define", name: entry.name }); }}>
        <ChevronDown size={12} className={"mw-collapse-chevron" + (open ? "" : " collapsed")} aria-hidden="true" />
        <span className={`mw-spec-kind ${kind}`}>{kind}</span>
        <span className="nm">{entry.name}</span>
        {signature && <span className="sig">({signature})</span>}
        {summary && <span className="sum">{summary}</span>}
        {entry.variants.length > 1 && <span className="vars">×{entry.variants.length}</span>}
      </button>
      {open && (
        <div className="mw-defrow-body">
          {entry.variants.length > 1 && <VariantsTable entry={entry} />}
          <CqlCode className="mw-spec-logic" link={link} source={entry.variants
            .map((v) => `define "${entry.name}"${v.params ? `(${v.params})` : ""}:\n  ${v.body}`.trim())
            .join("\n\n")} />
        </div>
      )}
    </div>
  );
}

/** SPEC-DOCUMENT — one population criterion (or COMMON) with its Concepts and Rules.
 *
 *  The population keeps the notebook-cell chrome (APP-SPEC-CELLS) because it is a criterion you can
 *  run; Concepts and Rules below it are reading surfaces, so they stay light. A population that merely
 *  re-states another renders its own CQL and nothing more — the decomposition lives in the section of
 *  the population it reaches, and is never repeated here (SPEC-PLACEMENT). */
function ScopeBlock({ scope, live, metrics, reads, selected, onSelect, onRunCell, results, link }: {
  scope: SpecScope;
  live: boolean; metrics: MetricSet | null;
  /** SPEC-READ-REF — what a read named in this population's prose resolves against. */
  reads?: ReadLens;
  selected: Selection | null; onSelect: (sel: Selection) => void; onRunCell: (name: string) => void;
  results?: Record<string, Record<string, unknown>> | null;
  link: CqlLinker;
}) {
  const cites = useCitations();
  // SPEC-DEFINE-SECTIONS — a population states ITSELF: its prose, its own CQL, and the dependency
  // index that reaches everything below it. Every define has one full section of its own under its
  // library, and the index is the way in, which is why placement and COMMON have nothing to arbitrate:
  // nothing is duplicated across sections because nothing is rendered twice anywhere.
  //
  // NOTHING IS APPENDED UNDER THE CQL. No "Builds on" row is rendered: it is an artifact the rest
  // of the document has no other instance of, met exactly once, in one shape nothing else uses. The
  // `reaches` edge is still the ELM's and PLACEMENT still turns on it (`specDocument.ts`); it is not
  // restated as a row (`SPEC-NO-UI-PROSE`).
  if (!scope.population) return null;

  const e = scope.population;
  return (
    <SpecCell entry={e} kind="pop" selected={isDefineSelected(selected, e.name)} onSelect={onSelect}
      onRunCell={onRunCell}
      defineResults={live ? extractDefineResults(results, e.name) : null}>
      <h2>
        <span className="mw-spec-kind pop">pop</span>
        <span>{e.name}</span>
        {/* THE SAME `Metric` a define renders (`SPEC-ATTRITION`). A population had its own inline
            figure — a bar, a count and a percent of a base passed down as a bare number — which is how
            a population came to state its share against the initial population while a define below it
            stated one against its enclosing scope, in a different shape, from a different denominator.
            One component, one resolver, one base rule. */}
        {scope.metric && <Metric metric={scope.metric} metrics={metrics} library={e.library} />}
      </h2>
      <NarrationBody narration={scope.narration} lede="pop" metrics={metrics} reads={reads} cite={cites.cite} />
      {scope.population && <CqlPane entry={scope.population} link={link} cites={cites}
        hasProse={isNarrated(scope.narration)} />}
    </SpecCell>
  );
}

/** SPEC-NARRATIVE-TAGS — the narration triple, rendered the same way for a population, a Concept and
 *  a Rule because a reader asks the same three questions of each.
 *
 *  The two labelled lanes are deliberately unmissable. "Why this matters" and "How to read it" are
 *  what a clinician cannot recover from the define name, and burying them in an even paragraph run
 *  is how a document gets long and stays unreviewable.
 *
 *  APP-NARRATIVE-PROVENANCE — the fields are grouped into RUNS of one provenance and the run is
 *  what carries the mark (`NarratedRun`). Provenance is still read per field; only the disclosure is
 *  shared, and only across fields that genuinely share it. An `authored` field breaks the run and
 *  renders unmarked with its byline, so one EXPLAIN chip covers exactly the prose it is true of
 *  rather than being repeated three times per define. */
function NarrationBody({ narration, lede, metrics, reads, cite }: {
  narration: SpecNarration | null;
  /** `pop` gets the larger reading size; Concepts and Rules sit a step down. */
  lede: "pop" | "el";
  /** SPEC-METRIC-REF — the set a figure cited inside the prose resolves against. */
  metrics: MetricSet | null;
  /** SPEC-READ-REF — what a read named in the prose resolves against. */
  reads?: ReadLens;
  /** SPEC-NARRATIVE-DEVICES — renders a claim's citation into its CQL lines. */
  cite: (span?: string) => ReactNode;
}) {
  // Nothing narrated renders NOTHING. A sentence saying so is a line of chrome telling the reader
  // about an absence they can already see, on every un-narrated element in the document — and the
  // useful response to it is an action (tag it, Explain it), not prose.
  if (!isNarrated(narration)) return null;
  // Reporting order, which is also the order the tags are read in: WHAT, then WHY, then HOW.
  const present = NARRATION_FIELDS.filter((f) => narration[f] != null);
  return (
    <>
      {proseRuns(present, (f) => narration[f]!).map((run) => (
        <NarratedRun key={run.items[0]} run={run}>
          {run.items.map((field) => {
            const prose = narration[field]!;
            // WHAT it is: the lede, plus whatever devices the field carries. A field with devices but
            // no lead sentence is legitimate (a criterion whose answer IS the table), so the
            // paragraph is guarded and the devices are not.
            if (field === "text") {
              return (
                <Fragment key={field}>
                  {prose.text && (
                    <p className={lede === "pop" ? "mw-narr-lede" : "mw-concept-lede"}>
                      <ProseText prose={prose} metrics={metrics} reads={reads} cite={cite} />{cite(prose.sourceSpan)}
                    </p>
                  )}
                  <Devices blocks={prose.blocks} cite={cite} metrics={metrics} reads={reads} />
                </Fragment>
              );
            }
            const lane = NARRATION_LANES[field];
            return (
              <div key={field} className={`mw-narr-block ${lane.cls}`}>
                <span className="mw-narr-label">{lane.label}</span>
                <p><ProseText prose={prose} metrics={metrics} reads={reads} cite={cite} />{cite(prose.sourceSpan)}</p>
                <Devices blocks={prose.blocks} cite={cite} metrics={metrics} reads={reads} />
              </div>
            );
          })}
        </NarratedRun>
      ))}
    </>
  );
}

/** SPEC-SCORING-METHODOLOGY — how the measure is scored, derived and stated once.
 *
 *  NOT NARRATION, and that is the whole point. The formula is published methodology, identical across
 *  every measure of this shape, so a per-measure paragraph about it spends a clinical document's space on
 *  arithmetic and invites getting the exception rule wrong (`clinical-explain/SKILL.md` forbids it).
 *
 *  THE SCHEMATIC IS A DIAGRAM, NOT A CHART. Its proportions are fixed and it carries no figures at all —
 *  it explains how the populations nest and which of them the rate divides by, which is true before any
 *  run and unchanged by every run after. Putting this measure's own counts in it would make a methodology
 *  explainer look like a result, and `SPEC-ATTRITION` already reports the counts where they belong.
 *
 *  Renders nothing for a library, a cohort measure, or any shape `specScoring.ts` cannot state without
 *  `Measure.scoring` to confirm it — a wrong formula reads authoritative. */
function ScoringBlock({ scoring, populations }: { scoring: string | null; populations: string[] }) {
  const method = useMemo(() => scoringMethodology(scoring, populations), [scoring, populations]);
  if (!method) return null;
  const has = (name: string) => method.roles.some((r) => r.name === name);
  return (
    <section className="mw-scoring" aria-label="How this measure is scored">
      <span className="mw-scoring-eyebrow">How this measure is scored</span>
      <p className="mw-scoring-formula"><code>{method.formula}</code></p>

      {/* The nesting, as a schematic: each population sits inside the one it narrows. */}
      <div className="mw-scoring-fig" aria-hidden="true">
        {has("Initial Population") && (
          <div className="lvl outer"><span className="tag">Initial Population</span></div>
        )}
        <div className="lvl den">
          <span className="tag">Denominator</span>
          <div className="segs">
            <i className="met" style={{ width: "52%" }} />
            <i className="unmet" style={{ width: "33%" }} />
            {(has("Denominator Exclusions") || has("Denominator Exceptions")) && (
              <i className="out" style={{ width: "15%" }} />
            )}
          </div>
        </div>
        <div className="lvl legend">
          <span className="k met">Numerator — met</span>
          <span className="k unmet">in the base, not met</span>
          {(has("Denominator Exclusions") || has("Denominator Exceptions")) && (
            <span className="k out">removed from the base</span>
          )}
        </div>
      </div>

      <dl className="mw-scoring-roles">
        {method.roles.map((r) => (
          <Fragment key={r.name}>
            <dt className={"t-" + r.tone}>{r.name}</dt>
            <dd><b>{r.meaning}</b> — {r.effect}</dd>
          </Fragment>
        ))}
      </dl>
      {method.caveat && <p className="mw-scoring-caveat">{method.caveat}</p>}
    </section>
  );
}

/** SPEC-REF-LENS — the resolution bundle and the Appendix anchor live in `specLens.ts`, because a
 *  reference is not only the document's. Re-exported here so the call
 *  sites that import them from the document keep working. */
export { terminologyAnchor } from "./specLens.ts";
export type { ReadLens, TermLens } from "./specLens.ts";


/** SPEC-METRIC-REF / SPEC-READ-REF — prose with its references resolved at render.
 *
 *  ONE PATH. Prose that references nothing arrives with no `segments`, and it is normalised to a single
 *  text run here rather than rendered by a second branch — so every sentence in the document goes
 *  through the same renderer whether or not it happens to carry a reference.
 *
 *  AN UNRESOLVED FIGURE RENDERS AN ABSENCE MARK, never a zero and never the define's name. With no
 *  data source the sentence still reads — "of the — encounters in the period" is visibly a figure that
 *  has not been computed, which is what a reader needs to know. A zero would be a claim.
 *
 *  AN UNRESOLVED READ RENDERS AS PLAIN PROSE. The two absences are unlike and are treated unlike: a
 *  `MetricRef` has no words of its own, so it must leave a mark or the sentence loses a noun; a `Read`
 *  IS the words, so a binding that resolves to nothing degrades to exactly the sentence a narrator
 *  wrote. Never wrong, only less. */
function ProseText({ prose, metrics, reads, cite }: {
  prose: NarratedText; metrics: MetricSet | null; reads?: ReadLens;
  /** SPEC-INLINE-ANCHOR — the section's citation binding, so an inline reference anchors ITSELF rather
   *  than leaning on the field's widened span. Same control the field's own superscript uses. */
  cite?: (span?: string) => ReactNode;
}) {
  const segments: SpecSegment[] = prose.segments ?? [{ kind: "text", text: prose.text }];
  return <Segments segments={segments} metrics={metrics} reads={reads} cite={cite} />;
}

/** Inline content grouped into PARAGRAPHS, for a field that has both breaks and references.
 *
 *  `paragraphs()` does this for plain text and cannot be used on a field carrying references, because
 *  flattening to `prose.text` is what drops them, and a flattened Overview loses the cited measurement
 *  year (`SPEC-PARAMETER-REF`): a `ParameterRef` projects to nothing in the plain text
 *  (`loader.py::_plain`), so *the 2026 measurement period* would render as *the measurement period* and
 *  the reference would be invisible rather than absent.
 *
 *  A BLANK LINE CAN ONLY FALL INSIDE A TEXT RUN — a reference is a token in a sentence, never a break
 *  between two — so the split is found there and only there. Runs are NOT trimmed: a run adjacent to a
 *  reference owns the space that separates them ("the " + `2026`), and trimming it would join the two
 *  words. Whitespace at a paragraph's own edges is dropped by CSS text processing, which is where the
 *  rest of this document already leaves it. */
function segmentParagraphs(segments: SpecSegment[]): SpecSegment[][] {
  const out: SpecSegment[][] = [];
  let para: SpecSegment[] = [];
  // An empty paragraph is dropped rather than pushed: leading and trailing blank lines in a quoted
  // markdown field are formatting, and `paragraphs()` drops them for the same reason.
  const close = () => { if (para.length > 0) out.push(para); para = []; };
  for (const seg of segments) {
    if (seg.kind !== "text") { para.push(seg); continue; }
    seg.text.split(/\n\s*\n/).forEach((part, i) => {
      if (i > 0) close();
      if (part.trim()) para.push({ kind: "text", text: part });
    });
  }
  close();
  return out;
}

/** The one renderer for inline content, wherever it appears — a lede paragraph, a bullet, or a
 *  sentence in an answer.
 *
 *  Extracted from `ProseText` when `SPEC-READ-REF` gave list ITEMS segments of their own: a read is
 *  most often named inside a bullet ("recorded on the problem list or as an encounter diagnosis"), and
 *  a bullet that rendered its segments by a second code path is a bullet whose chips could look and
 *  behave differently from the same chip one line above it.
 *
 *  EXPORTED so that any other prose with references renders them through this, not through a second
 *  implementation that would drift in exactly the way this extraction already prevented once. */
export function Segments({ segments, metrics, reads, cite }: {
  segments: SpecSegment[]; metrics: MetricSet | null; reads?: ReadLens;
  cite?: (span?: string) => ReactNode;
}) {
  return (
    <>
      {segments.map((seg, i) => (
        seg.kind === "text" ? <MarkdownInline key={i} text={seg.text} />
          : seg.kind === "read" ? <ReadPhrase key={i} ref_={seg} reads={reads} cite={cite} />
          : seg.kind === "define" ? <DefinePhrase key={i} ref_={seg} reads={reads} cite={cite} />
          : seg.kind === "parameter" ? <CitedParameter key={i} ref_={seg} reads={reads} />
          : seg.kind === "terminology" ? <TerminologyPhrase key={i} ref_={seg} reads={reads} cite={cite} />
          : seg.kind === "span" ? <SpanPhrase key={i} ref_={seg} cite={cite} />
          : seg.kind === "chart" ? <CitedChart key={i} ref_={seg} metrics={metrics} reads={reads} />
          : <CitedFigure key={i} ref_={seg} metrics={metrics} reads={reads} />
      ))}
    </>
  );
}

/** SPEC-DEFINE-REF — a phrase in a clinical sentence that names another element.
 *
 *  IT IS THE SAME CONTROL THE CQL TOKEN USES — literally `DefineLink`, not a parallel implementation of
 *  it. A define referenced from prose and the same define referenced from code are one object, so they
 *  get one lens, one gesture and one set of verbs; building a second thing here is how the two come to
 *  disagree about what a reference does.
 *
 *  THE PHRASE STAYS PROSE. `DefineLink` renders whatever children it is given, so the sentence keeps its
 *  own words and its reading face — "primary example condition diagnosis", never the title-cased declared
 *  name. What marks it is the link ink the CQL token already uses.
 *
 *  UNRESOLVED, IT IS JUST WORDS — the degradation every binding in this document follows. A reference to
 *  a define this document does not render (an unreachable one, or a name that has moved) renders as
 *  exactly the sentence the narrator wrote. */
function DefinePhrase({ ref_, reads, cite }: {
  ref_: SpecDefineRef; reads?: ReadLens; cite?: (span?: string) => ReactNode;
}) {
  // The bundle carries the define resolver too (see `ReadLens`), so an unresolvable reference and an absent
  // bundle degrade the same way: to the words the narrator wrote.
  const entry = reads?.defineEntry(ref_.define);
  if (!reads || !entry) return <>{ref_.text}{cite?.(ref_.sourceSpan)}</>;
  return (
    <>
      <DefineLink entry={entry} ctx={reads.inspector} selected={reads.defineSelected(ref_.define)}
        onSelect={reads.onSelect} className="mw-defref">
        {ref_.text}
      </DefineLink>
      {/* ABSENT for a transitive mention — a phrase naming something two steps down the chain has no line
          in THIS body, and the reference itself is the anchor. */}
      {cite?.(ref_.sourceSpan)}
    </>
  );
}

/** SPEC-DEFINE-REF — a define named by its DECLARED name (a scope note's reach list, a data requirement's
 *  call site, a metric's subject), linked when this document renders it and plain words when it does not.
 *
 *  Four call sites had written this resolve-or-degrade dance out longhand, which is three chances for one
 *  of them to drift — and the shape of the drift would be a reference that renders as a link to a lens with
 *  nothing in it. `DefinePhrase` is the other half of the same idea and stays separate: it carries a
 *  narrator's OWN words plus a citation, where this carries the declared name. */
function DefineName({ name, reads, className = "mw-defref" }: {
  name: string; reads?: ReadLens; className?: string;
}) {
  const entry = reads?.defineEntry(name);
  if (!reads || !entry) return <>{name}</>;
  return (
    <DefineLink entry={entry} ctx={reads.inspector} selected={reads.defineSelected(name)}
      onSelect={reads.onSelect} className={className}>
      {name}
    </DefineLink>
  );
}

/** SPEC-READ-REF — a phrase in the prose that names a read: the words, and the data behind them.
 *
 *  THE PHRASE STAYS PROSE. It is set in the reading face at reading size and keeps its place in the
 *  sentence; what marks it is a dotted underline, the typographic convention for "there is more here"
 *  that costs a sentence nothing. The COUNT is a chip beside it, offset in tabular mono, because it is
 *  data and the sentence is not (`design-system.md`: mono is for code and figures).
 *
 *  THE GESTURE IS THE CQL TOKEN'S, and deliberately so. `RetrieveLink` previews on hover and pins on a
 *  press; a phrase naming the same read and answering the same press differently would be a second
 *  vocabulary for one object. So this pins too, and its tray carries the same two verbs — one of which
 *  scopes the inspector, because that pane is scoped by selection rather than by scroll position
 *  (`APP-WORKBENCH`).
 *
 *  THE PHRASE STILL SHOWS THE SCOPE IT SET. `.on` stays: it is how a reader sees which read the pane is
 *  describing without looking away from the sentence. The phrase carries no `aria-pressed`: the press
 *  opens the lens rather than toggling the scope, and the toggle is the tray's button.
 *
 *  UNBOUND, IT IS JUST WORDS. A binding naming a profile this measure does not retrieve resolves to
 *  nothing and the sentence renders as written — the degradation `SPEC-METRIC` asks for everywhere: no
 *  invented figure, no error in a clinical document, and no chip promising something to click. */
function ReadPhrase({ ref_, reads, cite }: {
  ref_: SpecReadRef; reads?: ReadLens; cite?: (span?: string) => ReactNode;
}) {
  const pop = useRefLens();
  const retrieve = reads?.resolve(ref_) ?? null;
  // Unbound, the words survive — and so does the anchor, because a phrase whose binding did not resolve
  // is still a claim about a line and a reader can still check it.
  if (!reads || !retrieve) return <>{ref_.text}{cite?.(ref_.sourceSpan)}</>;
  const count = reads.count(retrieve.key);
  const selected = reads.selectedKey === retrieve.key;
  const filter = retrieve.valueSet ?? retrieve.code;
  return (
    <span className="mw-reflens-wrap" ref={pop.wrap}>
      {/* NO `title` — the lens is the tooltip (see `DefineLink`). */}
      <button className={"mw-readref" + (selected ? " on" : "")} {...pop.trigger}>
        <span className="ph">{ref_.text}</span>
        {/* SPEC-METRIC — no figure, no chip. A "not computed" chip on every bound phrase would be four
            words of chrome inside a clinical sentence, repeated down the page; the compute pill states
            the document's data state once, in the toolbar. */}
        {count != null && <span className="ct tnum">{count.toLocaleString()}</span>}
      </button>
      {/* SPEC-INLINE-ANCHOR — the phrase's OWN line, outside the button so pressing the anchor opens the
          CQL rather than the lens. A bullet naming two reads must not carry one span over both, since
          that cannot say which phrase is which line. */}
      {cite?.(ref_.sourceSpan)}
      {/* The SAME box the CQL token's lens opens (`RefLensBox`) — one read, one answer, whichever surface
          the reader pressed it from. These two could drift, the prose lens stating a count while the
          code lens stated `mustSupport`; sharing the inspector's own read scope is the strongest form of
          the fix, because there is no read-lens body for a second copy to exist in. */}
      {pop.open && (
        <RefLensBox pop={pop} label={retrieve.type} ctx={reads.inspector} entry={null} read={retrieve}
          sel={{ kind: "retrieve", key: retrieve.key }} selected={selected} onSelect={reads.onSelect} />
      )}
    </span>
  );
}

/* The prose phrase's lens and the CQL token's lens both render the inspector's `ReadScope` through
   `RefLensBox`, the same component the pane uses (`SPEC-REF-LENS`). The drift is impossible rather than
   fixed: there is no read-lens body for a second copy to exist in. `ReadScope` states one thing more:
   why the count is absent, which a lens cannot tell (`SPEC-METRIC`) without knowing which absence it is
   looking at. */

/** SPEC-TERMINOLOGY-REF — a phrase in a clinical sentence that names a value set or a code.
 *
 *  THE LAST OF THE INLINE REFERENCES, and the one closest to the reader's actual question. A clinician
 *  checking *example condition* wants to know which codes count, and the narrative can only mention
 *  that value set: the OID is in the Appendix and the sentence has no way to reach it, while the identical
 *  name inside the CQL block is followable. Same asymmetry `SPEC-DEFINE-REF` closes for defines
 *  (`SPEC-EXPLAIN-ACCOUNTING`).
 *
 *  THE PHRASE STAYS PROSE, with the one underline every lens-able phrase in this document shares
 *  (`SPEC-INLINE-ANCHOR`) — it is `.mw-defref`, literally the same mark a bound define carries, because
 *  *prose you can press* is one affordance and drawing it two ways for two reference kinds is the drift
 *  that rule exists to prevent.
 *
 *  ITS LENS HAS ONE VERB, and that is a real difference from the others rather than an omission. Open
 *  goes to the Appendix ROW that declares it — the row, never the table's heading, which is
 *  `SPEC-REF-LENS`'s rule that a reference's verb lands on the thing and not on the section listing it.
 *  There is no Pin, because Pin scopes the inspector and `Selection` is `define | retrieve`: a value set
 *  is not a thing the pane can be scoped to, and a disabled verb would promise one that is coming.
 *
 *  EVERYTHING IT STATES IS DERIVED, including WHICH KIND it is, so it reads identically in either Explain
 *  state and a narrator cannot mislabel a code as a value set. Unresolved — a name this closure does not
 *  declare, or an unqualified reference the loader dropped — it renders as the words that were written. */
function TerminologyPhrase({ ref_, reads, cite }: {
  ref_: SpecTerminologyRef; reads?: ReadLens; cite?: (span?: string) => ReactNode;
}) {
  const pop = useRefLens();
  const term = reads?.terminology(ref_.library, ref_.name) ?? null;
  if (!term) return <>{ref_.text}{cite?.(ref_.sourceSpan)}</>;
  const isVs = term.kind === "valueset";
  return (
    <span className="mw-reflens-wrap" ref={pop.wrap}>
      {/* NO `title` — the lens is the tooltip (see `DefineLink`). */}
      <button className="mw-defref" {...pop.trigger}>{ref_.text}</button>
      {cite?.(ref_.sourceSpan)}
      {/* PORTALED like every other lens, though its BODY is its own. There is one popover placement in this
          document (`useRefLens`), and a terminology lens left behind as an absolutely-positioned box would
          be the only reference in the page still clipped by the reading column. What it does NOT get is the
          inspector: a `Selection` is a define or a read, so a value set is not something the pane can be
          scoped to — which is also why this lens has one verb rather than two. */}
      {pop.open && pop.portal(
        <div className="mw-reflens" {...pop.lens} role="dialog" aria-label={term.name}>
          <span className="mw-reflens-head">
            <span className={"mw-spec-kind " + (isVs ? "vs" : "cd")}>{isVs ? "vs" : "cd"}</span>
            <b>{term.name}</b>
            <span className="mw-reflens-acts">
              <button aria-label="Go to the Appendix entry" title="Go to the Appendix entry"
                onClick={(e) => {
                  e.stopPropagation();
                  pop.close();
                  document.getElementById(term.anchor)?.scrollIntoView({ behavior: "smooth", block: "center" });
                }}>
                <OpenRef size={14} />
              </button>
            </span>
          </span>
          <span className="mw-reflens-body">
            <span className="mw-reflens-lib">{term.library}</span>
            {/* The identifier, in mono because it is machine data (`design-system.md` section 1). A value
                set states its OID; a code states its code and the system that gives it meaning, which a
                code without one does not have. */}
            {term.id
              ? <span className="mw-reflens-type">{isVs ? "OID " : ""}{term.id}</span>
              : <span className="mw-reflens-note">
                  The published library declared no {isVs ? "OID" : "code"} for this.
                </span>}
            {term.system && <span className="mw-reflens-note">System {term.system}</span>}
            {term.display && term.display !== term.name && (
              <span className="mw-reflens-note">{term.display}</span>
            )}
            <span className="mw-reflens-note">
              {isVs
                ? "A value set is an EXTERNAL list, expanded from the terminology it is bound to — this "
                  + "document states which list, never its members."
                : "A direct reference code names one concept, stated inline in the logic rather than "
                  + "drawn from a list."}
            </span>
            {/* NO `LensPending` FOOTER. A "pin it to see them here" notice would read under a lens with nothing to pin:
                this reference has one verb, and the pane it points at cannot be scoped to a value set. That
                notice belongs to a different lens's limitation, and printing it here by inheritance would mislead. */}
          </span>
        </div>,
      )}
    </span>
  );
}

/** SPEC-PARAMETER-REF — an execution parameter's value, substituted into the sentence.
 *
 *  IT NEEDS NO RUN, and it is the only citation here that does not. A parameter is an execution INPUT
 *  (`APP-EXEC-PARAMS`) selected in the compute pill, so *the 2026 measurement period* reads the same
 *  with no data source attached as it does after a run — which is why it is safe in a document a reader
 *  may open cold, where a figure would be an absence mark.
 *
 *  MONO, because it is data in a sentence that is not (`design-system.md`: mono is code and figures) —
 *  the same treatment a cited figure gets, for the same reason. NOT followable: a figure names a define
 *  and has that define's lens behind it, while a parameter's whole content is the value already printed,
 *  so a press would open a panel restating the word next to it.
 *
 *  UNRESOLVED, IT RENDERS NOTHING and the sentence closes over the gap — write around the citation, the
 *  rule `SPEC-METRIC-REF` sets for every reference whose value may be absent. In practice the period
 *  always resolves (it is a selection with a default), so this is the degradation rather than the case. */
function CitedParameter({ ref_, reads }: { ref_: SpecParameterRef; reads?: ReadLens }) {
  const value = reads?.params[ref_.name];
  if (!value) return null;
  return <span className="mw-pref tnum" title={ref_.name}>{value}</span>;
}

/** SPEC-METRIC-REF — one figure cited in a sentence, and followable to the element it belongs to.
 *
 *  A FIGURE MUST BE FOLLOWABLE. Reads and defines named in prose open the
 *  reference lens; a cited figure rendered as an inert span would leave the most load-bearing token in a clinical
 *  sentence — the number — as the only one that answers nothing when pressed. A figure NAMES a define,
 *  so it gets that define's lens: what it returns, which library owns it, what it counted, and the same
 *  two verbs.
 *
 *  ITS ANCHOR IS THE ELEMENT, NOT A LINE. A `MetricRef` cites a define's OUTPUT, which is the whole
 *  define rather than any part of it, so there is no `sourceSpan` here and adding one would be false
 *  precision. Following the reference IS the anchor — the same argument that leaves a transitive
 *  `ConceptRef` unanchored.
 *
 *  Tabular mono, so a number inside prose still reads as data (`design-system.md`: mono is code and
 *  figures). An unresolved figure keeps the absence mark and stays INERT: there is nothing to look at,
 *  and a pressable em-dash promises otherwise. */
function CitedFigure({ ref_, metrics, reads }: {
  ref_: SpecMetricRef; metrics: MetricSet | null; reads?: ReadLens;
}) {
  const figure = metrics?.byKey.get(metricKey(ref_.library, ref_.define)) ?? null;
  const value = !figure ? null
    : ref_.grain === "element" ? figure.elements
    : figure.subjects;
  // `share` needs the define's base, and the base rule lives with placement — which this reference does
  // not carry. Resolved through the same counts the rest of the document reads, against the population
  // chain: a cited share whose base is unknown resolves to nothing rather than to a percentage of a
  // denominator nobody named (`SPEC-METRIC`).
  const share = ref_.as === "share" ? citedShare(metrics, ref_) : null;
  const text = ref_.as === "share"
    ? (share != null ? formatShare(share) : null)
    : (value != null ? value.toLocaleString() : null);
  if (text == null) {
    return <span className="mw-mref absent" title={`${ref_.define} — not computed`}>—</span>;
  }
  const entry = reads?.defineEntry(ref_.define);
  if (!reads || !entry) {
    return <span className="mw-mref tnum" title={`${ref_.define} · ${ref_.grain} grain`}>{text}</span>;
  }
  return (
    <DefineLink entry={entry} ctx={reads.inspector} selected={reads.defineSelected(ref_.define)}
      onSelect={reads.onSelect} className="mw-mref tnum">
      {text}
    </DefineLink>
  );
}

/** SPEC-INLINE-ANCHOR — a phrase bound to lines of its own define. The words stay prose; the citation
 *  after them is the same superscript every claim in the section uses, so pressing it opens the CQL with
 *  those lines marked. Where no citation binding exists (the Overview), it is just the words. */
function SpanPhrase({ ref_, cite }: { ref_: SpecSpanRef; cite?: (span?: string) => ReactNode }) {
  return <><MarkdownInline text={ref_.text} />{cite?.(ref_.sourceSpan)}</>;
}

/** SPEC-INLINE-CHART — a small chart cited in prose, filled from the run. It never carries a number of its
 *  own: with no run, or no figure for the define, it is the absence mark a cited figure leaves. */
function CitedChart({ ref_, metrics, reads }: {
  ref_: SpecChartRef; metrics: MetricSet | null; reads?: ReadLens;
}) {
  if (ref_.chart === "histogram") return <CitedHistogram ref_={ref_} reads={reads} />;
  return <CitedProgress ref_={ref_} metrics={metrics} />;
}

const absentChart = (define: string) => (
  <span className="mw-mref absent" title={`${define} — not computed`}>—</span>
);

/** SPEC-INLINE-CHART — `progress`: the define's figure against its base, sized to sit in a line of text.
 *  The share is the one a cited `{share}` figure reads, so the bar and the number beside it cannot differ.
 *  Hovering or focusing it opens a card that names the two counts and the base. */
function CitedProgress({ ref_, metrics }: { ref_: SpecChartRef; metrics: MetricSet | null }) {
  const cited = citedFraction(metrics, {
    kind: "metric", library: ref_.library, define: ref_.define, grain: ref_.grain, as: "share" });
  if (!cited) return absentChart(ref_.define);
  const pct = Math.max(0, Math.min(1, cited.share)) * 100;
  return (
    <span className="mw-chart mw-chart-progress" role="img" tabIndex={0}
      aria-label={`${ref_.define}: ${formatShare(cited.share)} of ${cited.baseName}`}>
      <span className="track" aria-hidden="true"><span className="fill" style={{ width: `${pct}%` }} /></span>
      <span className="v tnum" aria-hidden="true">{formatShare(cited.share)}</span>
      <span className="mw-chart-card" aria-hidden="true">
        <span className="hd">{ref_.define}</span>
        <span className="big tnum">{formatShare(cited.share)}</span>
        <span className="track wide"><span className="fill" style={{ width: `${pct}%` }} /></span>
        <span className="cap tnum">
          {cited.count.toLocaleString()} of {cited.base.toLocaleString()} · {cited.baseName}
        </span>
      </span>
    </span>
  );
}

/** SPEC-INLINE-CHART — the bins of a cut in their axis order. An ordinal cut (age bands) is drawn low to high
 *  by each label's leading number, so the shape is the distribution's. A cut whose labels are not all
 *  numeric (sex) keeps the profile's order. */
export function axisOrder<T extends { label: string }>(bins: readonly T[]): T[] {
  const lead = (label: string) => { const m = /^\s*(\d+(?:\.\d+)?)/.exec(label); return m ? Number(m[1]) : null; };
  if (!bins.every((b) => lead(b.label) !== null)) return [...bins];
  return [...bins].sort((a, b) => (lead(a.label) as number) - (lead(b.label) as number));
}

/** SPEC-INLINE-CHART — `histogram`: one cut of the define's patients, from its data profile
 *  (`APP-PROFILE-STRATA`). The profile comes through `useDefineProfile`, the one place a profile is
 *  fetched, with the inspector's scope, so the chart and the pane describe one evaluation. Bins are the
 *  profile's own, in axis order. A cut the profile does not serve, or no scope, is the absence mark. */
function CitedHistogram({ ref_, reads }: { ref_: SpecChartRef; reads?: ReadLens }) {
  const entry = reads?.defineEntry(ref_.define) ?? null;
  const ctx = reads?.inspector;
  const { profile } = useDefineProfile(ctx?.definitionId ?? "", entry, ctx?.scope ?? null);
  const cut = profile?.strata?.find((s) => s.id === ref_.by || s.dimension === ref_.by) ?? null;
  if (!cut || cut.bins.length === 0) return absentChart(ref_.define);
  return <HistogramChart define={ref_.define} cut={cut} />;
}

/** SPEC-INLINE-CHART — the histogram itself: bars in a line of text, and a card with every bin's label, count
 *  and share on hover or focus. Exported for its test. */
export function HistogramChart({ define, cut }: { define: string; cut: ProfileStratum }) {
  const bins = axisOrder(cut.bins);
  const top = Math.max(...bins.map((b) => b.share), 0) || 1;
  const total = bins.reduce((n, b) => n + b.count, 0);
  const described = bins.map((b) => `${b.label} ${formatShare(b.share)}`).join(", ");
  return (
    <span className="mw-chart mw-chart-hist" role="img" tabIndex={0}
      aria-label={`${define}, ${cut.label}: ${described}`}>
      <span className="bars" aria-hidden="true">
        {bins.map((b) => (
          <span key={b.label} className="bin"><i style={{ height: `${Math.max(6, (b.share / top) * 100)}%` }} /></span>
        ))}
      </span>
      <span className="lab" aria-hidden="true">{cut.label.toLowerCase()}</span>
      <span className="mw-chart-card" aria-hidden="true">
        <span className="hd">{define} · {cut.label.toLowerCase()}</span>
        <span className="rows">
          {bins.map((b) => (
            <span key={b.label} className="row">
              <span className="k">{b.label}</span>
              <span className="track"><span className="fill" style={{ width: `${(b.share / top) * 100}%` }} /></span>
              <span className="n tnum">{b.count.toLocaleString()}</span>
              <span className="p tnum">{formatShare(b.share)}</span>
            </span>
          ))}
        </span>
        <span className="cap tnum">{total.toLocaleString()} {cut.unit}{cut.note ? `. ${cut.note}` : ""}</span>
      </span>
    </span>
  );
}

/** The figure a CITED share reads, with its counts and the base it is a share of.
 *
 *  The scored library's `Numerator` reads the reported rate (`SPEC-REPORTED-RESULT`): the Numerator within the
 *  Denominator after removals, as the client scored it. Its counted share of every patient is not what a
 *  sentence about patients at target means, and the header states the rate two screens up. Every other
 *  define reads its share of its own base (`SPEC-POPULATION-CASCADE`, `SPEC-ATTRITION`). */
export function citedFraction(metrics: MetricSet | null, ref_: SpecMetricRef):
  { share: number; count: number; base: number; baseName: string } | null {
  if (!metrics) return null;
  const own = metrics.byKey.get(metricKey(ref_.library, ref_.define));
  if (!own) return null;
  const r = metrics.readout;
  if (ref_.define === "Numerator" && r?.kind === "rate") {
    return { share: r.value, count: r.numerator, base: r.base, baseName: "the Denominator after removals" };
  }
  const resolved = resolveMetric(metrics, {
    // A reference names a define; the base rule needs the define's placement, and the only part of a
    // `SpecMetric` this needs is the name to resolve against. Everything else is the renderer's.
    form: "count", subjectUnit: "patients", elementGrain: null, resultType: null, valueShape: "row",
    countOf: ref_.define, base: null,
  }, ref_.library);
  if (resolved?.share == null || !resolved.base) return null;
  return { share: resolved.share, count: resolved.subjects, base: resolved.base.subjects,
    baseName: resolved.base.name === ALL_PATIENTS ? "all patients" : resolved.base.name };
}

/** The base for a CITED share. The reported rate for the scored Numerator, else the define's own base. */
function citedShare(metrics: MetricSet | null, ref_: SpecMetricRef): number | null {
  return citedFraction(metrics, ref_)?.share ?? null;
}

/** SPEC-REPORTED-RESULT — the measure's own reported figure, at the head of the document.
 *
 *  WHY IT IS HERE. The performance rate with its four legs is the figure every
 *  reader of an eCQM specification arrives looking for; a document that states forty criterion counts
 *  and not the one number the measure exists to report has buried its own conclusion.
 *
 *  THE BARS ARE THE POINT, and they are the SAME `FunnelView` (`Funnel.tsx`) — numbers as text
 *  do not carry magnitude, and a reader cannot see from "10,318 / 1,204 / 6,187" that the exclusions
 *  are a sliver and the numerator is two thirds. One component, so the two surfaces cannot draw the
 *  same funnel differently (`APP-SPEC-MODEL`); the compact treatment is CSS in this context.
 *
 *  With no data source this renders NOTHING — not a placeholder. The compute pill states the document's
 *  data state once, in the toolbar, and a second "not computed" panel at the top of the page is chrome
 *  telling the reader about an absence the pill already reports. */
function ReportedResult({ funnel, metrics }: { funnel: Funnel | null; metrics: MetricSet | null }) {
  if (!funnel || !metrics || funnel.stages.length === 0) return null;
  const leg = (name: string) => metrics.counts[name];
  const legs = [
    { key: "initial", label: "initial pop", value: leg("Initial Population"), cls: "" },
    { key: "den", label: "denominator", value: leg("Denominator"), cls: "den" },
    { key: "exc", label: "exclusions", value: leg("Denominator Exclusions"), cls: "exc" },
    { key: "num", label: "numerator", value: leg("Numerator"), cls: "num" },
  ].filter((l) => l.value != null);
  const readout = readoutText(funnel.readout);

  return (
    <section className="mw-spec-result" aria-label="Reported result">
      <div className="mw-spec-result-head">
        {/* SPEC-SCORING-METHODOLOGY — the reported figure is whatever this measure's DECLARED scoring
            reports, and its caption names its own base. `SPEC-METRIC` requires the base everywhere and
            here most of all: a proportion's denominator is the denominator LESS the removals, which is
            not the figure printed two inches to the left under "denominator". The caption names its base
            from the scoring it declares, not in fixed words that hold only for a proportion. */}
        {readout && (
          <div className="rate">
            <span className="big tnum">{readout.figure}</span>
            <span className="cap">{readout.caption}</span>
          </div>
        )}
        <div className="legs">
          {legs.map((l) => (
            <div key={l.key} className={"leg " + l.cls}>
              <span className="n tnum">{l.value!.toLocaleString()}</span>
              <span className="l">{l.label}</span>
            </div>
          ))}
        </div>
      </div>
      <FunnelView funnel={funnel} />
      <SampleFigures metrics={metrics} />
    </section>
  );
}

/** SPEC-SAMPLE-METRIC — the mark, wherever sample figures are. One per surface that shows them.
 *
 *  "The renderer MARKS it wherever it appears, as plainly as the EXPLAIN chip marks interpreted prose"
 *  is an obligation, not a nicety: a figure in a clinical specification is indistinguishable from a
 *  real one once drawn, and this is what keeps `APP-NO-UI-MOCK` enforceable while the run-backed
 *  derivation is built. It disappears on its own when the provenance on the payload becomes `run`. */
function SampleFigures({ metrics }: { metrics: MetricSet | null }) {
  if (!metrics || metrics.provenance !== "sample") return null;
  return (
    <p className="mw-sample-mark" role="note">
      <span className="tag">sample figures</span>
      {metrics.caveat ?? "No run has produced these."}
    </p>
  );
}

/** SPEC-NARRATIVE-TAGS — the body fields, in reporting order. `title` is absent deliberately: it
 *  renders as the element's heading, not as a paragraph, so it is not part of any run. */
const NARRATION_FIELDS = ["text", "comment", "rationale", "guidance"] as const;

/** SPEC-NARRATIVE-TAGS — the labelled lanes under the lede, and the word each one is called.
 *
 *  `@comment` SITS DIRECTLY UNDER THE DESCRIPTION IT CONTINUES, before the why and the how. It is the
 *  same author still answering "what is this" — a helper's interval function gives one line of
 *  `@description` and then a paragraph of `@comment` on which timing choice types it covers — so
 *  putting it after the two clinical lanes would break the answer in half around them.
 *
 *  ITS LABEL NAMES ITS SOURCE, not a question. "Why this matters" and "How to read it" are the two
 *  questions of the triple and their labels say so; `@comment` answers no fixed question, so a label
 *  inventing one for it would describe prose we did not read. "Author's note" is what it is, and the
 *  darker ink of `.mw-narr-authored` around it is already saying whose. */
const NARRATION_LANES = {
  comment: { cls: "note", label: "Author's note" },
  rationale: { cls: "why", label: "Why this matters" },
  guidance: { cls: "how", label: "How to read it" },
} as const;

/** One Overview field UNDER ITS OWN HEADING, so it is a run of one.
 *
 *  Most Overview fields are: Description, Intent, Clinical Rationale, Guidance and How to read all sit
 *  below an `h2` of their own, and there is nothing adjacent to group them with. Scope & Non-Goals is
 *  the exception — several fields under ONE heading — so it builds its run itself and renders the bodies
 *  with `OverviewBody`. This wrapper exists so the common case stays one call. */
/** An Overview heading. A plain `h2`: everything under it is the author's (`DOC-EXPLAIN-REMOVE`). */
/** SPEC-DOCUMENT-HEADER — the scoring type in words, from the DECLARED scoring. Null for an undeclared or
 *  unsupported type, so the header prints nothing rather than a guess. */
export function scoringTypeLabel(s: string | null | undefined): string | null {
  const kind = scoringLabel(s);
  if (!kind) return null;
  const words = kind.charAt(0).toUpperCase() + kind.slice(1);
  return `${words} measure`;
}

/** SPEC-DOCUMENT-HEADER — the measurement period as the run is scoped to it: the same value the period
 *  dropdown shows (`periodLabel`). Null when the parameter is absent, rather than a guessed year. */
export function measurementPeriodText(parameters: Record<string, string>): string | null {
  const year = Number(parameters["Measurement Period"]);
  return parameters["Measurement Period"] && Number.isFinite(year) ? `Measurement period ${periodLabel(year)}` : null;
}

/** SPEC-DOCUMENT-HEADER — the run's key figures, one row under the title: Initial Population, Denominator,
 *  Numerator and the reported result. A figure the run did not compute is the absence mark ("—"), never a
 *  zero. Shares the figure styles of the Summary's reported result (`.mw-spec-result .legs`). */
function KeyFigures({ metrics, funnel }: { metrics: MetricSet; funnel: Funnel | null }) {
  const count = (name: string) => metrics.counts[name];
  const readout: Readout = (funnel ? funnel.readout : metrics.readout) ?? null;
  const result = readoutText(readout);
  const resultLabel = readout?.kind === "rate" ? "performance rate"
    : readout?.kind === "ratio" ? "ratio" : readout?.kind === "count" ? "subjects" : "result";
  const keys = [
    { key: "ip", label: "initial population", value: count("Initial Population")?.toLocaleString() ?? "—", cls: "" },
    { key: "den", label: "denominator", value: count("Denominator")?.toLocaleString() ?? "—", cls: "den" },
    { key: "num", label: "numerator", value: count("Numerator")?.toLocaleString() ?? "—", cls: "num" },
    { key: "res", label: resultLabel, value: result?.figure ?? "—", cls: "num" },
  ];
  return (
    <section className="mw-spec-keys" aria-label="Key figures">
      <div className="legs">
        {keys.map((k) => (
          <div key={k.key} className={"leg " + k.cls}>
            <span className="n tnum">{k.value}</span>
            <span className="l">{k.label}</span>
          </div>
        ))}
      </div>
    </section>
  );
}

function OverviewHeading({ id, title }: { id: string; title: string }) {
  return <h2 id={id}>{title}</h2>;
}

function OverviewProse({ prose, metrics = null, reads }: {
  prose: NarratedText;
  /** SPEC-PARAMETER-REF — the same resolvers the criteria sections use. An Overview sentence is a
   *  sentence, so a reference inside one resolves the same way or the document has two answers. */
  metrics?: MetricSet | null; reads?: ReadLens;
}) {
  return (
    <NarratedRun run={toProse(prose)}>
      <OverviewBody prose={prose} metrics={metrics} reads={reads} />
    </NarratedRun>
  );
}

/** One Overview field's prose, as its author wrote it — WITHOUT the provenance mark, so a caller that is
 *  already inside a run does not open a second one.
 *
 *  SPEC-MEASURE-METADATA — the text may be FHIR `markdown` quoted verbatim from the measure's own
 *  resource, so its paragraphs and links are rendered rather than flattened: reformatting someone
 *  else's published prose is a silent edit of it. Attribution follows the LAST paragraph so a quoted
 *  field says whose words it is, which is the whole reason quoting beats paraphrasing. */
function OverviewBody({ prose, metrics = null, reads }: {
  prose: NarratedText; metrics?: MetricSet | null; reads?: ReadLens;
}) {
  // SPEC-PARAMETER-REF — THROUGH THE SEGMENTS, not through `prose.text`. Rendering the plain projection
  // here is what made an Overview field the one place in the document where an inline reference silently
  // vanished: `How to read this document` cites the measurement period, and the reader saw the sentence
  // with the year deleted. Normalised to one text run when the field carries no references, so there is
  // still exactly one path — the same normalisation `ProseText` makes for the criteria.
  const paras = segmentParagraphs(prose.segments ?? [{ kind: "text", text: prose.text }]);
  return (
    <>
      {paras.map((para, i) => (
        <p key={i}>
          <Segments segments={para} metrics={metrics} reads={reads} cite={noCite} />
          {i === paras.length - 1 && <Attrib prose={prose} />}
        </p>
      ))}
      {/* SPEC-NARRATIVE-DEVICES — an Overview field carries the same devices a criterion does. "How to
          read this document" is a set of pointers, and a set of pointers is a list; written as a
          paragraph it is the one part of the page nobody finishes. Citations are NOT offered here:
          an Overview field is about the measure or the document, not about lines of one define, so a
          superscript would be false precision (agent/skills/clinical-explain/SKILL.md).

          The resolvers ARE offered, and for the same reason the paragraph above gets them: a bullet in
          "Where to go for what" names the same things its lead sentence does, and a reference that
          worked in one and not the other is the split `Segments` exists to prevent. */}
      <Devices blocks={prose.blocks} cite={noCite} metrics={metrics} reads={reads} />
    </>
  );
}

/** SPEC-NARRATIVE-TAGS — an item in the Scope & Non-Goals lane. `kind` decides only how the item RENDERS
 *  — `@scope` as paragraphs, each `@nonGoal` as a bullet — and carries no provenance meaning; that is
 *  read from the prose itself, so the run breaks on a boundary the author asserted either way. */
type ScopeItem = { kind: "scope" | "nonGoal"; prose: NarratedText };

/** Overview prose has no CQL pane to point at, so its devices render uncited. */
const noCite = () => null;

/** APP-NARRATIVE-PROVENANCE — WHO asserted it, for prose quoted from its author.
 *
 *  The counterpart of the Narrative chip and deliberately quieter: narration is the exceptional case
 *  a reader must not miss, attribution is the reassuring one. It is still stated, because "authored"
 *  with nobody behind it is not a claim anyone can weigh — and because the point of quoting a steward
 *  instead of paraphrasing them is lost if the page does not say who it is. */
function Attrib({ prose }: { prose: NarratedText }) {
  if (prose.provenance !== "authored" || !prose.author) return null;
  return (
    <span className="mw-spec-attrib" title={prose.sourceRef ? `Quoted from ${prose.sourceRef}` : undefined}>
      — {prose.author}
    </span>
  );
}

/** SPEC-NARRATIVE-DEVICES — the citation binding, owned once per section.
 *
 *  A claim carrying a `sourceSpan` gets a superscript. Clicking it opens the CQL pane and highlights
 *  the lines the claim is about — which is what "traceable" has to mean. Provenance already says
 *  whose words these are; without the anchor the reader is told a sentence is interpreted and given
 *  no way to check it against the thing it interprets.
 *
 *  Spans come from the tags (`SPEC-INLINE-ANCHOR`). A line link (`#L3-5`) is counted by its author, and
 *  `SPEC-NARRATIVE-CHECK` fails when it falls outside its define. A bound phrase gets its line from the
 *  ELM locator of the use, on the server. */
/** SPEC-INLINE-ANCHOR — a span as the chip reads it: `L3`, or `L2–5` for a range. */
export function lineChip(span: string): string {
  return `L${span.replace("-", "–")}`;
}

function useCitations() {
  const [lines, setLines] = useState<string | null>(null);
  const cite = useCallback((span?: string): ReactNode => {
    if (!span) return null;
    return (
      <button className={"mw-cite" + (lines === span ? " on" : "")} aria-pressed={lines === span}
        aria-label={`Show the CQL this is about, line${span.includes("-") ? "s" : ""} ${span}`}
        title={`Show the CQL this is about (line${span.includes("-") ? "s" : ""} ${span})`}
        onClick={(e) => {
          e.stopPropagation();
          setLines(lines === span ? null : span);
        }}>
        {lineChip(span)}
      </button>
    );
  }, [lines]);
  return { cite, lines };
}

/** SPEC-NARRATIVE-DEVICES — the device blocks under a prose field.
 *
 *  Include and Exclude are two lists, never one paragraph alternating between them, because two
 *  blocks show a reader there are two decisions (the include and exclude convention of published measure
 *  specifications, explorer/docs/narrative-tags.md section 6). A table is the most checkable device there is: six rows can be diffed against the ELM
 *  literal and fail loudly when a seventh is added, where the same claim as a sentence can be checked
 *  against nothing. `checkAgainst` states what the rows must match so that diff can be written. */
function Devices({ blocks, cite, metrics = null, reads }: {
  blocks?: SpecBlock[]; cite: (span?: string) => ReactNode;
  /** SPEC-METRIC-REF / SPEC-READ-REF — an ITEM carries segments, so a device block resolves
   *  references exactly as the paragraph above it does. Defaulted only so a caller with nothing to
   *  resolve against need not say so: every caller in this file passes them, including `OverviewBody`,
   *  whose fields cite the measurement period (`SPEC-PARAMETER-REF`). Overview devices cite the
   *  measurement period too, so they are not exempt from resolution. */
  metrics?: MetricSet | null; reads?: ReadLens;
}) {
  if (!blocks?.length) return null;
  return (
    <>
      {blocks.map((b, i) => b.block === "paragraph" ? (
        // SPEC-NARRATIVE-NOTATION — a paragraph after the lead keeps its place among the blocks.
        <p key={i} className="mw-narr-para">
          <Segments segments={b.segments} metrics={metrics} reads={reads} cite={cite} />
        </p>
      ) : b.block === "code" ? (
        <pre key={i} className="mw-narr-code"><code>{b.text}</code></pre>
      ) : b.block === "list" ? (
        <div key={i} className={`mw-dev-list ${b.kind}`}>
          {(b.title || b.quantifier) && <span className="mw-narr-label">{b.title ?? listLabel(b)}</span>}
          <ul>
            {b.items.map((item, j) => (
              <li key={j}>
                {item.segments
                  ? <Segments segments={item.segments} metrics={metrics} reads={reads} cite={cite} />
                  : <MarkdownInline text={item.text} />}
                {cite(item.sourceSpan)}
              </li>
            ))}
          </ul>
        </div>
      ) : (
        /* `checkAgainst` is AUTHORING metadata, not reader content. It names what the rows must match
           so a lint can diff them against the ELM, and rendering it produced "checked against the ELM
           code literal on line 9" under a clinical table — a sentence about our build process, in a
           document for a clinician, using two words the voice bans outright. The attribute stays (it
           is the checkable contract, and the citation on each row is the reader-facing half of it);
           it rides on the table's tooltip instead of occupying a line. */
        <div key={i} className="mw-dev-table"
          title={b.checkAgainst ? `These rows must match ${b.checkAgainst}` : undefined}>
          {b.title && <span className="mw-narr-label">{b.title}</span>}
          <div className="mw-dev-tablewrap">
            <table className="mw-narr-table">
              <thead><tr>{b.columns.map((c) => <th key={c}>{c}</th>)}</tr></thead>
              <tbody>
                {b.rows.map((row, j) => (
                  <tr key={j}>
                    {row.map((cell, k) => (
                      <td key={k} className={k === 0 ? "mono" : undefined}>
                        {cell}{k === row.length - 1 && cite(b.rowSpans?.[j] ?? undefined)}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ))}
    </>
  );
}

/** SPEC-NARRATIVE-NOTATION — the label a list marker states: the list's kind and its quantifier, in the
 *  reader's words. Both come from the marker the author wrote (`{include all}`), never from the wording of
 *  the sentence above the list. */
export function listLabel(b: Pick<SpecListBlock, "kind" | "quantifier">): string {
  const q = b.quantifier === "all" ? "all of these" : b.quantifier === "any" ? "any one of these" : null;
  if (b.kind === "include") return q ? `Include: ${q}` : "Include";
  if (b.kind === "exclude") return q ? `Exclude: ${q}` : "Exclude";
  return q ? q[0]!.toUpperCase() + q.slice(1) : "";
}

/** APP-NARRATIVE-PROVENANCE — a run of adjacent prose sharing one provenance (`proseRuns`).
 *
 *  Authored prose is not wrapped in a box — the class is a STYLING HOOK ONLY (`display: contents`), so the
 *  author's words are set in fuller ink without a container that would put a second structure into the
 *  reading column. The page shows nothing but authored prose (`DOC-EXPLAIN-REMOVE`), so there is no other
 *  run to mark. */
function NarratedRun({ run, children }: { run: RunProvenance; children: ReactNode }) {
  if (run.provenance !== "authored") {
    throw new Error(`prose with provenance "${run.provenance}" reached the page; only authored prose is shown`);
  }
  return <div className="mw-narr-authored">{children}</div>;
}

/** All `NarratedRun` needs: the provenance the block asserts and how the prose was produced. A
 *  `ProseRun` satisfies it, and so does a single `SpecProse` — a lone field is a run of one, and
 *  saying so in the type is cheaper than wrapping it in an array to get one back. */
type RunProvenance = Pick<SpecProse, "provenance" | "method">;

/** The wire's `NarratedText` as the document's `SpecProse`. The overlay may legitimately carry
 *  `authored` prose (a measure we own, whose tags were already accepted), so provenance is read, not
 *  assumed. */
function toProse(t: NarratedText): SpecProse {
  return {
    text: t.text,
    provenance: t.provenance === "authored" ? "authored" : "narrated",
    method: t.method,
    sourceTag: t.sourceTag,
  };
}

/** SPEC-REF-LENS — the open state every reference in the document shares. ONE state, opened by a PRESS.
 *
 *  HOVER DOES NOT OPEN IT. Hover shows that the name is a LINK — that is the whole job of a hover, and
 *  it is the underline's to do. A lens that also opened on hover makes two gestures compete for one
 *  word: it appears over the sentence a reader is still reading, it fights the browser's own tooltip,
 *  and it forces the box to stay small and untouchable so it can be dismissed by moving away. Opening
 *  on the press alone is what lets the lens be a real surface — big enough to read, with controls that
 *  can be pressed.
 *
 *  WHY THE PRESS DOES NOT JUMP. Following a reference is the expensive gesture — it moves the reader
 *  off the criterion they are reviewing AND moves the selection that scopes the inspector
 *  (`APP-INSPECTOR`) — and a single press buys it, so a reader who only wants to know
 *  what a name MEANS pays for a trip they did not ask for. Both verbs are controls in the lens's own
 *  header (`LensActions`). This is also the only thing that works on TOUCH, where there is no hover to
 *  open anything with.
 *
 *  Keyboard needs no special case — the trigger is a `button`, so Enter and Space are the same press a
 *  mouse makes, and the lens follows the trigger in DOM order, so Tab lands in its controls next.
 *
 *  DISMISSAL IS THE APP'S ONE POPOVER CONTRACT (`design-system.md` section 6): Escape, or a press
 *  outside. The listeners are bound ONLY while open — a document listener per reference would be
 *  hundreds of them on a page of CQL, for a state at most one of them is in. */
/** SPEC-REF-LENS — the gap the lens keeps from the viewport's edges, and from its own anchor. */
const LENS_EDGE_PAD = 12;
const LENS_GAP = 6;

/** SPEC-REF-LENS — the ONE host every lens in the document renders into, created on first use.
 *
 *  WHY THE LENS RENDERS INTO THE BODY. Being `position: absolute` inside its anchor would put it inside
 *  `.mw-doc` — a SCROLLPORT — and nothing escapes an ancestor's clip. A left-clamp keeps the box inside
 *  the reading column, but it handles only the HORIZONTAL axis. The lens holds the inspector's three
 *  tabs — several hundred pixels tall — so the vertical case is not theoretical: a reference pressed low
 *  would open a box whose lower half is below the scrollport, and reaching it means scrolling the document
 *  the lens exists to avoid. Rendering into the body means the box is clipped by nothing, is free to be
 *  wider than the column, and is placed by measurement in BOTH axes. No clamp is needed.
 *
 *  IT CARRIES `mw`, AND THAT IS LOAD-BEARING RATHER THAN COSMETIC. The workspace's `.mw button` reset is
 *  (0,1,1) and every rule written against it is `.mw`-qualified to (0,2,1) — including the lens's own
 *  action corner, which `refLens.test.tsx` guards. A host outside `.mw` would drop the reset AND the rules
 *  that out-specify it at the same time, so every control in the lens would fall back to the browser's own
 *  button chrome. The class is what makes leaving the document's tree invisible to the cascade. */
let lensHost: HTMLElement | null = null;
function lensLayer(): HTMLElement {
  if (lensHost?.isConnected) return lensHost;
  lensHost = document.createElement("div");
  lensHost.className = "mw mw-lens-layer";
  document.body.appendChild(lensHost);
  return lensHost;
}

/** SPEC-REF-LENS — the region a lens is allowed to occupy: the viewport, MINUS the inspector pane.
 *
 *  THE LENS MUST NOT COVER THE INSPECTOR, and this is the substantive half of the placement. The box is 640px wide and the pane floors at 300px on the right of the screen, so clamping
 *  only to the viewport would put the lens squarely on top of the pane for any reference in the right half of a
 *  line — which is most of them. That is bad in two compounding ways. It hides the pinned reading the lens
 *  is there to be compared AGAINST; and because the lens renders the pane's own markup in the pane's
 *  own material (`--panel` on `--panel`, a separation problem `design-system.md` section 6 already tracks),
 *  a lens sitting over the pane is visually indistinguishable from the pane itself — it would be reported as the
 *  lens and the pane sharing one tab state, which they do not.
 *
 *  MEASURED, NOT ASSUMED: `--wb-w` is a `clamp()` over `vw` with two media queries and three pane states,
 *  so the only honest way to know where the pane starts is to ask it. With no pane on screen the field is
 *  the whole viewport, which is the same expression rather than a second path. */
function lensField(): { left: number; right: number; top: number; bottom: number } {
  const pane = document.querySelector(".mw-workbench")?.getBoundingClientRect();
  return {
    left: LENS_EDGE_PAD,
    // The RAIL counts too: collapsed, the pane is 44px of this pane's own tab glyphs, and covering those
    // is the same mistake in miniature.
    right: Math.min(window.innerWidth, pane?.left ?? Infinity) - LENS_EDGE_PAD,
    top: LENS_EDGE_PAD,
    bottom: window.innerHeight - LENS_EDGE_PAD,
  };
}

/** SPEC-REF-LENS — where a lens of `w`×`h` goes for an anchor at `a`, inside `field`.
 *
 *  BELOW THE ANCHOR BY PREFERENCE, ABOVE IT WHEN THERE IS MORE ROOM THERE — the reading order a reader
 *  expects, with one flip rather than a cascade of special cases. Both axes then CLAMP into the field,
 *  which is what makes the box reachable for an anchor in the last line of a long page or the last word of
 *  a wide one.
 *
 *  A FIELD NARROWER THAN THE BOX degrades to the field's left edge and overhangs rather than being pushed
 *  off-screen: on a window too small to hold the reading column and a 640px lens side by side, covering
 *  part of the pane is the lesser loss and the header — the identity and both verbs — stays put. Exported
 *  for its own test: the arithmetic is the whole behaviour, and asserting it through a rendered popover
 *  means asserting jsdom's layout instead. */
export function lensPlacement(a: { top: number; bottom: number; left: number }, w: number, h: number,
  field: { left: number; right: number; top: number; bottom: number }): { left: number; top: number } {
  const roomBelow = field.bottom - a.bottom - LENS_GAP;
  const roomAbove = a.top - field.top - LENS_GAP;
  const top = roomBelow >= h || roomBelow >= roomAbove ? a.bottom + LENS_GAP : a.top - LENS_GAP - h;
  const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(v, hi));
  return {
    left: clamp(a.left, field.left, field.right - w),
    top: clamp(top, field.top, field.bottom - h),
  };
}

function useRefLens() {
  const [open, setOpen] = useState(false);
  const wrap = useRef<HTMLSpanElement | null>(null);
  const lens = useRef<HTMLDivElement | null>(null);
  /** The measured viewport placement. Null until the box has been laid out once — it renders `hidden`
   *  until then rather than at the wrong coordinates, because a box that appears at the top-left and jumps
   *  is worse than one that appears a frame later where it belongs. */
  const [at, setAt] = useState<{ left: number; top: number } | null>(null);

  /* Measured in a LAYOUT effect so the placement is applied before paint. It re-runs on scroll and on
     resize because the box is `fixed`: its anchor moves with the document while it does not, and a lens
     that stayed put while the sentence it explains scrolled away would be pointing at nothing. Scroll is
     captured, since the scrolling element is `.mw-doc` rather than the window. */
  useLayoutEffect(() => {
    if (!open) return;
    const place = () => {
      const anchor = wrap.current, box = lens.current;
      if (!anchor || !box) return;
      setAt(lensPlacement(anchor.getBoundingClientRect(), box.offsetWidth, box.offsetHeight,
        lensField()));
    };
    place();
    window.addEventListener("scroll", place, true);
    window.addEventListener("resize", place);
    return () => {
      window.removeEventListener("scroll", place, true);
      window.removeEventListener("resize", place);
    };
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") setOpen(false); };
    // THE LENS IS NOT INSIDE ITS ANCHOR, so "outside" has two parts: a press in the box itself must
    // not dismiss it (its tabs and its verbs are controls), and neither must a press on the trigger, which
    // toggles. Testing the anchor alone — which is enough only while the box is a descendant of it — would
    // close the lens on the first tab a reader clicks.
    const onDown = (e: Event) => {
      const t = e.target as Node;
      if (!wrap.current?.contains(t) && !lens.current?.contains(t)) setOpen(false);
    };
    document.addEventListener("keydown", onKey);
    document.addEventListener("pointerdown", onDown);
    return () => {
      document.removeEventListener("keydown", onKey);
      document.removeEventListener("pointerdown", onDown);
    };
  }, [open]);

  return {
    open,
    wrap,
    /** The LENS BOX's own props — spread onto `.mw-reflens` by every lens, so there is one popover
     *  placement AND one containment in the document rather than one per kind of reference. */
    lens: {
      ref: lens,
      style: { left: at?.left ?? 0, top: at?.top ?? 0, visibility: at ? undefined : ("hidden" as const) },
      /* THE LENS IS A PORTAL, AND REACT BUBBLES EVENTS THROUGH THE REACT TREE RATHER THAN THE DOM TREE.
         So a click inside this box — which is on `document.body` in the DOM — still travels up through the
         reference that opened it and into whatever contains that reference. What contains it is a define
         SECTION, whose `onClick` selects, and selection TOGGLES (`selectInSpec`): pinning `Initial
         Population`, opening a lens on a reference inside it and pressing a tab therefore re-fired the
         section's own select and turned the pin OFF, leaving the pane on "Whole document". Reported
         2026-08-08 as the lens and the pane sharing a tab state; the tabs were never shared, the pin was
         being cleared underneath.
         STOPPED HERE, AT THE BOUNDARY, rather than on each control inside. The hand-written ones
         (`trigger`, `LensActions`) already stop it individually, which worked only for as long as every
         control in the lens was written here — `InspectorScope`'s tab strip is the pane's, and it must not
         grow lens-specific event handling for a problem the pane does not have. One stop at the box is
         also what makes this hold for the NEXT thing put inside a lens. */
      onClick: (e: MouseEvent) => e.stopPropagation(),
    },
    /** Renders the box into the shared `.mw` host (see `lensLayer`). */
    portal: (node: ReactNode) => createPortal(node, lensLayer()),
    /** The TRIGGER's own props. The press opens, and pressing again closes, so the gesture that opened
     *  it also dismisses it. NO focus handler: focus is not a request to see the lens, and opening a
     *  popover under every Tab stop would make tabbing through a CQL block unusable. */
    trigger: {
      onClick: (e: MouseEvent) => { e.stopPropagation(); setOpen((v) => !v); },
      "aria-haspopup": "dialog" as const,
      "aria-expanded": open,
    },
    close: () => setOpen(false),
  };
}

/** SPEC-REF-LENS — the lens's two verbs, in its header's top-right corner.
 *
 *  ICONS, NOT LABELLED CHIPS. They sit on the title row rather than in a footer tray, which is the
 *  window-control position every reader already knows: the actions ON this box, in the corner of the box,
 *  out of the way of the facts. Two words of button text under a four-line lens read as the lens's
 *  content rather than as its chrome — and at this size chrome that competes with content is what makes
 *  a popover feel like a page.
 *
 *  TWO VERBS, because a reference asks two questions that cost different amounts. **Open** goes to the
 *  reference's own section — the expensive answer, asked for by name. **Pin** scopes the right pane
 *  (`APP-INSPECTOR`) WITHOUT moving the reader, which is the whole reason for asking from inside a
 *  criterion rather than leaving it.
 *
 *  PIN IS A TOGGLE AND SAYS SO. Selection is ONE value, persisted to `?open=`, and it doubles as the
 *  document's you-are-here mark — so this cannot "add" a scope, and an action that silently replaced the
 *  reader's place-marker is exactly the confusion this design exists to avoid. It carries
 *  `aria-pressed`, which reports whether the pane is scoped to it.
 *
 *  BOTH DISMISS. Pressing either is a decision, and once taken the lens has nothing
 *  left to say: Open moves the reader, and Pin hands the subject to the inspector, which is the
 *  surface showing it. A popover left open over the answer it just delegated is litter in both cases.
 *  The toggle is still reachable by reopening the lens. Keeping a panel open on top of the pane it just
 *  populated would hide the very thing it was asked for.
 *
 *  An icon-only control is NAMED (`aria-label` + `title`) — the glyphs are conventional, not
 *  self-explanatory, and a verb nobody can read is not a verb.
 *
 *  THE CORNER HOLDS A PAIR OF VERBS. Two icons are a pair a reader takes in at a glance; three are
 *  a toolbar. A lens whose chrome has to be read is the "popover that feels like a page" this design
 *  rejects. Genie reaches this reference through the inspector: pinning it makes it the Genie panel's define
 *  (`APP-GENIE-PANEL`), so the reader pins, then asks. One entry point per surface; the lens's is the pane. */
function LensActions({ sel, selected, onNavigate, onSelect, onDone }: {
  sel: Selection; selected: boolean;
  onNavigate: (sel: Selection) => void; onSelect: (sel: Selection) => void;
  onDone: () => void;
}) {
  return (
    <span className="mw-reflens-acts">
      <button aria-label="Open this section" title="Open this section"
        onClick={(e) => { e.stopPropagation(); onDone(); onNavigate(sel); }}>
        <OpenRef size={13} aria-hidden="true" />
      </button>
      <button aria-pressed={selected}
        aria-label="Pin to the inspector" title="Pin to the inspector"
        onClick={(e) => { e.stopPropagation(); onDone(); onSelect(sel); }}>
        <Pin size={13} aria-hidden="true" />
      </button>
      {/* NO GENIE VERB. See the header note: the corner is a PAIR. */}
    </span>
  );
}

/** SPEC-REF-LENS — the lens box: an identity line with the two verbs, over the INSPECTOR's own body.
 *
 *  THE LENS SHOWS THE INSPECTOR. The point is what a reader does NOT have to spend to use it.
 *  Pin moves the selection, which is also the document's you-are-here mark. A lens that opens
 *  inside a criterion exists precisely so reading it does not move the reader. Here it does both:
 *  opens the answer and persists it to the pane.
 *
 *  IT IS THE SAME COMPONENT, NOT A MATCHING ONE (`InspectorScope`). Pinned and popped are one
 *  rendering of one payload, so the two surfaces cannot report different figures for one name.
 *
 *  WHAT THE HEADER KEEPS IS IDENTITY AND VERBS. The library, return type, metric and eliminated
 *  note are not in it — every one is what the Details tab leads with. The same figure rendered by
 *  two components in one box is the drift `APP-SPEC-MODEL` forbids. `InspectorIdentity` is the
 *  pane's own scope line, so a population reads `pop` in both.
 *
 *  PIN STILL MEANS WHAT IT SAYS. It does not buy the answer — the lens already has it — it
 *  makes the scope PERSIST past dismissal. Both verbs still dismiss (`LensActions`). */
function RefLensBox({ pop, label, ctx, entry, read, sel, selected, onSelect }: {
  pop: ReturnType<typeof useRefLens>;
  /** The dialog's accessible name — the define's name, or the read's resource type. */
  label: string;
  ctx: InspectorContext;
  entry: SpecEntry | null;
  read: SpecRetrieve | null;
  sel: Selection;
  selected: boolean;
  onSelect: (sel: Selection) => void;
}) {
  // Mounted with the lens, so a freshly opened one starts on Details rather than on whichever tab the last
  // reference happened to leave open — the tab is a fact about this reading, not about the document.
  const { tab, setTab } = useInspectorTab();
  return pop.portal(
    <div className="mw-reflens" {...pop.lens} role="dialog" aria-label={label}>
      <div className="mw-reflens-head">
        <InspectorIdentity entry={entry} read={read} onNavigate={ctx.onNavigate} />
        <LensActions sel={sel} selected={selected}
          onNavigate={ctx.onNavigate} onSelect={onSelect} onDone={pop.close} />
      </div>
      <InspectorScope ctx={ctx} entry={entry} read={read} tab={tab} onTab={setTab} />
    </div>,
  );
}

/** SPEC-REF-LENS — a reference to another define: read the inspector on it without leaving, or go to it.
 *
 *  What the define IS and what it PRODUCED is usually the whole question ("how many patients had an
 *  encounter"), and answering it in place is what keeps a reader in the criterion they are
 *  actually reviewing. The answer is the inspector's own three tabs rather than a summary
 *  of them (`RefLensBox`), so the reader does not trade their place for the distribution. Going there is
 *  still a labelled action rather than the cost of asking (`useRefLens`).
 *
 *  Everything the header states is DERIVED, so it is identical in either Explain state; the tab body is
 *  data about an evaluation and states its own provenance (`APP-NO-UI-MOCK`). */
export function DefineLink({ entry, ctx, selected, onSelect, className, children }: {
  entry: SpecEntry; ctx: InspectorContext; selected: boolean;
  onSelect: (sel: Selection) => void;
  className?: string; children?: ReactNode;
}) {
  const pop = useRefLens();
  return (
    <span className="mw-reflens-wrap" ref={pop.wrap}>
      {/* NO `title` — the lens is this reference's tooltip, and a native one would paint the browser's
          own box over it. It does not say "Go to {name}": the press opens the lens and does not navigate. The button's text names it, so nothing is lost for a screen reader. */}
      <button className={className} {...pop.trigger}>
        {children ?? entry.name}
      </button>
      {pop.open && (
        <RefLensBox pop={pop} label={entry.name} ctx={ctx} entry={entry} read={null}
          sel={{ kind: "define", name: entry.name }} selected={selected} onSelect={onSelect} />
      )}
    </span>
  );
}

/** The anchor for one resource's group of reads, so the nav can scroll into the section. */
function dataReqTypeId(type: string): string {
  return `mw-dr-${type.toLowerCase()}`;
}

/** SPEC-DATA-REQUIREMENTS — one read, expandable to what filters it and who asks for it.
 *
 *  RESOURCE IS THE PARENT because that is the shape of the question. A reader arrives asking "what
 *  does this measure take from Condition?" — not "which value sets exist" — and the profile and the
 *  filter are how one Condition read differs from another. Collapsed, the row is the answer; expanded,
 *  it is the evidence.
 *
 *  THE CALL SITES ARE THE POINT. A data requirement that cannot be traced to the logic that asked for
 *  it is a fact with no owner: a reader who disputes a row has nowhere to go. Each site links to its
 *  define and carries the span of the clause within it, so following one lands on the retrieve itself.
 *
 *  `mustSupport` is stated only when the published resource carried it. Some ingested library copies
 *  do not, and an empty list is not the same claim as "the logic touches nothing". */
function RetrieveRow({ retrieve, reads, selected, onSelect }: {
  retrieve: SpecRetrieve;
  /** SPEC-DEFINE-REF — the call sites are define references, so they resolve through the same bundle
   *  every other reference in the document resolves through. */
  reads: ReadLens;
  /** SPEC-NAV-COMPOSITION — a read is SELECTABLE, like a define: it is the leaf both nav arrangements
   *  bottom out at, so the thread from a nav row to the document has to reach it. Same three marks
   *  selection carries everywhere — the margin bar is the one that reads at a glance. */
  selected: boolean; onSelect: (sel: Selection) => void;
}) {
  const [opened, setOpen] = useState(false);
  // SPEC-EXPORT-PDF — a printed page opens every read.
  const printing = usePrinting();
  const open = opened || printing;
  const filter = retrieve.valueSet ?? retrieve.code;
  return (
    <div className={"mw-dreq-row" + (selected ? " selected" : "")} role="listitem"
      data-crit-name={selectionToken({ kind: "retrieve", key: retrieve.key })}
      onClick={() => onSelect({ kind: "retrieve", key: retrieve.key })} aria-selected={selected}>
      {/* The head TOGGLES and lets the click through to the row, which SELECTS. Two effects from one
          press is right here and wrong in the nav's tree: there, the twisty and the row are separate
          targets because collapsing a population must not move the document. This row IS the thing
          being selected — a reader opening it to read its evidence has, by opening it, told the pane
          which read they are looking at, and swallowing that would leave the workbench scoped to whatever was
          selected before. */}
      <button className="mw-dreq-head" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
        <ChevronDown size={12} className={"mw-collapse-chevron" + (open ? "" : " collapsed")} aria-hidden="true" />
        <span className="mw-spec-kind rd">rd</span>
        {/* NO resource type here: the heading above the group states it, and repeating it on every
            row under `Condition` is the noise that grouping exists to remove. */}
        {filter
          ? <span className="fl"><span className="op">{retrieve.codeProperty ?? "code"} in</span> {filter}</span>
          : <span className="fl unfiltered">every record</span>}
        <span className="ct">{retrieve.usedBy.length === 1 ? "1 use" : `${retrieve.usedBy.length} uses`}</span>
      </button>
      {open && (
        <div className="mw-dreq-body">
          {/* NO PROFILE ROW. `templateId` gives one, and it is derived and kept on the model, but it
              is not shown until we are confident it means what it appears to — a profile a reader
              trusts and acts on is worse than one they never saw if it is wrong. */}
          <dl className="mw-dreq-facts">
            <dt>Elements read</dt>
            <dd className="mono">
              {retrieve.mustSupport.length
                ? retrieve.mustSupport.join(", ")
                : <span className="mw-dreq-none">not published for this library</span>}
            </dd>
            <dt>Read by</dt>
            {/* SPEC-DEFINE-REF / SPEC-REF-LENS — a call site is a define reference like any other, so it
                is `DefineLink` under the one inline mark, not a second way to reach a define. NO `title`:
                the lens already leads with the library this name lives in, and a native tooltip would
                paint the browser's own box over it. */}
            <dd>
              {retrieve.usedBy.map((site, i) => (
                <span key={`${site.library}::${site.define}::${i}`}>
                  {i > 0 && ", "}
                  <DefineName name={site.define} reads={reads} />
                  {site.span && <span className="mw-dreq-span"> line {site.span}</span>}
                </span>
              ))}
            </dd>
          </dl>
        </div>
      )}
    </div>
  );
}

/** SPEC-RETRIEVE-LENS / SPEC-REF-LENS — a retrieve token in the CQL, and the lens over what it reads.
 *
 *  ONE GESTURE VOCABULARY WITH `DefineLink`, deliberately: hover previews, a press pins, and the pinned
 *  tray holds both verbs. A retrieve token and a define token are two references in one code block, and
 *  making them answer the same press differently is a second vocabulary for one job.
 *
 *  Its verbs land on the READ (`SPEC-NAV-COMPOSITION`), never on the section: `Jump to section` scrolls to
 *  the retrieve's own row and selects it, which is what a link naming a specific binding owes the reader.
 *  Scrolling to the Data requirements section and selecting nothing would leave
 *  them at the top of a list of ten Condition reads with no mark on the one they pressed.
 *
 *  The token keeps its plain syntax colour. A retrieve is not a reference to prose, and colouring it like
 *  a define reference would promise more to read than there is. */
function RetrieveLink({ token, retrieve, ctx, selected, onSelect }: {
  token: string; retrieve: SpecRetrieve; ctx: InspectorContext; selected: boolean;
  onSelect: (sel: Selection) => void;
}) {
  const pop = useRefLens();
  return (
    <span className="mw-reflens-wrap" ref={pop.wrap}>
      {/* NO `title` — the lens is the tooltip (see `DefineLink`), and it already leads with the type. */}
      <button className="cql-link rd" {...pop.trigger}>
        {token}
      </button>
      {pop.open && (
        <RefLensBox pop={pop} label={retrieve.type} ctx={ctx} entry={null} read={retrieve}
          sel={{ kind: "retrieve", key: retrieve.key }} selected={selected} onSelect={onSelect} />
      )}
    </span>
  );
}

/** What the lens can say about a referenced define — all of it derived. */
interface RefLens {
  library: string;
  kind: SpecEntry["kind"];
  metric: SpecMetric | null;
  returns: string | null;
  eliminated: boolean;
  /** SPEC-METRIC-REF — the same set the section renders from, so the lens cannot show a different
   *  figure from the heading it is a preview of. */
  metrics: MetricSet | null;
}

/** SPEC-CQL-VIEW — the define's own CQL, cited and followable.
 *
 *  The Composition tab is not here: the dependency index is not a peer view. It is complete only for
 *  defines that reference other defines, so it would go empty on exactly the logic that needs explaining,
 *  and a reader has no way to know which case they are in. Plain language answers what the logic means;
 *  the CQL answers what it does; the data answers what it counted. A fourth layer between them would help
 *  where help is least needed.
 *
 *  The language label sits INSIDE the block, top-right, the way a fenced code block is labelled
 *  everywhere else a reader meets one. A tab above the block would be a heading for
 *  a section of one, and it would read as structure the document does not have. */
function CqlPane({ entry, link, cites, hasProse }: {
  entry: SpecEntry; link: CqlLinker; cites: ReturnType<typeof useCitations>;
  /** SPEC-NARRATIVE-TAGS — the section carries the author's own prose above this block. */
  hasProse: boolean;
}) {
  // SPEC-CQL-VIEW — CLOSED WHEN THE SECTION HAS PROSE, OPEN WHEN IT HAS NONE.
  //
  // The document is a CLINICAL specification; prose answers "what does the measure mean?", CQL
  // answers "show me the code". Open under prose, the CQL block doubled the page length and put the
  // next sentence a scroll away. A section the author left no prose on IS its CQL, so the code opens
  // rather than leaving a heading over a closed disclosure. CITATIONS OPEN IT too — clicking the line
  // number after a sentence opens the code and the highlight lands, and `open` is derived, not stored,
  // so clicking a citation does not close the block under a reader who opened it.
  //
  // The reader's own click wins, EITHER direction. `toggled` is tri-state, not boolean, so "not
  // touched" is distinguishable from "closed".
  const [toggled, setToggled] = useState<boolean | null>(null);
  // SPEC-CQL-FOLD-ALL — a press of the header's Expand or Collapse all sets this block anew, so its own toggle resets.
  const { fold, epoch } = useCqlFold();
  useEffect(() => { if (epoch) setToggled(null); }, [epoch]);
  const printing = usePrinting();
  // SPEC-INLINE-ANCHOR — following a citation brings the marked lines into view, so the trace lands in front
  // of the reader instead of below the fold.
  const blockRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (cites.lines) blockRef.current?.scrollIntoView?.({ block: "nearest", behavior: "smooth" });
  }, [cites.lines]);
  const body = entry.variants[0]?.body ?? "";
  if (!body.trim()) return null;
  // SPEC-EXPORT-PDF — a printed page opens every CQL block.
  const open = cqlBlockOpen({ cited: cites.lines != null, toggled, fold, hasProse }) || printing;
  return (
    <div ref={blockRef} className={"mw-cqlblock" + (cites.lines ? " cited" : "") + (open ? " open" : "")}>
      <button className="mw-cqlblock-toggle" aria-expanded={open}
        onClick={(e) => { e.stopPropagation(); setToggled(!open); }}>
        <ChevronDown size={12} className={"mw-collapse-chevron" + (open ? "" : " collapsed")}
          aria-hidden="true" />
        {/* ONE LABEL. It read `CQL  Show the logic` — a mono tag and a sentence fragment naming the same
            thing twice. `Show CQL` is the noun and the verb in two words. */}
        <span className="hint">{open ? "Hide CQL" : "Show CQL"}</span>
      </button>
      {open && <CqlCode source={body} link={link} highlight={cites.lines} />}
    </div>
  );
}

/** SPEC-ATTRITION — the criterion's figure, stated as what it DID rather than as a count.
 *
 *  A criterion is a filter, so the number that reads as a criterion is the one beside its base:
 *  `10,318 → 8,204 · 79%`. The count alone makes the reader find the denominator themselves and do the
 *  subtraction, which on a page of forty criteria nobody does.
 *
 *  THE DELTA IS NEUTRAL INK, NOT `crit`. Narrowing is not a failure state, and the semantic hues are
 *  reserved for real state (`design-system.md` section 2). The one exception is a criterion that
 *  REMOVES — an exclusion — which is the exclusion role the funnel already draws in `crit`.
 *
 *  WITH NO FIGURE IT RENDERS NOTHING. There is no "not computed" pill: `SPEC-SAMPLE-METRIC`'s own
 *  argument is that "a specification full of not computed cannot be reviewed as a document", and that
 *  is exactly what a per-element absence marker produces — three or four words of chrome beside every
 *  clinical claim, forty times a page. The compute pill states the data state once, in the toolbar. */
function Metric({ metric, metrics, library }: {
  metric: SpecMetric; metrics: MetricSet | null; library: string;
}) {
  const figure = resolveMetric(metrics, metric, library);
  if (!figure) return null;
  const grain = metric.elementGrain ? metric.elementGrain.toLowerCase() + "s" : null;
  return (
    <span className={"mw-el-metric" + (figure.removes ? " removes" : "")}
      title={metricTitle(figure, metric.countOf)}>
      {figure.share != null && (
        <i className="mw-el-bar" aria-hidden="true">
          <i style={{ width: `${Math.min(figure.share * 100, 100)}%` }} />
        </i>
      )}
      {/* The base as the "from" side of the arrow. Omitted where the base IS this figure — a Denominator
          equal to its Initial Population would otherwise read "10,318 → 10,318". */}
      {figure.base && figure.base.subjects !== figure.subjects && !figure.removes && (
        <span className="from tnum">{figure.base.subjects.toLocaleString()}<span className="arrow">→</span></span>
      )}
      <b className="tnum">{figure.subjects.toLocaleString()}</b>
      <span className="unit">{metric.subjectUnit}</span>
      {/* SPEC-POPULATION-CASCADE — the counted figure leads and the share is of it; MET, the define
          true across every evaluated patient, sits beside it so a reader can see what the cascade
          left out. */}
      <span className="unit">{figure.removes ? "removed" : "counted"}</span>
      <span className="second tnum">· {figure.met.toLocaleString()} met</span>
      {figure.elements != null && grain && (
        <span className="second tnum">· {figure.elements.toLocaleString()} {grain}</span>
      )}
      {figure.share != null && <span className="share tnum">· {formatShare(figure.share)}</span>}
    </span>
  );
}

/** APP-STYLE-GUIDE — a CARD WITH A TITLE, for a section that holds more than one.
 *
 *  A GROUND EYEBROW names a section (UPPERCASE); a CARD TITLE names a card (SENTENCE CASE).
 *  Case is the whole difference — eyebrow sits on canvas with no fill or rule; title sits on a
 *  bled, ruled header inside the card. Same step, ink, family; different case, different register.
 *  A LIBRARY's card title is mono (`.mw-defs-lib-title`): the string is an identifier. Sentence
 *  case is what they have in common. NOT COLLAPSIBLE, unlike a library card. These hold a table
 *  or list; the section above already collapses. A caret per card is chrome for a fold nobody needs. */
function SpecCard({ title, id, children }: { title: string; id?: string; children: ReactNode }) {
  const [shut, setCollapsed] = useState(false);
  // SPEC-EXPORT-PDF — a printed page opens every card.
  const printing = usePrinting();
  const collapsed = shut && !printing;
  return (
    <div className={"mw-spec-card" + (collapsed ? " collapsed" : "")}>
      {/* APP-SPEC-COLLAPSE — the header IS the control, the same idiom as a library card's and a
          section's: a caret in the gutter that rotates, the title's own type, and no resting affordance.
          EVERY titled card folds, not only the ones asked for. Retrieves and Value sets are the two named,
          and their peers — Parameters, Codes and concepts, Overview — are the same object holding the same
          kind of content; a fold that worked on one table and not the one beside it would read as a bug. */}
      <div className="mw-spec-card-head">
        <button className="mw-spec-card-toggle" aria-expanded={!collapsed}
          onClick={() => setCollapsed((v) => !v)}>
          <ChevronDown size={13} className={"mw-collapse-chevron" + (collapsed ? " collapsed" : "")}
            aria-hidden="true" />
          {/* THE ANCHOR rides the title, and the header renders open or shut, so a folded card is still a
              scroll target for the nav. */}
          <span className="mw-spec-card-title" id={id}>{title}</span>
        </button>
      </div>
      {!collapsed && children}
    </div>
  );
}

// APP-SPEC-COLLAPSE — a top-level spec section: a GROUND EYEBROW naming it, a caret marking state, and
// a card holding its content. Collapse/Expand-all lives in the article header and drives every section.
function SpecSection({ id, title, className, collapsed: shut, onToggle, cards, children }: {
  id: SectionKey; title: string; className?: string; collapsed: boolean;
  onToggle: (k: SectionKey) => void;
  /** APP-STYLE-GUIDE — the section's children ARE cards, so it gets no card body of its own. A card
      inside a card is the "out-ranks its parent" trap in reverse: two nested containments, and the inner one
      wins for being nearer the content. Used by Libraries, where each library is its own card. */
  cards?: boolean;
  children: ReactNode;
}) {
  // SPEC-EXPORT-PDF — a printed page opens every section.
  const printing = usePrinting();
  const collapsed = shut && !printing;
  return (
    <section id={`mw-sec-${id}`}
      className={"mw-spec-sec" + (className ? " " + className : "") + (collapsed ? " collapsed" : "")}>
      {/* THE GROUND EYEBROW — the section's name, on the canvas, introducing the card below it. It sits
          outside that card, because a library is a card with its own header, and "LIBRARIES" and
          `ExampleMeasure` would otherwise be the same object at two depths.
          One rule covers both shapes: a ground eyebrow names the GROUP, and a card header names a CARD
          when a group holds more than one. */}
      <button className="mw-spec-sec-head" onClick={() => onToggle(id)} aria-expanded={!collapsed}>
        <ChevronDown className="mw-spec-caret" size={13} aria-hidden="true" />
        <span className="mw-spec-sec-title">{title}</span>
      </button>
      {!collapsed && (cards ? children : <div className="mw-spec-sec-body">{children}</div>)}
    </section>
  );
}

// APP-SPEC-CELLS — a criterion section behaves like a NOTEBOOK CELL. Hovering marks it in the left
// margin with a faint hairline bar (the candidate) and reveals a floating action bar. Selecting (click, or the nav) turns that same bar accent — one mark, two colours,
// and nothing paints behind the prose (APP-LOGIC-VIEW). The chrome is absolutely positioned so it never
// reflows the reading column (APP-STABLE-LAYOUT). Copy / Run / Focus are wired; the Genie verb is
// present-but-disabled while the bar is hidden. The Genie panel takes the selected define as its context
// (`APP-GENIE-PANEL`).
function SpecCell({ entry, kind, extra, selected, onSelect, onRunCell, defineResults, children }: {
  entry: SpecEntry; kind: "pop" | "def"; extra?: string;
  selected: boolean; onSelect: (sel: Selection) => void; onRunCell: (name: string) => void;
  /** Per-subject values for THIS define, extracted from the run results. */
  defineResults?: { subject: string; value: unknown }[] | null;
  children: ReactNode;
}) {
  const name = entry.name;
  const base = kind === "pop" ? "mw-spec-pop" : "mw-spec-def";
  const stop = (fn: () => void) => (e: MouseEvent) => { e.stopPropagation(); fn(); };
  // Copy the WHOLE entry — every declaration of the name, so an overload group copies as the group.
  const copy = () => {
    void navigator.clipboard?.writeText(
      entry.variants.map((v) => `define "${name}"${v.params ? `(${v.params})` : ""}:\n  ${v.body}`.trim()).join("\n\n"),
    );
  };
  return (
    <>
      <div className={`mw-spec-cell ${base}${extra ? " " + extra : ""}${selected ? " selected" : ""}`}
        id={entry.domId} data-crit-name={name} onClick={() => onSelect({ kind: "define", name })}
        aria-selected={selected} role="listitem">
        {/* HIDDEN — see the twin bar on the define section above. Code and CSS stay; restoring is
            uncommenting.
        <div className="mw-cell-actions" role="toolbar" aria-label={`${name} actions`}>
          <button title="Run this criterion" onClick={stop(() => onRunCell(name))}><Play size={15} /></button>
          <button title="Copy CQL" onClick={stop(copy)}><Copy size={15} /></button>
          <button title="Focus" onClick={stop(() => onSelect({ kind: "define", name }))}><Focus size={15} /></button>
          <button title="Ask Genie" disabled><Genie size={15} /></button>
        </div>
        */}
        {children}
        {defineResults && defineResults.length > 0 && (
          <details className="mw-spec-viewresults" onClick={(e) => e.stopPropagation()}>
            <summary>View results ({defineResults.length} subjects)</summary>
            <DefineResultsTable rows={defineResults} defineName={name} />
          </details>
        )}
      </div>
    </>
  );
}

/** APP-SPEC-MODEL — an overload group's declarations, enumerated. A name declared many times
 *  (FHIRHelpers' `ToString`, once per FHIR type) is ONE concept in the specification, so it reads as one
 *  section; the variants are real and enumerable, so they are a table rather than 251 repeated sections.
 *  Large groups open on demand — the count is the information most readers want. */
function VariantsTable({ entry }: { entry: SpecEntry }) {
  const hasReturns = entry.variants.some((v) => v.returns);
  const table = (
    <div className="mw-spec-variants-wrap">
      <table className="mw-narr-table mw-spec-variants">
        <thead>
          <tr><th>Parameters</th>{hasReturns && <th>Returns</th>}</tr>
        </thead>
        <tbody>
          {entry.variants.map((v, i) => (
            <tr key={i}>
              <td className="mono">{v.params || "none"}</td>
              {hasReturns && <td className="mono">{v.returns ?? "—"}</td>}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
  if (entry.variants.length <= VARIANTS_INLINE_MAX) return table;
  return (
    <details className="mw-spec-viewsrc mw-spec-variants-details" onClick={(e) => e.stopPropagation()}>
      <summary>Variants ({entry.variants.length})</summary>
      {table}
    </details>
  );
}

/** Above this many declarations the variants table is a disclosure rather than always-open — a long
 *  table would otherwise dominate the reading column. */
const VARIANTS_INLINE_MAX = 8;

// ── Per-define results table (APP-DEBUG) ──────────────────────────────────
// Extract per-subject values for a single define from the run results.
function extractDefineResults(
  results: Record<string, Record<string, unknown>> | null | undefined,
  defineName: string,
): { subject: string; value: unknown }[] | null {
  if (!results) return null;
  const rows: { subject: string; value: unknown }[] = [];
  for (const [subject, defines] of Object.entries(results)) {
    if (defineName in defines) {
      rows.push({ subject, value: defines[defineName] });
    }
  }
  return rows.length > 0 ? rows : null;
}

/** APP-VALUE-READABLE — the cell's own clamp, and nothing else.
 *
 *  The reading itself is `defineValue`'s, shared with the Workbench's top-N block so one Quantity cannot
 *  read as `{"value":139,"unit":"mm[Hg]"}` on one surface and `139 mm[Hg]` on the other. Only the LENGTH
 *  is local: this cell has no `text-overflow` of its own (the table is a notebook output, not a fixed
 *  grid), so a resource summary would set the column's width for every row. The full value is on the
 *  cell's tooltip. */
const CELL_MAX = 120;
function clampCell(text: string): string {
  return text.length > CELL_MAX ? text.slice(0, CELL_MAX - 1) + "…" : text;
}

/** Short label for a subject id (same as model.ts shortLabel, duplicated to avoid a cross-import). */
function shortSubject(id: string): string {
  if (id === "*") return "Unfiltered";
  return id.length > 16 ? id.slice(0, 8) + "…" + id.slice(-6) : id;
}

const MAX_VISIBLE_ROWS = 50;

/** APP-DEBUG — the per-define output table, rendered as a notebook cell output below the criterion.
 *  Shows subject × value in a compact scrollable table with a truth summary bar at the top. */
function DefineResultsTable({ rows, defineName }: { rows: { subject: string; value: unknown }[]; defineName: string }) {
  const truthy = rows.filter((r) => {
    const v = r.value;
    if (v === true) return true;
    if (typeof v === "boolean") return false;
    return v != null;
  }).length;
  const total = rows.length;
  const pct = total > 0 ? Math.round((truthy / total) * 1000) / 10 : 0;
  const visible = rows.slice(0, MAX_VISIBLE_ROWS);
  const truncated = rows.length > MAX_VISIBLE_ROWS;

  return (
    <div className="mw-define-results" onClick={(e) => e.stopPropagation()}>
      <div className="mw-dr-summary">
        <span className="mw-dr-bar" aria-hidden="true">
          <i style={{ width: `${Math.min(pct, 100)}%` }} />
        </span>
        <span className="mw-dr-stat"><b>{truthy}</b> / {total} truthy ({pct}%)</span>
        <span className="mw-dr-name">{defineName}</span>
      </div>
      <div className="mw-dr-table-wrap">
        <table className="mw-dr-table">
          <thead><tr><th>Subject</th><th>Value</th></tr></thead>
          <tbody>
            {visible.map((r) => {
              const read = readValue(r.value);
              return (
                <tr key={r.subject} className={r.value === true ? "t" : r.value === false || r.value == null ? "f" : ""}>
                  <td className="sid" title={r.subject}>{shortSubject(r.subject)}</td>
                  <td className="val" title={read.raw}>{clampCell(read.summary)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
        {truncated && <div className="mw-dr-trunc">{rows.length - MAX_VISIBLE_ROWS} more rows not shown</div>}
      </div>
    </div>
  );
}
