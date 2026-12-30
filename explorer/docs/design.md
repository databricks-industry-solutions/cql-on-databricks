# Explorer Design

In the Explorer, a measure opens in the Specification module, which has two tabs: the Specification, a document built from the measure's ELM, and Analytics, which explores the results of the measure's runs. This page covers the module's layout, the document, the Analytics tab, the narrative tags behind the document's prose, the run log, and the links that reopen a view.

## UI Layout

The Specification module's screen is a top bar over three columns: the left pane, the reading column, and the right pane.

### Top Bar

The top bar has three zones that never overlap at any width (`EXPLORER-TOP-BAR`).

- **Left:** The Open button (`APP-HOME`), then a breadcrumb of the open measure, its title over its source line.
- **Center:** The Specification and Analytics switch (`APP-PANE-TABS`), then the execution parameter dropdowns and the execution control.
- **Right:** With a measure open, the Specification tab's tools (the CQL toggle, Expand all CQL, and Export PDF), then the Genie panel's button. Last come the App's own toggles for the welcome tour and Appearance.

The right zone is right-aligned, so the Specification tab's tools disappear on Analytics and no other control moves (`APP-STABLE-LAYOUT`). The Open page shows only the left zone and the App toggles. When the bar narrows, the breadcrumb shortens first, with an ellipsis. Below 880px of bar width, the run status shows its dot only and the Open button its glyph only. Below 700px, the center's gaps and the view switch narrow. A hidden word stays the control's accessible name and tooltip.

The Specification and Analytics switch is one segmented control, with role `tab` on each segment. The arrow keys move between segments, wrapping, and select the one they land on. Each segment sets the view in the URL (`APP-URL-ROUTING`), and the Specification segment returns to the view the reader last had on it (`APP-LOGIC-VIEW`).

Export PDF prints the Specification through the browser, which saves it as a PDF. The PDF holds the whole document, with its figures and inline charts, and includes the environment and the refresh its figures come from (`SPEC-EXPORT-PDF`).

### Environment and Compute

The execution control is a Refresh button with a play icon, then a trigger with a fixed-width status label and a caret (`APP-EXECUTION-PILL`). The trigger opens a menu of the environment, the SQL warehouse, and the update mode, and its tooltip lists all three and the full status. The warehouse list holds the SQL warehouses the signed-in user can see, except `REALTIME` ones, because they run only read queries and every run writes tables. The default is the deployment's warehouse (`APP-COMPUTE-TARGET`).

A measure opens in the default environment, in the Automatic update mode, so it starts processing on open (`DOC-ENVIRONMENT-PICKER`, `APP-UPDATE-MODE`). The measurement period is a dropdown beside the execution control, and it offers the current calendar year and the four before it (`APP-EXEC-PARAMS`).

While work runs, the status label shows the step, and a hairline progress bar runs along the trigger's bottom edge from a run's compile until the figures arrive (`APP-COMPUTE-ACTIVITY`). If the figures can't be read, the status shows a failure. Each error banner has a close button, which hides that failure only, and the next failure shows again (`APP-ERROR-DISMISS`).

### Pane Sizes and the Right Pane

The left and right panes each have a one-button size control that cycles through normal, expanded, collapsed, and back to normal (`APP-PANE-STATE`). A collapsed pane shows a rail of its tab glyphs, and clicking one both expands the pane and selects that tab.

The right pane holds data about the selected definition in three tabs: Details, Demographics, and Terminology (`APP-WORKBENCH`). The selection is resolved once, in the chip at the pane's head, and every tab reads it. Every tab is always selectable, and its body shows what it has or, if it's empty, why, so the layout doesn't reflow when a tab gains content (`APP-INSPECTOR`).

### Navigation

The left pane has two tabs: Outline, which lists the definitions in published order, and Composition, a tree rooted at the populations (`SPEC-NAV-COMPOSITION`). While a scope is open, a Scope tab lists its libraries (`DOC-SCOPE-OPEN`). The nav and the document render one model, derived from the compiled ELM, so the two always agree (`APP-SPEC-MODEL`).

The nav indents each level, gives section headings a distinct size and case, and connects each heading to its rows with a vertical guide rail (`APP-NAV-DEPTH`). A text filter narrows it by what the reader types, and a filter popover by Type, Population, and Data type, with a badge on the filter icon that counts the active categories. Selecting a definition highlights its dependencies (`APP-NAV-FILTER`). Every row shows the same figure as its section in the document, with a data bar of fixed width that grows leftward from the figure. Every bar is drawn on one log scale of the evaluated subjects, so rows with equal figures line up and a criterion that finds a handful of patients still shows beside a define counted among nearly everyone. The row's title gives the figure's share of its base and says the bar is on a log scale (`APP-NAV-METRIC`).

### Open Page and Quick Switcher

The Open page, `/explorer/open`, lists the libraries of one source, so the reader can choose one to read (`APP-HOME`). A source is the picked environment's knowledge or a workspace folder that the reader browses one level at a time with a breadcrumb. The source menu lists them in two sections, Environment and Workspace folders, and describes the environment with its knowledge schema's comment, so whoever owns that schema controls the text. Changing the source browses and opens nothing (`DOC-OPEN-SAVE`). A Recent rail on the left lists recently opened libraries. Each one reopens at its own location, and the open library is marked. Neither the query nor the kind filter narrows Recent.

