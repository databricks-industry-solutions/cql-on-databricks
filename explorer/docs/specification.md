# The Specification

The Specification is a measure's document, derived from its ELM, with prose from its narrative tags (`SPEC-DOCUMENT`). It presents the logic as plain-language documentation and keeps the CQL a click away, because the CQL is the authoritative source and every view is generated from it (`APP-NARRATIVE-DOC`, `APP-CQL-AUTHORITATIVE`). The tags are in [narrative-tags.md](narrative-tags.md), and the screen around the document is in [screens.md](screens.md).

## Sections

The document's sections, in order:

1. **Summary:** The reported result, then the Overview card with the measure's own prose, one heading per question, all at one level (`SPEC-OVERVIEW-HEADINGS`).
2. **Libraries:** The root library first, with its populations leading, then each included library as its own group (`SPEC-DEFINITIONS`).
3. **Data requirements:** The reads and the parameters (`SPEC-DATA-REQUIREMENTS`).
4. **Terminology:** The codes and the value sets (`SPEC-DERIVED-APPENDIX`).
5. **Notices & references:** The copyright notice, the disclaimer, and the citations of content a user loads (`SPEC-LICENSE`).
6. **How to read this document:** The document's own reading instructions and the scoring methodology (`SPEC-HOW-TO-READ-LAST`, `SPEC-SCORING-METHODOLOGY`).

A section with nothing to state doesn't appear. Every section, library group, and define is collapsible on its own, with a caret, and there is no control that collapses them all at once (`APP-SPEC-COLLAPSE`).

The header holds the kicker (the line above the title), the title, a line that gives the scoring type in words, the data model and version, the FHIR version, and the measurement period (`SPEC-DOCUMENT-HEADER`). When a run is available, a row of key figures follows the title: Initial Population, Denominator, Numerator, and the reported result. The reported result is the performance rate, which is the client's score with its own numerator and base (`SPEC-REPORTED-RESULT`, `RUN-CLIENT-MEASURE-SCORE`).

## Defines, Concepts, and Rules

Every define renders as a population criterion does: its prose, its own CQL, and a dependency index (`SPEC-DEFINE-SECTIONS`). Each define renders exactly once, at the lowest common dominator of the defines that reach it, so CQL structure decides where it sits (`SPEC-PLACEMENT`):

- **Concept:** A define reached at depth 1 from a population criterion in the ELM graph (`SPEC-CONCEPTS`).
- **Rule:** A define in a Concept's transitive closure, rendered flat. A define that two Concepts of one population reach becomes a Rule of that population. Functions are transparent: a function is never a Concept or a Rule, but the walk passes through it. Rules order by graph layer, then by declaration order (`SPEC-RULES`).
- **Common:** A define reached from two populations that don't reach each other, hoisted to the root.

A Rule's polarity (qualifying, disqualifying, or computational) comes from the negation parity of its ancestor chain in the ELM, plus its membership in an exclusion population, and is recorded at the reference site (`SPEC-POLARITY`). Each define's heading is its name, with a one-line gloss that says what the name leaves out, and a self-describing name may have no gloss (`SPEC-ELEMENT-GLOSS`).

Each criterion shows dependency counts in both directions, and selecting a criterion highlights both directions of its transitive closure (`APP-DEP-COUNTS`). The define nav and the document read the same graph, from the compiled ELM (`EXPLORER-SDP-NAV`). The document and the nav share one order of sections and defines, which sorts by declared order, topological order, used-by, uses, or name. Populations never sort, and they stay in eCQM reporting order (`SPEC-SHARED-ORDER`).

## Figures

An element's metric counts distinct subjects at cohort grain and distinct elements at list grain (`SPEC-METRIC`). Its form follows the ELM result type: a Boolean gives a count, and a List gives a cardinality histogram. An Interval, a Date, a DateTime, and a Time have no metric. A figure always states its base.

The population figures are counted as written, among every evaluated subject. Only the score applies the cascade, since each population is a subset of the one before it (HL7 CQF Measures). The client computes the cascade (`SPEC-POPULATION-CASCADE`, `RUN-CLIENT-MEASURE-SCORE`):

- **Proportion:** The Denominator within the Initial Population, the Exclusions within the Denominator, the Numerator within the Denominator less the Exclusions, and the Exceptions within that and outside the Numerator.
- **Ratio:** The Denominator and the Numerator within the Initial Population, and each exclusion within what it removes from.
- **Continuous Variable:** The Measure Population within the Initial Population, and its exclusions within it.

A criterion is counted among the patients who enter the population it sits under. A Common define, and any define with no declared scoring, is counted among every evaluated patient. A define section shows both `counted` and `met`, where `met` counts every evaluated patient for whom the define is true, and the share is of `counted`. The server only counts, and the client states each define's cohort from the declared scoring.

