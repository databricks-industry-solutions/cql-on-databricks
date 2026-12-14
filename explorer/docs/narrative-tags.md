# Narrative tags

The CQL annotation vocabulary for the Specification's prose (`SPEC-NARRATIVE-TAGS`), and the notation an
author writes inside a tag (`SPEC-NARRATIVE-NOTATION`). Each piece of prose the Specification shows has a
named home: a CQL annotation tag. This document lists the tags, the Specification element each one fills
(`explorer/server/src/cql_databricks_explorer/schema/specification.xsd`), what the reader sees, and how to
write links to the CQL, bound references, figures and small charts in the tag text.

The skill for writing them is `agent/skills/clinical-explain/SKILL.md`. The check that holds them to the
rules is `explorer/scripts/check-narratives.sh` (`SPEC-NARRATIVE-CHECK`).

## How a tag gets into the CQL

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the
next tag or the end of the comment, over as many lines as it needs. The CQL spec allows any valid
identifier as a tag name, so the vocabulary is open. A tag the Specification Explorer does not recognise is ignored,
never guessed at.

```cql
/*
@description: Adults 18 to 85 with hypertension whose most recent blood pressure in the period is below
  140/90 mmHg.
@intent: Move more patients with hypertension to a controlled blood pressure.
*/
library HypertensionBPControl version '1.0.0'
```

| Placement | Tag sits above | Reaches |
|---|---|---|
| Root | the `library` declaration | the whole measure, in the Overview |
| Element | a `define` | that one population criterion, Concept or Rule |

The translator writes tags into `annotation[].t[]` as `{name, value}` pairs. Root tags land on the
library's annotation, element tags on the statement's. The server reads both from the ELM, parses them
once and sends the result with the ELM (`narratives` on `/api/translate`). The client renders what the
server parsed and never parses a tag.

## Root-level tags: the Overview

Root tags fill the Overview, in this order. A CQL tag wins over the measure's FHIR `Measure` resource,
field by field (see "Where the prose comes from").

| Tag | Specification element | Page section | Answers |
|---|---|---|---|
| `@description` | `Overview/Description` | Description | What the measure computes, in one paragraph. |
| `@intent` | `Overview/Intent/Statement` | Intent | Why the measure exists: the outcome it is meant to move. |
| `@clinicalRationale` | `Overview/Intent/ClinicalRationale` | Clinical Rationale | The clinical reasoning: evidence, guideline, why this threshold or interval. |
| `@clinicalRecommendation` | `Overview/Intent/Recommendation` | Clinical Recommendation | The guideline text the measure implements. |
| `@scope` | `Overview/ScopeNonGoals/InScope` | Scope & Non-Goals | What the measure covers. |
| `@nonGoal` | `Overview/ScopeNonGoals/NonGoal` | Scope & Non-Goals, one item each | One thing the measure does not do. Repeatable, one per tag. |
| `@guidance` | `Overview/Guidance` | Guidance | The author's instructions for applying the measure. |
| `@howToRead` | `Overview/HowToRead` | How to read this document, at the end of the document | How to read this document. |

No `@nonGoal` tags means nobody wrote any down, not that there are none. The page then omits the list. A
measure library (one that declares `Initial Population`) writes `@description`, `@intent`, `@scope` and
`@howToRead` itself, and the check fails without them.

Overview prose takes the whole notation except a link to lines: an Overview field is about the measure,
not about lines of one define.

## Element-level tags: populations, Concepts and Rules

Population criteria, Concepts and Rules are all CQL defines (`SPEC-CONCEPTS`, `SPEC-RULES`), so they take
the same tags.

| Tag | Specification element | Rendered as | Answers |
|---|---|---|---|
| `@title` | `Title` | the heading | The clinician-facing name, when the define name doesn't read well. |
| `@description` | `Narrative` / `Rule/Text` | the lede | What this is, in one or two sentences. |
| `@rationale` | `Rationale` | Why this matters | Why it exists clinically. |
| `@guidance` | `Guidance` | How to read it | How to read it correctly: inclusive boundaries, missing values, tie-breaks, the common misreading. |
| `@comment` | none | Author's note | Whatever else the author wrote. |

