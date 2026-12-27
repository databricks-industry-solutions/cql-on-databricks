# The Specification

The Specification is the measure document the Specification Explorer derives from the measure's ELM, with its prose from the measure's narrative tags (`SPEC-DOCUMENT`). The tags are in [narrative-tags.md](narrative-tags.md), and the screens around it are in [screens.md](screens.md). The Specification shows only what the author published, and it has no Explain toggle (`DOC-EXPLAIN-REMOVE`).

## Sections

The sections are Overview, Definitions, Common, Included definitions, Appendix, Terms, and last How to read this document (`SPEC-DOCUMENT`, `SPEC-HOW-TO-READ-LAST`). The last section holds the document's own reading instructions and the scoring methodology, and it is absent when there is nothing to state in it (`SPEC-SCORING-METHODOLOGY`). The Definitions section is the root library's population criteria and declarations, followed by the included libraries' sections. Each section renders verbose (full prose) or compact (rows), based on narration coverage (`SPEC-DEFINITIONS`).

Overview has one heading per question, all at one level (`SPEC-OVERVIEW-HEADINGS`). The header holds the kicker, the title, a line that gives the scoring type in words, the data model and version, the FHIR version and the measurement period (`SPEC-DOCUMENT-HEADER`). When a run is available, a row of key figures follows the title: Initial Population, Denominator, Numerator and the reported result. The reported result is the performance rate, which is the client's score with its own numerator and base (`SPEC-REPORTED-RESULT`, `RUN-CLIENT-MEASURE-SCORE`).

## Defines, Concepts and Rules

Every define renders as a population criterion does: its prose, its own CQL, and a dependency index. There is no judgment of intermediate against concept, because CQL structure decides clinical weight (`SPEC-DEFINE-SECTIONS`). A Concept is a define reached at depth 1 from a population criterion in the ELM graph. Granularity is CQL structure, not heuristic (`SPEC-CONCEPTS`).

A Rule is a define in a Concept's transitive closure, rendered flat. Functions are transparent. A function is never a Concept or a Rule itself, but the walk passes through it. Rules order by graph layer, then by declaration order (`SPEC-RULES`). A Rule's polarity, whether qualifying, disqualifying or computational, comes from the negation parity of its ancestor chain in the ELM, plus its membership in an exclusion population. It is recorded at the reference site (`SPEC-POLARITY`).

Every define renders exactly once, at the lowest common dominator of all the defines that reach it. A define reached from one Concept sits under it as a Rule. A define reached from several populations is hoisted to the root, as COMMON (`SPEC-PLACEMENT`).

Each criterion shows dependency counts in both directions, and selecting a criterion highlights both directions of its transitive closure (`APP-DEP-COUNTS`). Define nav and the Specification read the same graph, from the compiled ELM (`EXPLORER-SDP-NAV`).

Section and define order is a specification property, set once in a shared model. It sorts by declared order, topological order, used-by, uses, or name. Populations never sort, and they stay in eCQM reporting order (`SPEC-SHARED-ORDER`). Define nav has an Outline, in published order, and a Composition, which is a global tree rooted at the populations (`SPEC-NAV-COMPOSITION`).

## Figures

Every element has a metric: distinct subjects at cohort grain, and distinct elements at list grain (`SPEC-METRIC`). The form follows the ELM result type. A Boolean gives a count, a List gives a cardinality histogram, and an Interval is omitted. The base is always stated. A population's subject figure is its own define's subjects. A criterion's figure is the count that it contributes (`SPEC-POPULATION-CASCADE`).

The population figures are counted as written, among every evaluated subject. Only the score applies the cascade, since each population is a subset of the one before it (HL7 CQF Measures). The client computes the cascade (`RUN-CLIENT-MEASURE-SCORE`):

- **Proportion:** the Denominator within the Initial Population, the Exclusions within the Denominator, the Numerator within the Denominator less the Exclusions, and the Exceptions within that and outside the Numerator.
- **Ratio:** the Denominator and the Numerator within the Initial Population, and each exclusion within what it removes from.
- **Continuous variable:** the Measure Population within the Initial Population, and its exclusions within it.

A criterion is counted among the patients who enter the population it sits under. A COMMON define, and any define with no declared scoring, is counted among every evaluated patient. A define section shows both `counted` and `met`, where `met` is the define true across every evaluated patient, and its share is of `counted`. The server only counts, and the client states each define's cohort from the declared scoring.

