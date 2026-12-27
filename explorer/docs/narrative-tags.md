# Narrative Tags

The Specification's prose comes from annotation tags in the CQL (`SPEC-NARRATIVE-TAGS`, `APP-NARRATIVE-TAGS`). This page covers how the server parses, checks, and serves them. To write tags, follow the [clinical-explain skill](../../agent/skills/clinical-explain/SKILL.md), which holds the authoring rules and the forms of prose (`SPEC-NARRATIVE-DEVICES`, `SPEC-EXPLAIN-VOICE`).

## How a Tag Gets into the Page

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the next tag or the end of the comment, over as many lines as it needs. The CQL specification allows any valid identifier as a tag name, so the vocabulary is open, and the Explorer ignores a tag it doesn't recognize.

| Placement | Tag Sits Above | Reaches |
|---|---|---|
| Root | the `library` declaration | the whole measure, in the Overview |
| Element | a `define` | that one population criterion, Concept, or Rule |

Root tags fill the Overview: `@description`, `@intent`, `@clinicalRationale`, `@clinicalRecommendation`, `@scope`, `@nonGoal` (repeatable, one item each), `@guidance`, and `@howToRead`. A measure library (one that declares `Initial Population`) must write `@description`, `@intent`, `@scope`, and `@howToRead`. Element tags fill a define's section: `@title`, `@description`, `@rationale`, `@guidance`, and `@comment`. `@comment` is a standard cqframework tag. It renders as a separate field under the description and has no element of its own in the Specification.

The translator writes tags to `annotation[].t[]` as `{name, value}` pairs. The server parses them once, in `explain/narrative.py`, and returns the result beside the ELM, as `narratives`, from `/api/explorer/translate`. The client renders what it receives and never parses a tag (`SPEC-NARRATIVE-NOTATION`).

## Where the Prose Comes From

There are two sources, applied field by field, in this order:

1. **The CQL Tags:** Root tags fill the Overview, and element tags fill each define's section. A tag wins the field it fills, and the losing text is dropped rather than kept beside the winner.
2. **The Measure's FHIR `Measure` Resource:** Where the CQL has no root tag for a field, the server quotes the resource's field verbatim, attributed to `Measure.publisher` (`SPEC-MEASURE-METADATA`). `description` fills `description`, `purpose` fills `intent`, `rationale` fills `clinicalRationale`, `clinicalRecommendationStatement` fills `clinicalRecommendation`, and `usage` fills `guidance`. The resource covers only the Overview, so Concepts and Rules get prose from CQL tags or have none.

Both sources are `authored` prose, and the page shows no other kind (`APP-NARRATIVE-PROVENANCE`). A library with no tags and no `Measure` resource shows no prose. Derived content, such as structure, polarity, and metrics, never includes prose, and there is no Explain toggle that would generate it (`DOC-EXPLAIN-REMOVE`).

## References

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

## Translator Limits

The cqframework translator splits tag values in ways the notation has to avoid. The ELM has already lost the text by the time the Explorer reads it, so the check reads the raw comment text for the first three constructs below. The fourth ends the comment itself, so it can't appear in tag text at all.

| In Tag Text | What the Translator Does | Write Instead |
|---|---|---|
| a double quote `"` | keeps only the text from the first quote to the end of that line | backtick names, `` `Has Hypertension` `` |
| an `@` inside text | ends the tag there | "at" |
| a line starting with `*` | drops the `*` as comment decoration | `-` bullets |
| `*/` | ends the comment | nothing |

Single quotes, braces, brackets, backticks, `#`, `\`, pipes, blank lines, and continuation lines survive as written.

## The Check

`check()` in `explain/narrative_check.py` takes a compiled closure and its CQL sources and returns findings. `explorer/scripts/check-narratives.sh [folder]` compiles a folder and runs the check, and a test runs it over every library in `examples/measures/` except `FHIRHelpers` (`SPEC-NARRATIVE-CHECK`). Each finding names its rule:

| Rule | Fails When |
|---|---|
| `reference` | the parser reports an error, such as a reference that doesn't resolve, an unknown parameter, a line link outside its define, or an unsupported chart |
| `coverage` | a decision line of a define (`where`, `such that`, a comparison, or a timing bound) has no link in that define's prose (`SPEC-EXPLAIN-ACCOUNTING`) |
| `figure` | a define that has a metric doesn't cite its own figure or chart |
| `description` | a define has no `@description` |
| `overview` | a measure library lacks `@description`, `@intent`, `@scope`, or `@howToRead` |
| `vocabulary` | prose uses a word or phrase on the check's banned lists (`BANNED_WORDS`, `BANNED_PHRASES`) |
| `tag-text` | the raw tag text holds a construct the translator cuts |

## Settled Choices

- **Line Ranges:** A range is counted by hand and breaks when the define is reformatted. Ranges stay, because the check fails when a range falls outside its define and when a decision line has no link, so drift shows up as a failure.
- **Reads by Type:** A read is named by its type, with an optional value set. In most defines, the type alone identifies one read, and the value set tells apart two reads of one profile.
- **Parsing on the Server:** The parser and the check run on the server. They have no dependency on an editor, so the same tags can be parsed and checked outside the page.
- **Plain Comments:** A plain comment isn't prose. The Explorer reads only `t[]` and skips `s`, the source narrative, so a plain comment above a define doesn't show on the page (`SPEC-COMMENT-NARRATION`). The translator attaches a comment block to the declaration below it even when the block is about something else, so only a tag can tie a note to its declaration.