`@description`, `@rationale` and `@guidance` are three different questions: what, why, and how to read it.
A reviewer needs all three to check a criterion without opening the code. `@title` is plain text.

`@comment` is a standard cqframework tag. It renders under the description, as a separate field. It has
no Specification element. A section with any prose keeps its CQL block closed under it, and a section with
none opens it (`SPEC-CQL-VIEW`).

## The notation (`SPEC-NARRATIVE-NOTATION`)

A tag value is markdown in the dialect of `explorer/web/src/markdown.tsx`, plus references that start with
`#`. One dialect serves the tags and the `Measure` resource's FHIR `markdown` fields, so an Overview field
reads the same whichever source it comes from.

### Markdown

| Construct | Write | Notes |
|---|---|---|
| Paragraph | a blank line between paragraphs | A single line break is a space. |
| Bold | `**words**` | |
| Inline code | `` `Interval[18, 85]` `` | Quoted CQL. Not checked for vocabulary. |
| Link | `[guideline](https://example.org)` | http(s) only. |
| Bulleted list | `- item` | One line per item. Never `*`: see "What the translator cannot carry". |
| Numbered list | `1. item` | The numbers carry no order of evaluation (`SPEC-RULES`). |
| Pipe table | `\| a \| b \|` then `\|---\|---\|` | A code table. Cells take no references. |
| Fenced code | three backticks on their own lines | Verbatim. No reference inside it resolves. |

Headings, block quotes, images, nested lists and raw HTML render as the characters typed. The renderer
emits no HTML.

### References

A `#` followed by a CQL identifier refers to that declaration. A name with spaces uses CQL's backtick
form, `` `Has Hypertension` ``. A name without spaces may be written bare, `#Numerator`. The double-quote
form `"Has Hypertension"` cannot be used, because the translator cuts a tag at a double quote.

