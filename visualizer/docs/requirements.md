# Visualizer requirements

Requirements the Visualizer owns. Requirements that span features, and the rule for where a requirement
lives, are in [`docs/requirements.md`](../../docs/requirements.md). Each ID is stable, unique across
every registry, and cited from code (`PROC-CITE-REQ`). A requirement that stops being true is
deleted, with every citation of it (`PROC-CURRENT-DEFINITION`).

## Product and Visualizer experience

What the Visualizer does for a user.

| ID | Requirement |
|---|---|
| `ACC-KA-TRACE` | Traceability across KA layers is first-class: navigate lineage down (to patient Case), up (to Pathway), and across (features shared by measurement and prediction). |
| `APP-AI-CACHE` | Every AI-generated summary and explanation is cached and reused; edge-case narratives are generated only on explicit request. |
| `APP-ANALYTICS` | Analysis is a module, not a pane, answering what is true about the population and what to do — attribution, co-occurrence, stratified comparisons and trends scoped to the measure. |
| `APP-BROWSE` | One reusable content-marketplace component (cards, pill filters, search) serves both the Measures library and the "Open" picker. |
| `APP-CARE-GAPS` | A care-gaps view over calculated results lists members who are eligible but not yet met, each with a plain-language reason. It is a set of derived views, not a separate gaps engine. |
| `APP-COHORT-ALGEBRA` | Every figure on the flow is a co-membership query over per-define result tables in the warehouse using typed predicates (a boolean define's own value, any other's presence), never restating CQL semantics. |
| `APP-COMMUNITY` | Community feedback on measures and libraries: ratings, comments and usage signals, shown on the measure detail. |
| `APP-COMPUTE-ACTIVITY` | The execution control reports when a run is happening, its step and how far it has got, without opening its menu: the status label names the step, and a hairline progress bar runs along the trigger's bottom edge. |
| `APP-COMPUTE-TARGET` | The toolbar's compute pill lists SQL warehouses the signed-in user can see; the default is the deployment's warehouse, and SQL warehouses with unlimited queries are excluded. |
| `APP-CQL-AUTHORITATIVE` | CQL/ELM is the authoritative unambiguous source; every human-readable view is generated from it, never hand-maintained in parallel. |
| `APP-DATA-PROFILE` | A selected definition's right-pane Data tab shows what it returns (from ELM), what it produced (top values, distributions, code hits), and how that distributed across subjects and elements. |
| `APP-DATA-REQS` | Generate per-measure data requirements (resources, attributes, value sets, timing) from the compiled logic for implementers. |
| `APP-DATASETS` | Evaluation runs against selectable datasets: provided sample/test sets, customer's bound data, or user-created sets. |
| `APP-DEBUG` | Plain-language outcome explanation in Evaluation shows which criteria decided each population membership for a chosen member, from real evaluated values. |
| `APP-DECISIVE-COUNT` | A criterion is decisive for a subject when flipping only that criterion changes their outcome; decisive counts lead on flow edges, with any-cause counts shown beside; together they partition the cohort exactly. |
| `APP-DEFAULT-EXAMPLE` | Every product feature ships a bundled example (the example measure `HypertensionBPControl`) plus a preset lens/mode so new users see that feature working immediately, offline, with no backend or connected data. |
| `APP-DEP-COUNTS` | In the Narrative view each criterion shows dependency counts in both directions and selecting a criterion highlights both directions of its transitive closure in the display. |
| `APP-DEP-NAV` | Opening an included library from the artifact selector navigates in place without repeating the parent label — a back affordance takes the place of a redundant breadcrumb. |
| `APP-DESIGN-SYSTEM` | One visual language across the SPA: the Databricks brand palette plus three type roles and component patterns, implemented in theme.css and specified in design-system.md. |
| `APP-DIAGNOSTICS` | Validation via the Compiler Service is surfaced as plain-language clinical messages, preserving fail-loud semantics. |
| `APP-DISCUSSION` | Shared review threads anchored to Specification sections — the reviewer's channel back into the measure, keyed by library, version, and section anchor so they survive recompiles. |
| `APP-DQ-DEMO-EXCEPTION` | The Validate lens's readiness figures come from a bundled profile and are not marked as sample/synthetic — a narrow exception bounded to demo deployments, which replace the profile when observed data arrives. |
| `APP-EDITOR` | The frontend is a Vite + React SPA (TypeScript); the backend is Python/FastAPI running measures in-process via the OSS client. |
| `APP-ERROR-DISMISS` | Every error banner the workspace shows has a close button: a failed run, CQL that does not compile, and figures that could not be read for the selected calculation. Closing hides that one failure. The next failure shows again. |
| `APP-EVALUATION` | The Evaluation module runs an authored measure or single definition against a dataset optimized for result inspection: population funnel, member list, plain-language per-member explanations. |
| `APP-EXEC-MODE` | Computation is a single dropdown colocated with the measurement period: Static, Test Deck, Live Sample, Live Population. |
| `APP-EXEC-PARAMS` | Execution parameters are measurement period and any parameters the measure declares, stepped via `‹ ›` arrows and dialled in the toolbar context-control bar. |
| `APP-EXECUTION-PILL` | The toolbar's one execution control is a segmented control: a Refresh button with a play icon, then a trigger with a fixed-width status label and a caret. The trigger opens a menu of environment, warehouse and update mode. Its tooltip names those three and the full status. |
| `APP-FLOW-GRAIN` | Where the unit of analysis changes the flow draws an explicit node naming the grain change and its multiplier; every scoring type (proportion, continuous variable, ratio) renders its terminal appropriate to that scoring. |
| `APP-GENIE-PANEL` | The Visualizer hosts Genie One's own View in a full-height panel at the right edge of the workspace, over the inspector, opened from the bar or with Control+`. Each question is one `view_ask` call to the Genie One MCP server, made by the Visualizer's backend as the signed-in user (`SEC-OBO`) in an MCP Apps session it holds for that user; a follow-up continues the same Genie conversation, and each turn links into Genie One. The View runs in a sandboxed frame on the Visualizer's own origin, through the MCP Apps host SDK, with `allow-same-origin`, `'unsafe-eval'` and the domains its resource declares; the backend forwards only the View's own tools and resource. What is open (environment, library and version, location, define, period and the page's link, `APP-VISUALIZER-URL`) goes at the top of the question as text, behind a removable chip, because `view_ask` takes only the question. Genie One reaches the agent's tools when the agent is connected (`DEPLOY-AGENT-REGISTRATION`). A deployment that did not set the panel up says so in the panel (`DEPLOY-WITHOUT-ADMIN`). |
| `APP-GRAMMAR` | Client-side CQL Monarch grammar drives keystroke-live highlighting and bracket matching. |
| `APP-HOME` | Landing page is a workspace dashboard over a searchable catalog of measures and libraries. |
| `APP-INSPECTOR` | Every tab in the right pane is always selectable; its body names what it has or, if empty, why (no run, no environment found, etc.); the layout does not reflow when tabs become available. |
| `APP-LIVING-CHARTS` | Contextual visualizations: inline contextual metrics appear in every lens when computed; consumption charts are the Analyze module's native content gated on run history. |
| `APP-LIVING-MEASURE` | The measure reads as a clinical specification in which every figure is computed and every concept is a link. Changing the measurement period recomputes the figures in place. |
| `APP-LOGIC-VIEW` | Measure logic shows in two views: Narrative (topologically-ordered definitions with plain language and on-demand CQL, filterable, highlighting transitive dependencies) and CQL (read-only whole library). |
| `APP-MAPPING` | The accelerator authors crosswalk/ConceptMap content and terminology suggestions scoped to measures; the customer wires the crosswalk into their retrieve view. |
| `APP-MEASURE-DETAIL` | Opening a measure shows an operational detail view with last run, schedule, result trend, composition, community feedback and actions. |
| `APP-MEASURE-DOC` | The central object is the measure as living document — one artifact that reads like a published spec and computes live numbers into itself, reading and results two lenses over a shared narrative spine. |
| `APP-NARRATIVE-DOC` | The Specification renders logic as plain-language documentation — prose, bullets, tables — generated from authoritative CQL and hiding code behind a secondary view-source affordance. |
| `APP-NARRATIVE-PROVENANCE` | Every narrative element carries a visible, subtle provenance mark. The page shows only `authored` prose, from CQL tags, so no other mark appears. Quoted resource fields keep their byline, and prose of any other provenance is refused rather than shown. |
| `APP-NARRATIVE-TAGS` | Narrative metadata is read from CQL annotation tags (`@description`, `@rationale`, custom `@<identifier>`), the authoritative store for an organization's own content. The Visualizer reads them and never writes them (`APP-READ-ONLY`). |
| `APP-NAV-DEPTH` | The Define nav is a tree with indentation per level, section headings at a distinct size and case, and a vertical guide rail connecting each heading to its rows. |
| `APP-NAV-FILTER` | The left pane filters definitions by type, population membership, and return type; a badge shows active filters and selecting a definition highlights its dependencies. |
| `APP-NAV-METRIC` | Every nav row carries the same figure as its section, resolved via the page's figure resolver. Share is a data bar right-aligned and growing leftward from the figure. Track width fixed. |
| `APP-NL` | Natural language is the main way clinical users question logic and results. They author CQL in Genie, outside the Visualizer (`APP-READ-ONLY`). Generated CQL is validated by the compiler, and explanations rest on real evaluated values. |
| `APP-NO-UI-MOCK` | The SPA carries no embedded mock or synthetic data; all data is API-served: live runs via the client's durable calculations, and synthetic examples via BFF-served deterministic fixtures. |
| `APP-ONE-SURFACE` | Visualizer is one surface; Validate contains readiness content and the document's four permanent sections, while the lens bar renders nothing. |
| `APP-PANE-STATE` | The left and right panes have a one-button size control cycling normal → expanded → collapsed → normal; when collapsed a pane shows a rail of its tab glyphs, and clicking one both expands and selects that tab. |
| `APP-PANE-TABS` | Tab strips in Define nav and workbench are one control. A tab is a button inside the strip, styled sans `meta`: sans weight constant so switching does not reflow. Resting: line only. Active: line + accent underline. |
| `APP-PATIENT-FILTER` | In Evaluation, filter to a specific member and see which populations they meet and which criteria decided each in plain language. |
| `APP-PATIENT-FOCUS` | Selecting a member re-centres the document on them: their value at every define, their timeline and the deciding criterion. It needs a per-member result feed, which the run path doesn't provide yet. |
| `APP-PILL-MENU` | The reusable selector-pill control has a trigger with an optional label and a trailing chevron. It opens a popover of submenus and checkable items. |
| `APP-PREDICT-FOUNDATION` | The product provides foundational predictive modeling where factors are CQL defines, grounded in the customer's clinical logic and glass-box interpretable. The accelerator computes factors and hosts the module; the customer controls the model and threshold. |
| `APP-PREDICT-NL` | Users build predictions in natural language through Genie One, which translates intent to factor definitions in CQL, selects model classes, and wires MLflow automation. |
| `APP-PROBE` | Inspecting a sub-expression runs it in-process against the scoped cohort; the query and results are displayed. |
| `APP-PROFILE-STRATA` | Definitions are stratified by grain (subject or element) with labels, units, and notes stating the distinction; stratifications use the subject grain by default and never show element cuts for boolean defines. |
| `APP-RATE-AT-RISK` | The reported rate beside the band it could occupy once identified data gaps resolve, stating only failing checks widen it and only members who could cross a population boundary count. |
| `APP-READ-ONLY` | The Visualizer edits nothing. It opens a library from an environment's knowledge or a workspace folder, as the signed-in user, and runs it into the user's own tables in the environment's draft schema (`RUN-CLIENT-DRAFT-RESULTS`). It never writes a library, a measure, a workspace folder or an environment's knowledge, and it marks nothing read-only, since nothing in it is editable. CQL is authored elsewhere, such as in Genie Code or a notebook. |
| `APP-RUN-LOG` | In a shared deploy the Visualizer logs each run to deployment-owned Delta tables with user, measure, environment, period, compute time, and status, and no CQL or patient data. Their `visualizer` schema, in `visualizer_catalog` after the schema prefix (`DEPLOY-SANDBOX`), is a bundle resource in both kinds of deploy, with its grants as its whole grant list: the Visualizer App's service principal gets `USE SCHEMA` and `MODIFY`, and `run_log_readers` (`run_log_readers_group` in a shared deploy, the deployer in a sandbox) `USE SCHEMA` and `SELECT`. In a shared deploy, `scripts/deploy/provision-run-log.py` creates the tables from their one column definition, migrates a table an earlier deploy made to it (a renamed column gets Delta column mapping, then the rename), fails on any other difference, and grants the readers group `USE CATALOG`. The Visualizer's principal gets its `USE CATALOG` from `DEPLOY-APP-GRANTS`. A sandbox keeps no run log: its schema stays empty, its runs are not logged, and `/api/health` says the run log is off and why. |
| `APP-SHELL` | Persistent three-region shell with top bar, left module navigation, and context-aware right AI agent; navigation and agent are independently collapsible. |
| `APP-SPEC-CELLS` | Each criterion section behaves like a notebook cell with a hover hairline margin bar and context actions (Run, Copy, Genie, Focus mode). |
| `APP-SPEC-COLLAPSE` | Every top-level Specification section, library group, and definition is independently collapsible with a caret; an Expand all / Collapse all control drives whichever sections are present. |
| `APP-SPEC-MODEL` | Both the left nav and the Specification page render one model derived entirely from the compiled ELM, so the two surfaces cannot disagree about what they show. |
| `APP-STABLE-LAYOUT` | Selecting or toggling a control never shifts position or size of others unless movement is the point; controls appear always and disable when idle, reserving their space; active state uses color or underline, not weight or size. |
| `APP-STEP-INTO-PATIENT` | Any population count opens one member's story: a timeline of relevant events and which criterion placed them where, with a way back to the aggregate. |
| `APP-STYLE-GUIDE` | Enforceable style guide operationalizing the design system: one semantic color vocabulary, fixed type scale, and DM Mono reserved for code/data only. |
| `APP-WELCOME` | The Visualizer's welcome page tells the product's story one step at a time: what CQL is, quality management, open medical models, agents, and how it runs. Each step has a tab, a figure, and an Explore now that opens a real place: the example measure at a lens and mode (`APP-DEFAULT-EXAMPLE`), or a published notebook (`SVC-EXAMPLE-NOTEBOOKS`) under the workspace host the backend reports, else its path. It shows on first run, at `/welcome`, which an install links to (`DEPLOY-FIRST-RUN`), and from the bar's welcome button. Closing it marks it seen, and `/welcome` gives way to `/measures`. It names no capability the product does not have. |
| `APP-TRAJECTORY` | A member's view can show a disease-state trajectory from a pluggable, attributed model. The visualization is ours; the model is content. |
| `APP-UPDATE-MODE` | Measures update automatically when they open or their logic changes and no results exist, or only on explicit Refresh. Every open starts in Automatic with the environment computing, so a measure starts processing on open. Neither choice is kept between opens. The execution control's status label says why no results are displayed. |
| `APP-URL-ROUTING` | Workspace reading position lives in the URL (active lens as path, open artifact as query parameter, selected criterion as query parameter, and the environment, `APP-VISUALIZER-URL`); navigation pushes history entries. |
| `APP-VALUE-READABLE` | Returned values render with a summary line, expandable field list in clinical order, and raw value in a tooltip; the block is labelled by grain (subjects at row level, elements at element level), and bars appear only over aggregated distributions. |
| `APP-VISUALIZER-URL` | A URL opens the Visualizer on what it names, each part optional: `env`, an environment by name, else the default; `at`, a location (`RUN-ADDRESS-LOCATION`); `open`, a library as `Name@version` or `Name` (`KNOWLEDGE-LINK-IDENTIFIER`); and `crit`, a define. Picking an environment writes `env`, and removes it for the default, so the address bar is always a link to what is on screen; the environment is kept nowhere else. A link to an environment the reader can't see, or to a library the location does not hold, fails in the page, saying what the link named and, for an environment, naming the ones the reader can see; nothing else opens in its place. Whoever opens a link runs it as themselves, on the data they can read, and Refresh says so. |
| `APP-WORKBENCH` | The right pane holds data about the selected definition (return type, runtime profile, terminology bindings) in tabs; pane scope is resolved once per tab, never re-derived per-tab. |
| `APP-WORKSPACE-FOLDER` | The Visualizer opens CQL libraries from a Databricks workspace folder, read as the signed-in user (`DOC-OPEN-SAVE`). It never writes there (`APP-READ-ONLY`). |

## The Specification document

The measure document the Visualizer derives from ELM.

| ID | Requirement |
|---|---|
| `DOC-EXPLAIN-REMOVE` | The Specification shows only what the author published: CQL tags and the measure's FHIR resource. There is no Explain toggle, no library-wide narration and no narration cache. Explaining a measure ad hoc is Genie One's, in the Genie panel (`APP-GENIE-PANEL`) or Genie One itself, and nothing it writes reaches the page. |
| `DOC-OPEN-SAVE` | A library opens from a location (`RUN-ADDRESS-LOCATION`): an environment's knowledge, or a workspace folder browsed as the signed-in user; opening from a folder sets the location to it. Nothing the Visualizer opens is written back (`APP-READ-ONLY`). Folder reads are never browser-cached. |
| `DOC-ENVIRONMENT-PICKER` | The Visualizer runs in one environment, picked from those `EnvironmentResolver` lists (`CLIENT-ENVIRONMENT-RESOLVER`): the one the URL names (`APP-VISUALIZER-URL`), else the default, preselected; there is no data-source picker. An environment whose tags break a rule is listed with them, and a run in it fails, naming them (`CLIENT-ENVIRONMENT`). A draft run reads the environment's data and terminology, with the open folder's libraries over the environment's knowledge (`CLIENT-RESOLVER-OVERLAY`), and writes to its draft schema (`RUN-CLIENT-DRAFT-RESULTS`). The Genie panel tells Genie One the environment as context (`APP-GENIE-PANEL`); no one is asked for it. |
| `DOC-SCOPE-OPEN` | The Visualizer opens a scope: a workspace folder or an environment's knowledge (`RUN-ADDRESS-LOCATION`). A folder may be a downloaded package, or an author's root holding one measure or many and the libraries they share. The open scope is the location the catalog lists (`?at=`). Its libraries are what the location's rules find, for a folder every library anywhere under it, and the left nav's Scope tab lists them, measures then libraries, with the open one marked; selecting one opens it in the Specification, one library at a time. The tab lists the scope whether or not the open library compiles, and is not offered when no scope is open. An include the scope does not hold resolves from tagged knowledge, as every folder location's does, and opens as a reference. |
| `PROC-DATA-PROVENANCE` | A data element reachable from a measure boundary but not used by any measure define (dead code) is not part of the measure. Reachability walks the compiler's describe graph. |
| `SPEC-ANCHOR` | Everything is linkable and shows its code. Anchors key off library-qualified define names, never display aliases. Source chips are real links. Every Concept and Rule discloses the CQL at its derive statement. |
| `SPEC-ATTRITION` | A criterion's inline figure states what it did: `10,318 → 8,204 patients · 79%` with a share bar. A population's base is every evaluated subject, because a population is counted as written (`SPEC-POPULATION-CASCADE`); a criterion's base is the cohort entering the population it sits under (`SPEC-POPULATION-CASCADE`). Delta is neutral ink. |
| `SPEC-COMMENT-NARRATION` | Free-text comments above a define reach consumers: the engine preserves preceding comment blocks. Blank line discriminates declaration documentation from file-level notes; blank-separated comments are dropped. |
| `SPEC-CONCEPTS` | A Concept is a define reached at depth 1 from a population criterion in the ELM graph. Granularity is CQL structure, not heuristic. Titles are narrated; unglorified defines render under their name. |
| `SPEC-CQL-LINKS` | A quoted name in the CQL is followable to something the document renders. Defines get the lens; a value set jumps to the Appendix row. Unresolved name stays plain syntax. |
| `SPEC-CQL-VIEW` | CQL block is closed by default. A citation opens it. A section with prose keeps the block closed; a section with none opens it. Reader's click overrides. There is no Explain toggle (`DOC-EXPLAIN-REMOVE`). |
| `SPEC-DATA-REQUIREMENTS` | Data requirements section derives from ELM Retrieves: one row per resource type, bound by profile, with eliminable reads included. Parameters table below when populations parameterize the logic. The published resource supplies `mustSupport`; when that read fails the section states `Data requirements unavailable: <reason>` and the rest of the document still renders (`KNOWLEDGE-FAIL-LOUD`). |
| `SPEC-DEFINE-REF` | Narration binds a phrase to another element: `<ConceptRef library="…" define="…">example condition</ConceptRef>`. Library-qualified. Unqualified is dropped. Unresolved renders as prose. Same gesture, mark, lens as defines in CQL. |
| `SPEC-DEFINE-SECTIONS` | Every define renders as a population criterion does: prose, its own CQL, and dependency index. No intermediate-vs-concept judgment; CQL structure decides clinical weight. |
| `SPEC-DEFINITIONS` | Definitions section is the root library's population criteria and declarations, followed by included library sections. Each section renders at verbose (full prose) or compact (rows) based on narration coverage. |
| `SPEC-DERIVED-APPENDIX` | Terminology lists every code and value set the visible logic names (OID stated once). Parameters table. No hand-copied OIDs; derivation is enforced by CI lint. |
| `SPEC-DOCUMENT` | The specification document named "Specification" derives from ELM and is the reader's primary artifact. Sections: Overview, Definitions, Common, Included definitions, Appendix, Terms. |
| `SPEC-ELEMENT-GLOSS` | A define's heading is its name. A one-line gloss (not paraphrase) states what the name doesn't carry, rendered in reading face. Gloss may be absent for self-describing names. Replaces narrated titles. |
| `SPEC-EXPLAIN-ACCOUNTING` | Linkable elements in narrated sections are accounted for: every name the renderer makes linkable is stated in the section's prose. The rule applies per section to an AI draft. |
| `SPEC-EXPLAIN-INPUTS` | The resolved reference set a narration is generated against is server-side derived from ELM, carried on `/api/translate`, one artifact per (library, version). Derivation is consumed, not re-derived client-side. |
| `SPEC-EXPLAIN-VOICE` | Generated narration follows a runtime prose contract (`clinical-explain/SKILL.md`): a clinician persona, banned vocabularies (jargon, hyperbole), fixed forms (Include/Exclude blocks, value-set refs), symmetry rule, seven-point read-back. |
| `SPEC-INLINE-ANCHOR` | Every inline reference carries its own `sourceSpan`, so it anchors itself rather than leaning on the field's widened span. Enforced in XSD; tested against ELM. |
| `SPEC-LICENSE` | The copyright notice and disclaimer of any steward's content a user loads are verbatim, displayed, never summarised. The notice states reproduction terms; dropping it makes the document non-redistributable. |
| `SPEC-LOGIC-PANES` | The Define lens discloses CQL behind every element. Syntax highlighting uses the same Monarch grammar as Monaco. Unhighlighted, complex `Query` with `without … such that` reads as undifferentiated wall. |
| `SPEC-MEASURE-METADATA` | The Overview is built from published FHIR Measure resource first, quoted verbatim: description → Description, purpose → Intent, rationale → ClinicalRationale, etc. Authored wins the slot; narrated text for that field is dropped. |
| `SPEC-METRIC` | Every element carries a metric: distinct subjects (cohort grain) and distinct elements (list grain). A population's subject figure is its own define's subjects; a criterion's is the counted one (`SPEC-POPULATION-CASCADE`). Form is typed dispatch off ELM result type (Boolean → count; List → cardinality histogram; Interval → omitted). Base is stated and never guessed. |
| `SPEC-METRIC-REF` | Narration cites a figure inline: `<MetricRef library="…" define="…" grain="subject|element" as="count|share"/>`. Narrator who may only cite cannot state wrong numbers. Unresolved refs render an absence mark. |
| `SPEC-NARRATIVE-DEVICES` | Narrated prose has a vocabulary of forms: polarity blocks, value-set names, code tables, anchored timings, required-vs-optional exclusions, numerator/denominator symmetry, definitions table, timeline, worked example. |
| `SPEC-NARRATIVE-TAGS` | Every spec prose has a named home in CQL: a tag. Rendered name, XSD element, and tag name are the same word (e.g., Intent). Root tags cover the measure; element tags are the same four for population/Concept/Rule. |
| `SPEC-NAV-COMPOSITION` | Define nav carries Outline (document table of contents in published order) and Composition (same entries arranged by reachability from populations). Composition is a global tree, rooted at populations. |
| `SPEC-NO-UI-PROSE` | Prose a clinician reads in the Specification has exactly two origins: measure CQL tags or a specification instance. Prose written into a component is forbidden. Test pins this via grep. |
| `SPEC-OVERVIEW-HEADINGS` | Overview has one heading per question at the same level. Intent, ClinicalRationale, and ClinicalRecommendation are separately authored fields answering different questions; nesting under "Intent" made two substantial pieces read as footnotes. |
| `SPEC-PARAMETER-REF` | Narration cites an execution parameter's value: `<ParameterRef name="Measurement Period"/>` renders as the dialed value (e.g., "2026"). Only citation that needs no run. Unresolved renders nothing (not em-dash). |
| `SPEC-PLACEMENT` | Every define renders exactly once, at the lowest common dominator of all that reach it. Reached from one Concept: a Rule under it. From multiple populations: hoisted to root (COMMON). |
| `SPEC-POLARITY` | A Rule's polarity (qualifying/disqualifying/computational) is derived: the negation parity of its ancestor chain in the ELM, plus exclusion-population membership. Recorded at the reference site. |
| `SPEC-POPULATION-CASCADE` | Population figures are counted as written, among every evaluated subject. Only the score applies the cascade (HL7 CQF Measures: each population is a subset of the one before it), and the client computes it (`RUN-CLIENT-MEASURE-SCORE`). Proportion: Denominator within the Initial Population, Exclusions within the Denominator, Numerator within the Denominator less Exclusions, Exceptions within that and outside the Numerator. Ratio: Denominator and Numerator within the Initial Population, each exclusion within what it removes from. Continuous variable: Measure Population within the Initial Population, its exclusions within it. A criterion is counted among the patients entering the population it sits under; a COMMON define and any define with no declared scoring among every evaluated patient. The rate, funnel, nav and sections read these counts. A define section shows both: `counted`, and `met` (the define true across every evaluated patient); its share is of `counted`. The client states each define's cohort from the declared scoring; the server only counts. |
| `SPEC-PROVENANCE` | A Specification is an overlay on CQL. Shape is derived (faithful to ELM by construction); prose is narrated (reviewable). Two never share a provenance attribute; an element's structure is derived while its text is narrated independently. |
| `SPEC-READ-REF` | Narration binds a phrase to a read: `<Read profile="qicore-condition-encounter-diagnosis">encounter diagnosis</Read>`. Reader follows the binding to the ELM retrieve model. Instance carries binding and words, never a count. |
| `SPEC-REF-LENS` | Every reference (define, retrieve, prose) opens a 600×340px panel via press (not hover). Define lens: identity, Details/Demographics/Terminology tabs. Retrieve lens: call sites (read by). Terminology lens: Open button to Appendix. |
| `SPEC-REPORTED-RESULT` | The reported figure sits at the document head: the performance rate, which is the client's score (`RUN-CLIENT-MEASURE-SCORE`) with its own numerator and base, and the population legs (IPop, Denom, Exclusions, Numerator). Every population is its own plain bar; nothing tiles another's tail. |
| `SPEC-RETRIEVE-LENS` | Every retrieve in rendered CQL shows a hover lens with resource type, value set and OID, plus subject/row counts. Derives from ELM; locator joins by line range to narrated claims. |
| `SPEC-RULES` | A Rule is a define in a Concept's transitive closure, rendered flat. Functions are transparent: never Concept or Rule themselves, but the walk passes through them. Rules order by graph layer then declaration order. |
| `SPEC-SAMPLE-METRIC` | A metric marked `provenance="sample"` is illustrative and says so. Never meets requirements asking for real figures. Three obligations: marked wherever it appears; stripped from non-demo lanes; never satisfies conformance. |
| `SPEC-SCORING-METHODOLOGY` | How an eCQM scores is stated once, derived, never narration. Rendered in Overview's "How to read", as formula with measure terms, role-by-role account, schematic and exception rule. Declared, not inferred. |
| `SPEC-SHARED-ORDER` | Section and define order is a specification property set once in a shared model, not per-surface. Sorts by declared order (ELM), topological, used-by, uses, or name (alphabetical). Populations never sort; they stay in eCQM reporting order. |
| `SPEC-TERMINOLOGY-EXTRACT` | Terminology tab reports coded values returned records carry, grouped by path (Diagnosis/Category/Status/Body site). Paths are curated, not discovered. Values derive from result relations, not re-filtered. A failed read states `Couldn't read codes: <reason>` in the tab; it is never shown as no codes. |
| `SPEC-TERMINOLOGY-REF` | Narration binds a phrase to a value set or code: `<TerminologyRef library="…" name="Example Condition Diagnoses">…</TerminologyRef>`. Resolves against filtered terminology set. OID never in instance. Lens has Open button; no Pin. |
| `SPEC-XSD` | The specification element model is defined by XSD (visualizer/server/src/cql_databricks_visualizer/schema/specification.xsd), owned and published as the normative contract. Enforced via CI validation. |

## Visualizer integration

How the Visualizer works with the rest of the system.

| ID | Requirement |
|---|---|
| `VISUALIZER-COMPUTE-UNCOMPUTED` | Run triggers pipeline update recomputing stale and uncomputed MVs. BFF deploys updated config and calls `start_update`; SSE stream reports per-define progress. Single-define runs stay interactive. |
| `VISUALIZER-DEFINE-STATUS` | Per-define pipeline status badges: unknown (gray), stale (amber), computing (amber pulse), fresh (green check), error (red). Driven by pipeline event log via SSE, not a bespoke tracker. |
| `VISUALIZER-SDP-NAV` | Define nav is built from the compiled ELM: `elmGraph.ts` derives every edge from the ELM expression trees, cross-library edges included, and the define catalog comes from the same ELM (`elmDefines.ts`). Nodes and leaves are classified from that graph, and nothing scans CQL source for them. |
| `VISUALIZER-TOP-BAR` | One bar with three zones: Left = breadcrumb (product glyph IS module switcher, artifact selector); Centre = compute context (Explain, Data Source, execution pill); Right = app toggles (tour, Appearance, Settings). One outline material throughout. |
| `RUN-PROGRESS-TASKS` | The Visualizer's progress gauge shows the fraction of the run's definitions in a terminal state. `/api/run-stream` sends every definition's state once before any runs, again as each starts and again as each finishes. Several definitions may be `running` at once (`RUN-CLIENT-PARALLEL-DEFINES`); one cancelled because another failed is `skipped`. |
| `SVC-MODULE-OPTIN` | Deploy-time module manifest gates which functional modules the Visualizer app harnesses and mounts. |
| `SVC-MODULE-SPLIT` | Optional promotion of a module from in-app surface to its own Databricks App with cross-app launcher. |
| `SVC-RUN-EVAL` | Measure execution in the Visualizer instance's Spark session via the OSS cql() client. |
| `SVC-RUN-STAGE` | Current execution stage name and progress indicator displayed on the compute pill. |
| `SVC-SESSION-INSTANCE` | Each Visualizer instance owns its Spark Connect session; concurrent instances do not share temp views. |

## Environments and knowledge

How the Visualizer picks an environment and shows its knowledge.

| ID | Requirement |
|---|---|
| `KNOWLEDGE-LAKE-DIRECT` | The BFF reads knowledge library and measure metadata directly from an environment's `library` and `measure` tables, as the signed-in user (`SEC-OBO`), never as the App's service principal, in one eager batch load with no sync job. It holds each user's corpus of each environment in memory, keyed by the user and the environment, until the environment's knowledge tables move, the user reloads the knowledge, or the process restarts. One user's corpus is never handed to another. |

## Results

How the Visualizer runs measures and serves their results.

| ID | Requirement |
|---|---|
| `PIPE-INCREMENTAL-REUSE` | On a rerun, a define whose fingerprint is unchanged is not recomputed: the caller's own result for it is reused (`RUN-CLIENT-RESULT-IDENTITY`, `RUN-CLIENT-DRAFT-RESULTS`). A changed library recomputes only the defines whose SQL, parameters or upstream results changed. |
| `PIPE-MEASUREMENT-PERIOD` | Measurement period is an execution parameter: the user picks it in the toolbar's parameter bar (`APP-EXEC-PARAMS`). It is a parameter value of the run, so each period has its own results (`RUN-CLIENT-RESULT-IDENTITY`). |
| `PIPE-PRE-COMPUTED` | `/api/results` reopens a calculation's results from the caller's own draft results in the environment, as the user (`RUN-CLIENT-REQUEST-REOPEN`, `RUN-CLIENT-DRAFT-RESULTS`). It never computes, and never reads another user's or a Job's results. |

## Performance

How the Visualizer's backend keeps responses fast.

| ID | Requirement |
|---|---|
| `PERF-CACHE-REVISION` | Browser cache revalidation uses one computed digest of compiled libraries, environments, knowledge locations, and run history; every `/api` GET is served with weak ETag based on the digest, and only 200 responses are tagged. |
| `PERF-CLIENT-REVISION` | The BFF publishes its revision to every response via header and dedicated API; the SPA mirrors it and serves cached data until the revision changes, then drops everything. |
| `PERF-DISCOVER-LIGHTWEIGHT` | Library discovery omits CQL source to avoid transferring megabytes; source is lazy-loaded on demand. |
| `PERF-RESPONSE-GZIP` | The BFF gzips responses over 1024 bytes; SSE streams are excluded from compression to ensure incremental event delivery. |