A criterion's inline figure shows what it did, for example `10,318 → 8,204 patients · 79%`, with a share bar, and the change is in neutral ink (`SPEC-ATTRITION`). The reported result shows the population legs (IPop, Denom, Exclusions, and Numerator), and every population is its own bar (`SPEC-REPORTED-RESULT`).

Prose can cite a small chart of a define, either `progress` (its share of its base) or `histogram` (one subject-grain cut of its patients). On a measure's scored Numerator, `progress` and a `{share}` figure read the reported rate (`SPEC-INLINE-CHART`). A histogram draws numeric bins from low to high. Hovering over or focusing a chart opens a card with the numbers behind it.

## Data Requirements and Terminology

The Data requirements section derives from the ELM's retrieves. It has one row per resource type, bound by profile and including eliminable reads, with a parameters table below (`SPEC-DATA-REQUIREMENTS`). The published resource supplies `mustSupport`, and when the resource can't be read, the section says `Data requirements unavailable: <reason>`, and the rest of the document still renders (`KNOWLEDGE-FAIL-LOUD`).

The Terminology section lists every code and value set the visible logic names, with its OID stated once. Every row comes from the compiled ELM, and tests fail on an OID copied by hand (`SPEC-DERIVED-APPENDIX`).

## The Right Pane

The right pane's tabs show what the selected define returns, from its ELM, what it produced, and how that is distributed across subjects and elements (`APP-DATA-PROFILE`):

- **Details:** What the define returns, its top values with their shares, its null rate, and the spread of elements per subject.
- **Demographics:** Who the subjects are, by sex, age band, and the Patient's other fields. A define is stratified by its grain, subject or element, with labels, units, and notes that state the difference. The subject grain is the default, and a Boolean define never shows element cuts (`APP-PROFILE-STRATA`).
- **Terminology:** The coded values the returned records contain, grouped by path. The paths are curated for each resource type (Clinical status and Verification status on a Condition, for example), not discovered. Only a define whose value is a resource has codes, and any other define shows no sections and doesn't read codes. A failed read says `Couldn't read codes: <reason>` in the tab, and is never shown as no codes (`SPEC-TERMINOLOGY-EXTRACT`).

## Links, Lenses, and CQL

Everything is linkable and shows its code (`SPEC-ANCHOR`). Anchors use library-qualified define names, never display aliases. A source chip is a real link, and every Concept and Rule discloses the CQL at its define statement. A quoted name in the CQL can be followed to what the document renders: a define opens its lens, and a value set jumps to its row in Terminology. An unresolved name stays plain syntax (`SPEC-CQL-LINKS`).

Pressing a reference (a define, a retrieve, or a phrase in the prose) opens its lens, a 640px panel, and a press elsewhere or Escape closes it (`SPEC-REF-LENS`). A define's or a retrieve's lens shows its identity, an Open button that moves to its section, and a Pin button that hands it to the right pane, above the same Details, Demographics, and Terminology tabs (`SPEC-RETRIEVE-LENS`). A terminology lens has Open and no Pin (`SPEC-TERMINOLOGY-REF`).

A define's CQL block is closed when its section has prose and open when it has none. A citation opens it, and Expand all CQL sets every block at once (`SPEC-CQL-VIEW`, `SPEC-CQL-FOLD-ALL`). The CQL is highlighted with the same Monarch grammar as the CQL source (`SPEC-LOGIC-PANES`, `APP-GRAMMAR`). A criterion section shows a hairline margin bar on hover, and keeps it in the accent while it's selected.

## Prose and Provenance

The document shows prose from exactly two origins: the measure's CQL tags or a specification instance. Prose written into a component is forbidden, and a test fails on it (`SPEC-NO-UI-PROSE`). [narrative-tags.md](narrative-tags.md) says where each piece of prose comes from, including the fields the measure's FHIR `Measure` resource fills in the Overview (`SPEC-MEASURE-METADATA`).

A Specification is an overlay on CQL. Its shape is derived from the ELM, and its prose is narrated and reviewable, so the two never share a provenance attribute (`SPEC-PROVENANCE`). Every narrative element has a provenance mark (`APP-NARRATIVE-PROVENANCE`). The copyright notice and disclaimer of content a user loads are shown verbatim, never summarized, because they state the terms for reproducing it, and a document without them can't be redistributed (`SPEC-LICENSE`).

The element model is defined by `explorer/server/src/cql_databricks_explorer/specification/schema/specification.xsd`, the normative contract, and tests validate the example instances against it (`SPEC-XSD`).