| Device | Write | Reader sees | Data |
|---|---|---|---|
| Figure | ``#`Numerator` `` | the count, from the run | the define's metric (`SPEC-METRIC-REF`) |
| Share | ``#`Numerator`{share}`` | the count as a share of its base; on the scored `Numerator`, the reported rate | the define's metric and its base, or the score (`SPEC-INLINE-CHART`) |
| Element grain | ``#Common.`Qualifying Encounters`{element}`` | the count of records rather than patients | the define's element metric |
| Progress | ``#`Numerator`{progress}`` | a small bar: the share against its base; on the scored `Numerator`, the reported rate | the define's metric and its base, or the score (`SPEC-INLINE-CHART`) |
| Histogram | ``#`Denominator`{histogram by=age}`` | a small distribution of the define's patients | the define's data profile (`SPEC-INLINE-CHART`) |
| Bound phrase | ``[a hypertension diagnosis](#`Has Hypertension`)`` | the words, linked to the define | the ELM (`SPEC-DEFINE-REF`) |
| Terminology | ``[essential hypertension](#`Essential Hypertension`)`` | the words, linked to the value set or code | the ELM (`SPEC-TERMINOLOGY-REF`) |
| Parameter | ``the [](#`Measurement Period`) measurement period`` | the parameter's current value, "CY 2026" | the execution parameters (`SPEC-PARAMETER-REF`) |
| Read | ``[the problem list](#[ConditionProblemsHealthConcerns])`` | the words, linked to the read | the ELM retrieve (`SPEC-READ-REF`) |
| Read, one filter | ``[the problem list](#[ConditionProblemsHealthConcerns: `Essential Hypertension`])`` | as above, for the read with that value set | the ELM retrieve |
| Link to lines | ``[readings in the period](#L3-5)`` | a line chip, `L3–5`, that opens the CQL with the lines marked | the define's body (`SPEC-INLINE-ANCHOR`) |

The rules:

- **Names resolve as in CQL.** An unqualified name means the library the tag is written in.
  ``Common.`Qualifying Encounters` `` means the library included as `Common`. A tag always belongs to one
  library, so a reference cannot land on a same-named declaration elsewhere in the include closure.
- **The kind comes from the declaration.** A define, value set, code and parameter cannot share a name in
  one CQL library, so the author never says which kind a name is.
- **A bare reference is for things with no words of their own:** figures, charts and a parameter's value.
  A phrase that names something uses the link form, so the reader sees "a hypertension diagnosis", not the
  declared name. A parameter's value uses empty link text, `[](#`Measurement Period`)`, or a bare
  reference.
- **Parameters go in braces** after the reference: `share` or `count` (the default), `element` or
  `subject` (the default), a chart kind (`progress`, `histogram`), and `key=value` for the rest (`by=age`).
  An unknown parameter is an authoring error.
- **A read uses CQL's retrieve form,** with the type name the CQL writes, `#[ConditionProblemsHealthConcerns]`.
  It resolves to a retrieve this define makes (or, in an Overview tag, this library makes). Add the value
  set, ``#[ConditionProblemsHealthConcerns: `Essential Hypertension`]``, when the define reads one profile
  twice with two filters.
- **A line link follows GitHub's line-anchor style,** `#L4` or `#L2-5`, counted in the define's own body:
  line 1 is the first line after `define "…":`. One line or one contiguous range. Two places are two
  links, never one widened range. A line link needs link text.
- **The server adds the line for a bound phrase.** A phrase bound to a define, a value set or a read that
  this define uses directly gets the line of that use, so it carries its own citation.
- **`\#` is a literal `#`.** `#` followed by a space or a digit is not a reference, so "#1 cause" stays text.
- **A reference cannot sit inside bold, inline code or a table cell.**
- **Write the sentence so it reads when a reference resolves to nothing.** With no run, a figure or chart
  shows the absence mark. ``#`Numerator`{share} of patients have readings at goal`` reads with the figure
  missing. ``the result is #`Numerator` `` does not.

Each form parses to an inline element the XSD already defines (`SPEC-XSD`): `MetricRef`, `ConceptRef` and
`RuleRef`, `TerminologyRef`, `ParameterRef`, `Read`, and a `sourceSpan`. The chart references
(`SPEC-INLINE-CHART`) are the one new kind. The notation is a way to write the model, not a second one.

### Include and Exclude blocks

A list marker on its own line, directly above a list, states the list's kind and quantifier:

```
@description: The patient is in the denominator when they meet the initial population and:
  {include all}
  - [a qualifying visit](#`Qualifying Encounters`) in the period
  - [a hypertension diagnosis](#`Has Hypertension`) by June 30
```

| Marker | Kind | Quantifier, as the reader sees it |
|---|---|---|
| `{include all}` | Include | All of these |
| `{include any}` | Include | Any one of these |
| `{exclude all}` | Exclude | All of these |
| `{exclude any}` | Exclude | Any one of these |
| `{all}`, `{any}` | plain list | All of these, Any one of these |

A list with no marker is a plain list with no quantifier. Code tables are pipe tables.

### Charts carry no numbers

A chart names a define and a kind, and the client fills it from the run, as it fills a figure. One series,
on the app's chart ramp. Hovering or focusing a chart opens a card with the numbers behind it. The author adds every figure and chart. Nothing is inserted automatically, and
nothing is generated on the page.

| Chart | Answers | Data source |
|---|---|---|
| `progress` | How much of the base? | The define's count and its base, from the metric set the document already reads (`SPEC-METRIC-REF`, `SPEC-ATTRITION`). On the scored `Numerator` of a rate, the reported rate (`SPEC-REPORTED-RESULT`). Sized to sit in a line of text. |
| `histogram` | How is this spread? | One cut of the define's patients from its data profile (`APP-DATA-PROFILE`, `APP-PROFILE-STRATA`): `by=age` (age band at the start of the period) or `by=sex`, or any other subject-grain cut the profile serves. Bins are the profile's own, drawn in axis order when their labels are numeric. The profile is read from the same evaluation as the figures. With no run, or a cut the profile does not serve, the chart shows the absence mark. |
| `sparkline` | How is this moving? | Not built. It needs the same figure for each measurement period, and nothing stores per-period results: each period would be a full evaluation per page view. The parser reports it as an authoring error until such a source exists. |

### What the translator cannot carry

The CQL translator (cqframework `cql-to-elm` 4.8.0) splits tag values in ways the notation must avoid.
Each was found by compiling a test library. `SPEC-NARRATIVE-CHECK` reads the raw comment text and fails on
each of them, because the ELM has already lost the text.

| In tag text | What the translator does | Write instead |
|---|---|---|
| a double quote `"` | keeps only the text from the first quote to the end of that line | backtick names, `` `Has Hypertension` `` |
| an `@` inside text | ends the tag there | "at" |
| a line starting with `*` | drops the `*` as comment decoration | `-` bullets |
| `*/` | ends the comment | nothing |

Single quotes, braces, brackets, backticks, `#`, `\`, pipes, blank lines and continuation lines survive as
written. A test compiles a library and gets the notation back from `annotation[].t[]` byte for byte.

### Settled choices

- **Line ranges stay.** A range is counted by hand and breaks when the define is reformatted. CQL has no
  named sub-expressions to link to instead, and the alternative (a phrase bound to a declaration) already
  carries its line from the ELM. The check fails when a range falls outside its define, and when a decision
  line has no link, so drift is loud.
- **A read is named by its type, with an optional value set.** The type alone names one read in most
  defines. The value set tells apart two reads of one profile.
- **Parsed once, on the server.** The parser (`explain/narrative.py`) and the check
  (`explain/narrative_check.py`) are server-side functions with no dependency on any editor. The client
  renders segments and does not parse tags again. A future writer (a Genie agent, an editing view) can
  write and check the same tags with the same functions.

## Provenance

Every prose element has a `provenance` attribute.

| Value | Means | Shown as |
|---|---|---|
| `authored` | A person or organisation asserted it: a tag in the CQL, or a field of the measure's FHIR `Measure` resource (`SPEC-MEASURE-METADATA`). | a byline naming the author, for the resource's fields |
| `derived` | Built from the CQL: structure, polarity, metrics, source links. Never prose. | no mark |

The page shows only `authored` prose (`DOC-EXPLAIN-REMOVE`). The schema still has a `narrated` value, but
nothing the Specification Explorer serves carries it, and the page refuses to render it (`NarratedRun` in
`MeasureNarrative.tsx`). Genie One explains a measure on request, in the Genie panel or in Genie One itself,
and nothing it writes reaches the page. The Specification Explorer reads tags and never writes them (`APP-READ-ONLY`,
`APP-NARRATIVE-TAGS`).

## Where the prose comes from

There are two sources, applied field by field in one order.

### The CQL tags

Root tags fill the Overview and element tags fill each define's section, parsed as described above.

### The measure's FHIR resource (`SPEC-MEASURE-METADATA`)

The server reads the measure's published `Measure` resource from tagged knowledge
(`Corpus.measure_resource`). It quotes these fields verbatim as `authored`, attributed to
`Measure.publisher` (`specification/measure_metadata.py`):

| `Measure` field | Slot (`sourceTag`) |
|---|---|
| `description` | `description` |
| `purpose` | `intent` |
| `rationale` | `clinicalRationale` |
| `clinicalRecommendationStatement` | `clinicalRecommendation` |
| `usage` | `guidance` |

The resource covers the Overview only. It has no field for a single define, so Concepts and Rules come from
CQL tags or have no prose.

### Precedence

CQL tag, then FHIR resource, field by field. The losing text is dropped, not kept beside the winner. A
library with no tags and no `Measure` resource shows no prose.

## Narrative devices (`SPEC-NARRATIVE-DEVICES`)

The forms an authored narrative takes. They come from how published measure specifications are commonly
written. A checkable device turns a claim into something a test can compare with the ELM.

| Device | What it is | Checkable |
|---|---|---|
| Fixed frame | Every criterion answers the same questions in the same order. | yes |
| Include / Exclude blocks | Two lists, never one mixed paragraph, each with its quantifier. Polarity is `SPEC-POLARITY`. | yes |
| Named set reference | Name the value set, don't list its codes inline. Codes live in the Appendix. | yes |
| Code table | code, display, system, one row each. | yes, against the ELM literal |
| Anchored timing | Every date says what it is anchored to. | partly |
| Inclusivity and units | "40 to 75 inclusive", "strictly below 100". | yes |
| Note on the known misreading | The mistake people make. This is what `@guidance` is for. | no |
| Interpretation direction | "A higher rate indicates better quality", from `Measure.improvementNotation`. | yes |
| Exclusion vs exception | Denominator exclusion and denominator exception are different population kinds. | yes |
| Numerator / denominator symmetry | Both stated in the same shape. | yes |
| Cited figure and small chart | A figure, progress bar or histogram from the run, never a typed number. | yes |
| Timeline figure | The measurement period and look-back, to scale. | yes |
| Worked example | One patient walked through the criterion. | no |

Avoid these:

- Numbered steps where order isn't real. ELM has no evaluation order for `A and not B` (`SPEC-RULES`).
- A bulleted rule list with no coverage check. A list reads as complete.
- Prose that mixes inclusion and exclusion in one sentence.
- Paraphrased function names. Quote the function's own `@description`, or show the bare name.

## The check (`SPEC-NARRATIVE-CHECK`)

`check()` in `explain/narrative_check.py` takes a compiled closure and its CQL sources and returns
findings. `explorer/scripts/check-narratives.sh [folder]` compiles a folder and runs it. A test runs it
over every library in `examples/measures/` except `FHIRHelpers`. It fails when:

| Rule | Fails when |
|---|---|
| `reference` | a reference does not resolve, takes an unknown parameter, or a line link points outside its define |
| `coverage` | a decision line of a define (`where`, `such that`, a comparison, a timing bound) has no link in that define's prose |
| `figure` | a define that has a metric does not cite its own figure or chart |
| `description` | a define has no `@description` |
| `overview` | a measure library lacks `@description`, `@intent`, `@scope` or `@howToRead` |
| `vocabulary` | prose uses a word from the skill's checked implementation list, or a banned phrase |
| `tag-text` | the raw tag text holds what the translator cannot carry |

## Free-text comments (`SPEC-COMMENT-NARRATION`)

An ELM `Annotation` carries two things:

| Field | Holds |
|---|---|
| `t[]` | `{name, value}` tag pairs |
| `s` | the source narrative: the declaration's text, including the comment block above it |

`annotation[]` also holds `CqlToElmInfo` and `CqlToElmError` entries. Filter on `type == "Annotation"`.

The Specification Explorer reads only `t[]`. It skips `s`, so a plain comment above a define is not shown as prose.
The translator attaches the comment block before a declaration even when the block is about something
else, and only a tag says which declaration it belongs to. `SPEC-COMMENT-NARRATION` describes reading `s`:
a comment block with no blank line before the declaration documents it, and one separated by a blank line
is a file-level note and is dropped. That reading is not built.

## Requirements

| ID | Where |
|---|---|
| `SPEC-NARRATIVE-TAGS` | this document |
| `SPEC-NARRATIVE-NOTATION` | "The notation" |
| `SPEC-INLINE-CHART` | "Charts carry no numbers" |
| `SPEC-NARRATIVE-CHECK` | "The check" |
| `SPEC-MEASURE-METADATA` | "The measure's FHIR resource" |
| `DOC-EXPLAIN-REMOVE` | "Provenance" |
| `SPEC-NARRATIVE-DEVICES` | "Narrative devices" |
| `SPEC-COMMENT-NARRATION` | "Free-text comments" |