The main column lists the folder's subfolders, then each measure as a card, then the other libraries as a compact list. A card shows its title, then a chip for each fact its measure declares (`BIND-DISCOVER-MEASURE-FACTS`): the scoring, Higher is better or Lower is better, what one result is about (Per patient or Per encounter), and the data model. A fact the measure doesn't declare has no chip. Two lines of description, the CQL name, and the version follow, and the card's foot shows its size and its older versions as their own buttons. A query that matches only a description shows the passage around the match, marked. More info opens the card across the row, with the whole description, the CQL library and version, the data model, where it's read from, and its versions.

The quick switcher opens any library without leaving the screen (`APP-OPEN-PALETTE`). Its shortcut is ⌘K on macOS and Ctrl+K elsewhere, and its search field has focus when it opens. With no query, it lists Recent, then the source's folders, measures, and libraries. A query matches a library's name, title, and description, and a name or title match ranks first. Older versions of a library fold under the newest. The arrow keys move, Enter opens, and Escape closes and returns focus to where it was. Browse all goes to the Open page.

A library opened from a workspace folder is read as the signed-in user, a failed read shows its error (`KNOWLEDGE-FAIL-LOUD`), and nothing the Explorer opens is written back (`APP-READ-ONLY`).

### CQL Source

The Specification tab shows the logic in two views, the document and the CQL source (`APP-LOGIC-VIEW`). The CQL toggle is an icon button, pressed while the CQL source shows. Its accessible name is CQL source in both states, and its tooltip shows what a press does: Show the CQL source or Show the document. The view is in the URL: `/explorer/define` for the document, and `/explorer/cql` for the CQL source.

The CQL source shows the CQL of the open library and of every library it includes, read-only, with one card per library. The open library comes first, then an Included libraries break, then each include in the order the translator resolved them (`APP-DEP-NAV`). Each card is its full height, so the pane's scroll is the only one. The code doesn't soft-wrap, so a long line scrolls sideways inside its card, and each line is numbered. A card's header shows the library, its version, its line count, and its role, and stays pinned while its code is on screen. An include longer than 300 lines starts folded to its header and a button that opens it in full.

In the CQL source, selecting a define in the nav keeps the reader there: the define's library unfolds, and its statement is marked and scrolled into view. A heading lands on the open library's header. Switching views keeps the selected define. A define's CQL block inside the document is in [Links, Lenses, and CQL](#links-lenses-and-cql).

### Genie Panel

The Genie panel hosts Genie One's View in a full-height panel at the right edge of the workspace, over the inspector (`APP-GENIE-PANEL`). It opens from the bar's Genie button, or with Control and the backtick key.

A question starts with one `view_ask` call to the Genie One MCP server, and the View then follows the answer through its own tools. The Explorer's backend makes every call as the signed-in user (`SEC-OBO`), in an MCP Apps session it holds for that user, and forwards only the View's own tools and resource. A follow-up continues the same Genie conversation, and each turn links into Genie One. The View runs in a sandboxed frame on the Explorer App's own origin, through the MCP Apps host SDK. The frame's sandbox allows `allow-same-origin`, and its Content-Security-Policy allows `'unsafe-eval'` and the domains the View's resource declares.

Because `view_ask` takes only the question, the Explorer adds what is open to the top of the question as text, behind a removable chip: the environment, the library and version, the location, the define, the period, and the page's link (`APP-EXPLORER-URL`). Genie One reaches the agent's tools when the agent is connected (`DEPLOY-AGENT-REGISTRATION`). If the deployment didn't set the panel up, the panel says so (`DEPLOY-WITHOUT-ADMIN`).

## The Specification Document

The Specification is a measure's document, derived from its ELM, with prose from its narrative tags (`SPEC-DOCUMENT`). It presents the logic as plain-language documentation and keeps the CQL a click away, because the CQL is the authoritative source and every view is generated from it (`APP-NARRATIVE-DOC`, `APP-CQL-AUTHORITATIVE`).

The element model is defined by `explorer/server/src/cql_databricks_explorer/specification/schema/specification.xsd`, the normative contract, and tests validate the example instances against it (`SPEC-XSD`).

The document's sections, in order:

1. **Summary:** The header, the reported result, and the Overview card (`SPEC-OVERVIEW-HEADINGS`).
2. **Libraries:** The root library first, with its populations leading, then each included library as its own group (`SPEC-DEFINITIONS`).
3. **Data requirements:** The reads and the parameters (`SPEC-DATA-REQUIREMENTS`).
4. **Terminology:** The codes and the value sets (`SPEC-DERIVED-APPENDIX`).
5. **Notices & references:** The copyright notice, the disclaimer, and the citations of content a user loads (`SPEC-LICENSE`).
6. **How to read this document:** The document's own reading instructions and the scoring methodology (`SPEC-HOW-TO-READ-LAST`, `SPEC-SCORING-METHODOLOGY`).

A section with nothing to state doesn't appear. Every section, library group, and define is collapsible on its own, with a caret, and there is no control that collapses them all at once (`APP-SPEC-COLLAPSE`).

### Summary

The document opens with a header above the Summary. The header holds the kicker (the line above the title), the title, a line that gives the scoring type in words, the data model and version, the FHIR version, and the measurement period (`SPEC-DOCUMENT-HEADER`). When a run is available, a row of key figures follows the title: Initial Population, Denominator, Numerator, and the reported result. The reported result is the performance rate, which is the client's score with its own numerator and base (`SPEC-REPORTED-RESULT`, `RUN-CLIENT-MEASURE-SCORE`). The reported result shows the population legs (Initial Population, Denominator, Exclusions, and Numerator), and every population is its own bar (`SPEC-REPORTED-RESULT`).