A criterion's inline figure shows what it did, for example `10,318 → 8,204 patients · 79%`, with a share bar. Delta is neutral ink (`SPEC-ATTRITION`). The reported figure sits at the document's head, with the population legs: IPop, Denom, Exclusions and Numerator. Every population is its own bar, and nothing tiles another's tail (`SPEC-REPORTED-RESULT`).

Prose can cite a small chart of a define, either `progress` (its share of its base) or `histogram` (one subject-grain cut of its patients). On a measure's scored Numerator, `progress` and a `{share}` figure read the reported rate (`SPEC-INLINE-CHART`). A histogram draws numeric bins in axis order, from low to high. Hovering or focusing a chart opens a card with the numbers behind it. A sparkline is not offered.

## Data Profile and Strata

The right pane's Data tab shows what a define returns, from its ELM, what it produced (top values, distributions and code hits), and how that is distributed across subjects and elements (`APP-DATA-PROFILE`). Defines are stratified by grain, subject or element, with labels, units and notes that state the difference. Stratifications use the subject grain by default and never show element cuts for boolean defines (`APP-PROFILE-STRATA`).

The data requirements section derives from the ELM's Retrieves. It has one row per resource type, bound by profile, with eliminable reads included (`SPEC-DATA-REQUIREMENTS`). The published resource supplies `mustSupport`. When that read fails, the section says why and the rest of the document still renders (`KNOWLEDGE-FAIL-LOUD`).

Terminology reports the coded values that returned records contain, grouped by path: Diagnosis, Category, Status and Body site. The paths are curated, not discovered. Values come from the result relations and are not filtered again. Only a define whose value is a resource struct has codes. Any other define shows no sections and runs no codes read. A failed read says `Couldn't read codes: <reason>` in the tab, and is never shown as no codes (`SPEC-TERMINOLOGY-EXTRACT`).

The Appendix lists every code and value set the visible logic names, with its OID stated once, followed by a parameters table. No OID is copied by hand, and CI lint enforces the derivation (`SPEC-DERIVED-APPENDIX`). Each retrieve in rendered CQL shows a hover lens with its resource type, value set and OID, plus its subject and row counts (`SPEC-RETRIEVE-LENS`).

## Links and Lenses

Everything is linkable and shows its code. Anchors key off library-qualified define names, never display aliases. A source chip is a real link, and every Concept and Rule discloses the CQL at its derive statement (`SPEC-ANCHOR`). A quoted name in the CQL can be followed to something the document renders. Defines open the lens, and a value set jumps to its Appendix row. An unresolved name stays plain syntax (`SPEC-CQL-LINKS`).

Every reference (a define, a retrieve or prose) opens a panel by press, not by hover (`SPEC-REF-LENS`). A define's lens shows its identity, with Details, Demographics and Terminology tabs. A retrieve's lens shows its call sites. A terminology lens has an Open button to the Appendix. Each inline reference has its own `sourceSpan`, so it anchors itself (`SPEC-INLINE-ANCHOR`).

## Prose Rules

The Specification shows prose from exactly two origins: the measure's CQL tags, or a specification instance. Prose written into a component is forbidden (`SPEC-NO-UI-PROSE`). Each define's heading is its name, with a one-line gloss that says what the name leaves out. A self-describing name may have no gloss (`SPEC-ELEMENT-GLOSS`). The Define lens shows the CQL behind every element, highlighted with the same Monarch grammar as Monaco (`SPEC-LOGIC-PANES`, `APP-GRAMMAR`). A complex `Query` with `without … such that` is hard to read unhighlighted, so highlighting is what makes it readable.

The copyright notice and disclaimer of any steward's content a user loads are shown verbatim, never summarised. They state reproduction terms, and dropping them makes the document non-redistributable (`SPEC-LICENSE`). A Specification is an overlay on CQL. Its shape is derived, faithful to the ELM by construction, and its prose is narrated and reviewable. The two never share a provenance attribute (`SPEC-PROVENANCE`). The element model is defined by the XSD in `explorer/server/src/cql_databricks_explorer/schema/specification.xsd`, which is the normative contract and is checked in CI (`SPEC-XSD`).

Every narrative element has a provenance mark, and the page shows only `authored` prose from CQL tags (`APP-NARRATIVE-PROVENANCE`). The Overview quotes the measure's published `Measure` resource where the CQL has no root tag for the field (`SPEC-MEASURE-METADATA`).

The Specification's scoring methodology for an eCQM is derived, never narrated, and is declared rather than inferred (`SPEC-SCORING-METHODOLOGY`).

The Specification renders logic as plain-language documentation, generated from the authoritative CQL. Code sits behind a secondary view-source affordance (`APP-NARRATIVE-DOC`, `APP-CQL-AUTHORITATIVE`).