The Overview card holds the measure's own prose, with one heading per question, all at the same level: Description, Intent, Clinical Rationale, Clinical Recommendation, Scope & Non-Goals, and Guidance (`SPEC-OVERVIEW-HEADINGS`). The Intent, Clinical Rationale, Clinical Recommendation, Scope & Non-Goals, and Guidance headings appear only when the measure states their fields. For where each field's prose comes from, see [Narrative Tags](#narrative-tags).

### Defines, Concepts, and Rules

Every define renders as a population criterion does: its prose, its own CQL, and a dependency index (`SPEC-DEFINE-SECTIONS`). Each define renders exactly once, at the lowest common dominator of the defines that reach it, so CQL structure decides where it sits (`SPEC-PLACEMENT`):

- **Concept:** A define reached at depth 1 from a population criterion in the ELM graph (`SPEC-CONCEPTS`).
- **Rule:** A define in a Concept's transitive closure, rendered flat. A define that two Concepts of one population reach becomes a Rule of that population. Functions are transparent: a function is never a Concept or a Rule, but the walk passes through it. Rules order by graph layer, then by declaration order (`SPEC-RULES`).
- **Common:** A define reached from two populations that don't reach each other, hoisted to the root.

A Rule's polarity (qualifying, disqualifying, or computational) comes from the negation parity of its ancestor chain in the ELM, plus its membership in an exclusion population, and is recorded at the reference site (`SPEC-POLARITY`). Each define's heading is its name, with a one-line gloss that says what the name leaves out, and a self-describing name may have no gloss (`SPEC-ELEMENT-GLOSS`).

Each criterion shows dependency counts in both directions, and selecting a criterion highlights both directions of its transitive closure (`APP-DEP-COUNTS`). The define nav and the document read the same graph, from the compiled ELM (`EXPLORER-SDP-NAV`). The document and the nav share one order of sections and defines, which sorts by declared order, topological order, used-by, uses, or name. Populations never sort, and they stay in eCQM reporting order (`SPEC-SHARED-ORDER`).

### Figures

An element's metric counts distinct subjects at cohort grain and distinct elements at list grain (`SPEC-METRIC`). Its form follows the ELM result type: a Boolean gives a count, and a List gives a cardinality histogram. An Interval, a Date, a DateTime, and a Time have no metric. A figure always states its base.

Each population figure is counted within the populations before it, since each population is a subset of the one before it (HL7 CQF Measures). A population define need not repeat the criteria of the one before it, so a Numerator written as "no HbA1c in the period" is also true for patients without diabetes, and counting it alone would report them. The score applies the same cascade, and the client computes it (`SPEC-POPULATION-CASCADE`, `RUN-CLIENT-MEASURE-SCORE`):

- **Proportion:** The Denominator within the Initial Population, the Exclusions within the Denominator, the Numerator within the Denominator less the Exclusions, and the Exceptions within that and outside the Numerator.
- **Ratio:** The Denominator and the Numerator within the Initial Population, and each exclusion within what it removes from.
- **Continuous Variable:** The Measure Population within the Initial Population, and its exclusions within it.

A criterion is counted among the patients who enter the population it sits under. A Common define, and any define with no declared scoring, is counted among every evaluated patient. A define section shows both `counted` and `met`, where `met` counts every evaluated patient for whom the define is true, and the share is of `counted`. The server only counts, and the client states each define's cohort from the declared scoring.

A criterion's inline figure shows what it did, for example `10,318 → 8,204 patients · 79%`, with a share bar, and the change is in neutral ink (`SPEC-ATTRITION`).

Prose can cite a small chart of a define, either `progress` (its share of its base) or `histogram` (one subject-grain cut of its patients). On a measure's scored Numerator, the heading, the nav row, `progress`, and a `{share}` figure all read the reported rate (`SPEC-INLINE-CHART`, `SPEC-POPULATION-CASCADE`), whose base also leaves out the Exceptions. A histogram draws numeric bins from low to high. Hovering over or focusing a chart opens a card with the numbers behind it.

### Data Requirements

The Data requirements section derives from the ELM's retrieves. It has one row per resource type, bound by profile and including eliminable reads, with a parameters table below (`SPEC-DATA-REQUIREMENTS`). The published resource supplies `mustSupport`, and when the resource can't be read, the section says `Data requirements unavailable: <reason>`, and the rest of the document still renders (`KNOWLEDGE-FAIL-LOUD`).

### Terminology

The Terminology section lists every code and value set the visible logic names, with its OID stated once. Every row comes from the compiled ELM, and tests fail on an OID copied by hand (`SPEC-DERIVED-APPENDIX`).

### Notices & References

The Notices & references section holds the copyright notice, the disclaimer, and the citations of content a user loads. The References list shows the citations that the content's specification gives, each linked when it has a URL. The copyright notice and disclaimer of content a user loads are shown verbatim, never summarized, because they state the terms for reproducing it, and a document without them can't be redistributed (`SPEC-LICENSE`).

### The Right Pane

The right pane's tabs show what the selected define returns, from its ELM, what it produced, and how that is distributed across subjects and elements (`APP-DATA-PROFILE`):

- **Details:** What the define returns, its top values with their shares, its null rate, and the spread of elements per subject.
- **Demographics:** Who the subjects are, by sex, age band, and the Patient's other fields. A define is stratified by its grain, subject or element, with labels, units, and notes that state the difference. The subject grain is the default, and a Boolean define never shows element cuts (`APP-PROFILE-STRATA`).
- **Terminology:** The coded values the returned records contain, grouped by path. The paths are curated for each resource type (Clinical status and Verification status on a Condition, for example), not discovered. Only a define whose value is a resource has codes, and any other define shows no sections and doesn't read codes. A failed read says `Couldn't read codes: <reason>` in the tab, and is never shown as no codes (`SPEC-TERMINOLOGY-EXTRACT`).

### Links, Lenses, and CQL

Everything is linkable and shows its code (`SPEC-ANCHOR`). Anchors use library-qualified define names, never display aliases. A source chip is a real link, and every Concept and Rule discloses the CQL at its define statement. A quoted name in the CQL can be followed to what the document renders: a define opens its lens, and a value set jumps to its row in Terminology. An unresolved name stays plain syntax (`SPEC-CQL-LINKS`).

Pressing a reference (a define, a retrieve, or a phrase in the prose) opens its lens, a 640px panel, and a press elsewhere or Escape closes it (`SPEC-REF-LENS`). A define's or a retrieve's lens shows its identity, an Open button that moves to its section, and a Pin button that hands it to the right pane, above the same Details, Demographics, and Terminology tabs (`SPEC-RETRIEVE-LENS`). A terminology lens has Open and no Pin (`SPEC-TERMINOLOGY-REF`).

A define's CQL block is closed when its section has prose and open when it has none. A citation opens it, and Expand all CQL sets every block at once (`SPEC-CQL-VIEW`, `SPEC-CQL-FOLD-ALL`). The CQL is highlighted with the same Monarch grammar as the CQL source (`SPEC-LOGIC-PANES`, `APP-GRAMMAR`). A criterion section shows a hairline margin bar on hover, and keeps it in the accent while it's selected. For the whole library's CQL, see the [CQL source](#cql-source).

### Prose and Provenance

The document shows prose from exactly two origins: the measure's CQL tags or a specification instance. Prose written into a component is forbidden, and a test fails on it (`SPEC-NO-UI-PROSE`). For where each piece of prose comes from, including the fields the measure's FHIR `Measure` resource fills in the Overview (`SPEC-MEASURE-METADATA`), see [Narrative Tags](#narrative-tags).

A Specification is an overlay on CQL. Its shape is derived from the ELM, and its prose is narrated and reviewable, so the two never share a provenance attribute (`SPEC-PROVENANCE`). Every narrative element has a provenance mark (`APP-NARRATIVE-PROVENANCE`).

## Analytics

The Analytics tab, the measure's second tab at `/explorer/analytics`, shows what is true about the measure's population (`APP-ANALYTICS`, `APP-PANE-TABS`). It reads the open measure's results from the runs and the environment's data, as the signed-in user, so Unity Catalog grants, row filters, and column masks apply (`SEC-OBO`).

When the measure opens, the page derives every question a section asks, by rule, from the compiled ELM of the measure and its included libraries, and from what the page has already derived from them (`SPEC-DATA-REQUIREMENTS`, `SPEC-CONCEPTS`). No question is written by hand for one measure, and no model writes one.

The left pane is a tree of the sections, each with its cards as rows under it (`APP-ANALYTICS-NAV`). The URL's `section` parameter holds the open section (`APP-URL-ROUTING`). Each section shows its name at the top, then its filters, then its cards.

| Section | Needs a Run | What It Shows |
|---|---|---|
| Overview | Yes | The rate, the population bars, and the rate at risk |
| Trends | No | Rolling windows and how patients moved between them |
| Breakdowns | Yes | The rate and failures by stratum |
| Compare | Yes | Two defines and the patients who meet each |
| Patient Journey | Yes | The patients, one at a time |
| Terminology | No | Value set hits in the environment's data |
| Data Fitness | No | Records by month and element coverage |

A section that needs a run reads that run's results. With no run for the environment and period, it says to refresh and shows no figure.

### Overview

Overview opens with a Headline row of tiles. The first tile, Performance rate, states the performance rate with its numerator and base (`RUN-CLIENT-MEASURE-SCORE`). The other tiles state the open gaps (the base less the numerator), the Initial Population and Exclusions counts, Rate at risk, and the days left in the measurement period. Below the headline, the Where patients stop card draws the measure's cohort flow: each population as a bar, and under each gate the criteria decisive for the patients who leave there (`APP-DECISIVE-COUNT`). A criterion is decisive for a subject when flipping only that criterion changes their outcome.

#### Rate at Risk

Overview states the band the reported rate could reach if the data's thin months filled in (`APP-RATE-AT-RISK`). To find thin months, Overview reads Data Fitness's records by month for each type a Numerator criterion reads, over the measurement period and the year before it (up to 60 months).

- **Thin Months:** A month is thin when its records are under half that type's median month in the period, and under half the same month a year earlier, so a seasonal dip isn't a gap. Only months that have ended count.
- **Unjudged Months:** A month under half the median whose year-earlier month holds no record isn't judged, and Overview lists it.
- **Types Read by a Criterion:** A criterion reads the types its own expression retrieves and those of every define and function it references, in any included library.
- **At-Risk Patients:** A patient not in the Numerator is at risk when every Numerator criterion they fail reads a type with a thin month. A patient who also fails a criterion with no thin type couldn't cross into the Numerator. In an `all-of` gate, a patient fails a criterion by not meeting it, and in an `any-of` gate, by meeting it.

The server counts the Numerator, not-met, and at-risk patients in one statement, and returns counts only. The band runs from the reported rate to the Numerator plus the at-risk patients, over the same base (`SPEC-POPULATION-CASCADE`), and it lists each criterion that widens it, with its thin types and months. With no thin month, the reported rate stands, and Overview says so. Only a proportion measure with a Numerator gate has a band.

### Trends

Trends runs the open library over a series of windows when the reader asks (`APP-ROLLING-WINDOWS`). Each window is as long as the measurement period, in whole months, and each is one ordinary run, as the signed-in user, in the page's environment, warehouse, and location (`RUN-CLIENT-DRAFT-RESULTS`). Each window is logged as a run with the trigger `sweep` (`APP-RUN-LOG`).

- **Windows:** The windows end a month apart (6, 12, or 24 of them) or a year apart, on the same season each year (3, 5, or 10 of them). The last window is the period itself. The Rolling windows card is titled Season over season when the windows step a year.
- **Short Periods:** A period shorter than 12 months steps a year apart by default. If the reader steps a month instead, the page notes that a rolling window mixes seasons.
- **Partial Months:** The server refuses a period that isn't whole months, and the page shows its error.
- **Unchanged Defines:** A define whose closure never reads the measurement period has the same result in every window, so it is computed once.
- **Scores:** No score history is kept. Each window's score is read from its own results (`RUN-CLIENT-MEASURE-SCORE`).
- **Progress:** The windows' runs stream as they go. A failed window shows why it failed, and the others still show.
- **Chart:** The chart draws each window's rate at the month it ends, with a table of the rates for screen readers.

#### Rate Movement

Two cards show the movement, Why the rate moved and Who moved. For two windows of a proportion measure, Trends shows how many patients moved between each pair of places (`APP-RATE-MOVEMENT`). A place is a landing of the Patient Journey list (`APP-MEMBER-LIST`), or Not in the Initial Population for a patient in the other window's Initial Population only. The server matches patients by id across the two windows' results, in one statement.

The Why the rate moved card splits the change in the Numerator into exact counts: the patients who left the base while they met it, the patients still in the base who stopped or started meeting it, and the patients who joined the base already meeting it. The change in the base is broken down the same way.

The Who moved card draws every pair as a Sankey diagram, with each place in the earlier window on the left and each place in the later window on the right, each as tall as its number of patients. Each pair is one band, as thick as its number of patients and in the earlier place's color, and patients who stayed are drawn faint. A matrix under the diagram states each pair's count.

### Breakdowns

#### Rate by Stratum

The Rate by stratum card scores the measure within each bin of each subject cut, the same cuts as the right pane's Demographics tab (`APP-RATE-BY-STRATUM`, `APP-PROFILE-STRATA`). The cuts are sex, the age band at the start of the period, and the Patient's other curated scalar fields. Each bin is scored by the same cascade and arithmetic as the reported rate (`SPEC-POPULATION-CASCADE`, `RUN-CLIENT-MEASURE-SCORE`), in one statement per cut, and each bin shows its own base.

A patient with no value for a cut is in that cut's `Unknown` bin. Age bands are shown from low to high, and other cuts by base, largest first, with `Unknown` last. A cut in which every patient is `Unknown` is named on one line instead of drawn. Proportion, ratio, and cohort measures are stratified, and a continuous-variable measure isn't.

#### Failure Combinations

For each gate, the Which criteria fail together card shows the exact set of sibling criteria each patient who left at that gate failed, with each set's patient count (`APP-FAILURE-COMBINATIONS`). The sets come from the cohort flow's one crosstab, don't overlap, and sum to the patients who entered the gate less those who passed (`APP-COHORT-ALGEBRA`). For a gate with more than one set, the card draws the sets as columns over a criterion-by-set matrix.

The Failure sets by group card also splits the failure sets by each subject cut, so a patient falls in the same bin in both views (`APP-FAILURE-COMBINATIONS-BY-STRATUM`). For each bin, the server counts the patients who entered the gate and the patients who failed each exact set, from the cohort flow's own CTEs, in one statement per cut. A bin's sets and its passed patients sum to its entered patients, and only counts leave the server.

The heatmap's rows are the gate's largest sets, at most 8, and its columns are the bins of the cut the reader picks. Each cell is the bin's share of patients who failed exactly that set, beside the gate's share overall. The cell is shaded orange when the bin's share is above the gate's and blue when it's below, deeper as the distance grows. A bin of fewer than 20 entered patients isn't shaded. If the selected results have no result for one of the gate's criteria, the page refuses the gate and names that criterion.

### Compare

The Compare two definitions card takes two defines of the measure's closure and, optionally, a population to count within (`APP-COMPARE-DEFINES`). In one counting statement over the run's results, it states how many patients meet the first only, both, and the second only, and the population's own size. Compare returns counts only. If the run has no result for a define, Compare refuses it and names it.

### Patient Journey

#### Patient List

The Patients card lists the patients in the Initial Population, 25 a page, beside the open patient, with the total that match (`APP-MEMBER-LIST`). The server returns at most 200 a page. Each row shows the patient's id, their landing on a proportion measure (not met, numerator, exception, excluded, or Initial Population only, by the score's cascade), and whether they meet each criterion of the Numerator gate. The rows sort by landing in that order, then by id, and on a proportion measure the list opens filtered to not met. The reader can filter by landing and search by any part of an id.

The id travels in the request body, never in a URL, on every patient read (`APP-MEMBER-DETAIL`, `APP-PATIENT-TIMELINE`, `APP-PATIENT-STANDING`, `APP-PATIENT-WINDOWS`).

#### Patient Tabs

Each patient opened from the list opens in a tab beside the list (`APP-PATIENT-TABS`). At most 8 tabs are open, and opening a ninth closes the oldest tab that isn't shown. Closing the shown tab shows its neighbor. The tabs stay while the reader moves between sections, and reset when the measure, environment, or period changes.

#### Patient Detail

For each gate, the Patient card shows whether the open patient is in its population and the criteria that kept them out or put them in (`APP-MEMBER-DETAIL`). Below the Timeline and Where they sit cards, the Result at each define card shows their result at each define the run computed, read in one statement: met or not, and the value, with a list's first 20 elements and its length. A define with no result in the run is left out, never shown as not met. A define's name opens its lens (`SPEC-REF-LENS`).

#### Peers

For each gate the open patient failed, the Patient card shows how many patients failed exactly the same set of its criteria, this patient included (`APP-PATIENT-PEERS`). The count comes from the cohort flow's failure sets (`APP-FAILURE-COMBINATIONS`). If the run has no result for this patient at one of the gate's criteria, the page shows no count.

#### Across Windows

When Trends has computed two or more windows of a proportion measure, the Across windows row of the Patient card shows the open patient's landing in each window, oldest first (`APP-PATIENT-WINDOWS`). A window that doesn't hold the patient shows them as not in the Initial Population. The server reads every window's landing for the one patient in one statement. Without the windows, the page says to compute them in Trends.

#### Timeline

The Timeline card places the open patient's records on one timeline in three bands, after the knowledge architecture of HL7 Clinical Practice Guidelines (`APP-PATIENT-TIMELINE`):

- **The Measure:** The measurement period, and how far back the logic looks.
- **The Case Features:** Each define whose ELM result is a resource, or a list of them, of a type the measure retrieves, marked where its records fall. A case feature is asserted when its own expression retrieves records, or inferred when it's built from other defines only.
- **The Records:** One lane per type the measure retrieves, with its count.

Pressing a case feature brings out the records it holds, dims the rest, and lists the defines whose expression references it. A record a define kept is filled. A record that no define kept, but whose code is in a value set the measure filters that type by, is hollow. Any other record is gray. A record with an end is drawn as a span.

A record's date is the first of the elements the CQL reads on its type as a date, found by rule from the ELM. An element is read as a date when the ELM casts or type-tests it to a date, a date-time, or an interval of them, converts it to one through FHIRHelpers, types it as such a primitive, or passes it to a timing operator. A choice element reads the column for each of those types, and a Period reads its start.

How far back the logic looks is the earliest date that any `start of` or `end of` the measurement period, less a quantity, reaches. Each type returns its latest 500 records with its full count. The page says so for a type with no data table, no `patient_id`, or no date read.

#### Care Plan

When the measure retrieves a request type, its band appears between the case features and the records (`APP-PATIENT-CARE-PLAN`). A record whose type has a `basedOn` element links to the requests it fulfills, which are read from the data as `Type/id` references. A request that a record is based on is filled and linked to that record, and a request no record is based on is hollow.

#### Evidence

The Timeline card shows this as a table captioned Evidence and when it ages out. For each record of the open patient that a define with a lookback kept, the page shows the day the record ages out of that lookback (`APP-PATIENT-EVIDENCE`):

- **Lookback:** A define's lookback is the earliest `start of` or `end of` the measurement period, less a quantity, in its expression or in the defines it references.
- **Aging Out:** The day is the record's date plus the lookback's quantity, by HL7 CQL date arithmetic. The record counts while the period's start or end, whichever the lookback reads, is on or before that day.
- **Next Period:** The page states whether the record still counts in the next period, which is the open period moved on by its own length, and the record's tooltip states the day.

At most 8 records are listed, earliest aging out first. A record that no define keeps, such as one that only an `exists` reads, has no such day.

#### Where They Sit

For each define whose ELM result is a number, a Quantity, or a list, the Where they sit card ranks the open patient's value among the Initial Population patients who have one, for at most 12 defines (`APP-PATIENT-STANDING`). A Quantity ranks by its value, and a list by its length. The page shows how many patients are below, equal, and in all, the range, and a 20-bin histogram with the patient's bin marked. The percentile is the share below plus half the share equal.

Under each value, the page shows every threshold the CQL compares the define with. A threshold is a `<`, `<=`, `>`, or `>=` comparison between a number or quantity written in the CQL and the define, its `value`, or its `Count`, on either side and through FHIRHelpers conversions. For each threshold, the page identifies the define the comparison is written in, the patient's distance from the threshold, and whether the comparison holds. A threshold in a different unit from the patient's value is left out.

### Terminology

The Terminology section reads each coded element the measure filters by a value set, from the reads the page derives (`APP-VALUESET-HITS`, `SPEC-DATA-REQUIREMENTS`). For each element, it counts the coded values on the environment's records of that type, by code system, and marks whether any value set read there holds codes of that system.

For each value set, the Code system mix card counts, by code system, the codes its expansion holds and the records that have one, drawn as one stacked bar of hits over a thin bar of codes. For the value set and element picked at the top, the Hits by code card lists the codes of the expansion that the data contains, at most 50 by records, with each one's share and the running share. It also gives the records on the remaining codes, and the count of codes no record has. The expansion is the one a run reads (`LANG-VALUESET-VERSION`). Counts are records in the environment, not patients of the measure. The page says so for an element that isn't a CodeableConcept or a type with no data table, and the other elements still show.

### Data Fitness

Data Fitness reads the environment's data, not a run's results, for each type the measure retrieves (`APP-DATA-FITNESS`):

- **Records by Month:** Over the 12, 24, or 36 months to the period's end. Each month is shaded against that type's own median month, and a month under half of it is marked.
- **How Full Each Element Is:** The share of the type's records that hold a value at each element the measure reads (`SPEC-DATA-REQUIREMENTS`). A choice element is covered by any of its columns, and a list when it holds at least one item. The card's type headings give the span of each type's dates, read the same way as the Patient Journey timeline's.

When the logic looks back before the period, the History the logic needs card states how many patients have a record on or before the earliest date it reaches, keyed by the data tables' `patient_id` (`DATA-SUBJECT-KEY`). Counts are records and patients of the environment, read as the signed-in user, and only counts reach the browser. The page says so for a type with no data table or no rows, and the other types still show.

## Narrative Tags

The Specification's prose comes from annotation tags in the CQL (`SPEC-NARRATIVE-TAGS`, `APP-NARRATIVE-TAGS`). This section covers how the server parses, checks, and serves them.

### How a Tag Gets into the Page

To write tags, follow the [clinical-explain skill](../../agent/skills/clinical-explain/SKILL.md), which holds the authoring rules and the forms of prose (`SPEC-NARRATIVE-DEVICES`, `SPEC-EXPLAIN-VOICE`).

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the next tag or the end of the comment, over as many lines as it needs. The CQL specification allows any valid identifier as a tag name, so the vocabulary is open, and the Explorer ignores a tag it doesn't recognize.

| Placement | Tag Sits Above | Reaches |
|---|---|---|
| Root | the `library` declaration | the whole measure, in the Overview |
| Element | a `define` | that one population criterion, Concept, or Rule |

Root tags fill the Overview: `@description`, `@intent`, `@clinicalRationale`, `@clinicalRecommendation`, `@scope`, `@nonGoal` (repeatable, one item each), `@guidance`, and `@howToRead`. A measure library (one that declares `Initial Population`) must write `@description`, `@intent`, `@scope`, and `@howToRead`. Element tags fill a define's section: `@title`, `@description`, `@rationale`, `@guidance`, and `@comment`. `@comment` is a standard cqframework tag. It renders as a separate field under the description and has no element of its own in the Specification.

The translator writes tags to `annotation[].t[]` as `{name, value}` pairs. The server parses them once, in `explain/narrative.py`, and returns the result beside the ELM, as `narratives`, from `/api/explorer/translate`. The client renders what it receives and never parses a tag (`SPEC-NARRATIVE-NOTATION`).

### Where the Prose Comes From

There are two sources, applied field by field, in this order:

1. **The CQL Tags:** Root tags fill the Overview, and element tags fill each define's section. A tag wins the field it fills, and the losing text is dropped rather than kept beside the winner.
2. **The Measure's FHIR `Measure` Resource:** Where the CQL has no root tag for a field, the server quotes the resource's field verbatim, attributed to `Measure.publisher` (`SPEC-MEASURE-METADATA`). `description` fills `description`, `purpose` fills `intent`, `rationale` fills `clinicalRationale`, `clinicalRecommendationStatement` fills `clinicalRecommendation`, and `usage` fills `guidance`. The resource covers only the Overview, so Concepts and Rules get prose from CQL tags or have none.

Both sources are `authored` prose, and the page shows no other kind (`APP-NARRATIVE-PROVENANCE`). A library with no tags and no `Measure` resource shows no prose. Derived content, such as structure, polarity, and metrics, never includes prose, and there is no Explain toggle that would generate it (`DOC-EXPLAIN-REMOVE`).

### References

A tag value is markdown in the dialect of `explorer/web/src/specification/markdown.tsx`, plus `#` references to CQL's own identifiers. Names with spaces go in backticks (`SPEC-NARRATIVE-NOTATION`). The parser turns each reference into an element that the Specification XSD defines (`SPEC-XSD`).

| Reference | Notation | Renders |
|---|---|---|
| Define | `[phrase](#Name)`, or `Library.Name` when qualified (`SPEC-DEFINE-REF`) | the phrase, which opens the define's lens. An unresolved reference is prose |
| Figure | `#Name` in a tag (`SPEC-METRIC-REF`) | the define's own figure. An unresolved reference renders the absence mark |
| Parameter | a bare `` #`Measurement Period` `` (`SPEC-PARAMETER-REF`) | the dialed value, such as 2026. It needs no run. An unresolved reference renders nothing |
| Read | `[phrase](#[ConditionEncounterDiagnosis])`, with an optional value set (`SPEC-READ-REF`) | the phrase, bound to the retrieve the define makes, by the type name as written |
| Value set or code | `[phrase](#Name)` (`SPEC-TERMINOLOGY-REF`) | the phrase, resolved against the filtered terminology set. The OID never reaches the instance |
| Line link | `[phrase](#L3-5)` (`SPEC-INLINE-ANCHOR`) | a line chip after the claim, which opens the define's CQL with those lines marked |

Each define, read, terminology, and line-link reference has its own `sourceSpan`. A phrase bound to a define, value set, or read that the define uses directly gets the line of that use from the ELM (`SPEC-INLINE-ANCHOR`).

The server derives the reference set that a narrative resolves against from the ELM, one per library in the closure, and returns it from `/api/explorer/translate`. The client uses that set and doesn't derive it again (`SPEC-EXPLAIN-INPUTS`).

Charts have no numbers of their own. The client fills a `progress` or `histogram` chart from the run, with figures from the metric set or the data profile (`SPEC-INLINE-CHART`). The parser reports a `sparkline` chart as an authoring error.

### Translator Limits

The cqframework translator splits tag values in ways the notation has to avoid. The ELM has already lost the text by the time the Explorer reads it, so the check reads the raw comment text for the first three constructs below. The fourth ends the comment itself, so it can't appear in tag text at all.

| In Tag Text | What the Translator Does | Write Instead |
|---|---|---|
| a double quote `"` | keeps only the text from the first quote to the end of that line | backtick names, `` `Has Hypertension` `` |
| an `@` inside text | ends the tag there | "at" |
| a line starting with `*` | drops the `*` as comment decoration | `-` bullets |
| `*/` | ends the comment | nothing |

Single quotes, braces, brackets, backticks, `#`, `\`, pipes, blank lines, and continuation lines survive as written.

### The Narrative Check

`check()` in `explain/narrative_check.py` takes a compiled closure and its CQL sources and returns findings. `explorer/scripts/check-narratives.sh [folder]` compiles a folder and runs the check, and a test runs it over every library in `examples/measures/` except `FHIRHelpers` (`SPEC-NARRATIVE-CHECK`). Each finding includes its rule:

| Rule | Fails When |
|---|---|
| `reference` | the parser reports an error, such as a reference that doesn't resolve, an unknown parameter, a line link outside its define, or an unsupported chart |
| `coverage` | a decision line of a define (`where`, `such that`, a comparison, or a timing bound) has no link in that define's prose (`SPEC-EXPLAIN-ACCOUNTING`) |
| `figure` | a define that has a metric doesn't cite its own figure or chart |
| `description` | a define has no `@description` |
| `overview` | a measure library lacks `@description`, `@intent`, `@scope`, or `@howToRead` |
| `vocabulary` | prose uses a word or phrase on the check's banned lists (`BANNED_WORDS`, `BANNED_PHRASES`) |
| `tag-text` | the raw tag text holds a construct the translator cuts |

### Settled Choices

- **Line Ranges:** A range is counted by hand and breaks when the define is reformatted. Ranges stay, because the check fails when a range falls outside its define and when a decision line has no link, so drift shows up as a failure.
- **Reads by Type:** A read is named by its type, with an optional value set. In most defines, the type alone identifies one read, and the value set tells apart two reads of one profile.
- **Parsing on the Server:** The parser and the check run on the server. They have no dependency on an editor, so the same tags can be parsed and checked outside the page.
- **Plain Comments:** A plain comment isn't prose. The Explorer reads only `t[]` and skips `s`, the source narrative, so a plain comment above a define doesn't show on the page (`SPEC-COMMENT-NARRATION`). The translator attaches a comment block to the declaration below it even when the block is about something else, so only a tag can tie a note to its declaration.

## The Run Log

In a shared deploy, every Explorer run is logged to two Delta tables in `<explorer_catalog>.explorer` (`APP-RUN-LOG`). An operator can see who ran what, on which data and warehouse, which defines were computed or reused, how long each step took, and any errors. The log holds no CQL, patient data, or result values. A sandbox keeps no run log (`DEPLOY-SANDBOX`), and `/api/health` says so.

`explorer.runs` has one row per run, with the user, the measure, the environment, the measurement period, the warehouse, what started the run, its timings, its status, and any error. `explorer.run_steps` has one row per define, with whether it was computed, reused, or cancelled and why, its result table, and its warehouse statement ID. The column definitions are `RUN_COLUMNS` and `STEP_COLUMNS` in `explorer/server/src/cql_databricks_explorer/specification/run_log.py`.

Query the two tables with SQL or a dashboard. For a computed step's profile, rows, and cost, join `explorer.run_steps.statement_id` to `system.query.history.statement_id`.

The group set in `run_log_readers_group` can read both tables, and the Explorer App's service principal writes to them. The bundle sets the `explorer` schema's whole grant list, so the next deploy revokes a grant made on it by hand. In a shared deploy, `scripts/deploy/provision-run-log.py` creates both tables and fails if their columns differ from the definition. For `explorer_catalog`, `run_log_readers_group`, and the other deploy settings, see [Deploy](../../docs/deploy.md).

The App only inserts. It writes in the background, so logging never delays a run, and a failed write is logged at `ERROR` with the run ID (`DEC-RUN-LOG-FAILURE`).

## Links

The address bar always links to what is on screen (`APP-EXPLORER-URL`). The view is the path: `open`, `define`, `cql`, or `analytics`. Every query parameter is optional.

| Parameter | Sets |
|---|---|
| `env` | The environment, by name. The default environment when absent |
| `at` | The location (`RUN-ADDRESS-LOCATION`) |
| `open` | The library, as `Name@version`, or `Name` for its newest version (`KNOWLEDGE-LINK-IDENTIFIER`) |
| `crit` | The selected define |
| `nav` | The left pane's tab: `outline`, `composition`, or `scope` |
| `section` | The Analytics section |
| `mode` | The execution mode a link opens in. `static` is None, with no computed data. `deck` is the Test Deck, the offline run of 60 synthetic subjects (`deck-001` to `deck-060`) that `POST /api/explorer/sample-run` generates in `sample_deck.py`. The Explorer reads it once, when it opens, and then drops it from the address. The compute menu offers only None |

Picking an environment writes `env`, and picking the default removes it. The environment is kept nowhere else. A link to an environment the reader can't see, or to a library the location doesn't hold, fails in the page, which shows what the link named and, for an environment, lists the ones the reader can see. Whoever opens a link runs it as themselves, on the data they can read, and Refresh's tooltip says so. Every path under a module is that module's, so a reload or a shared link opens the same screen (`APP-MODULE-URLS`).
