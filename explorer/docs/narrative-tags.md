# Narrative Tags

The CQL annotation tags fill the Specification's prose (`SPEC-NARRATIVE-TAGS`, `APP-NARRATIVE-TAGS`). This page covers how the server parses, checks and serves them. To write tags, follow the [clinical-explain skill](../../agent/skills/clinical-explain/SKILL.md), which holds the authoring rules and the forms of prose (`SPEC-NARRATIVE-DEVICES`, `SPEC-EXPLAIN-VOICE`).

## How a Tag Gets into the Page

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the next tag or the end of the comment, over as many lines as it needs. The CQL spec allows any valid identifier as a tag name, so the vocabulary is open. The Explorer ignores a tag it does not recognize.

| Placement | Tag sits above | Reaches |
|---|---|---|
| Root | the `library` declaration | the whole measure, in the Overview |
| Element | a `define` | that one population criterion, Concept or Rule |

Root tags fill the Overview: `@description`, `@intent`, `@clinicalRationale`, `@clinicalRecommendation`, `@scope`, `@nonGoal` (repeatable, one item each), `@guidance` and `@howToRead`. A measure library, one that declares `Initial Population`, must write `@description`, `@intent`, `@scope` and `@howToRead`. Element tags fill a define's section: `@title`, `@description`, `@rationale`, `@guidance` and `@comment`. `@comment` is a standard cqframework tag. It renders as a separate field under the description, and no Specification element holds it.

The translator writes tags to `annotation[].t[]` as `{name, value}` pairs. The server parses them once, in `explain/narrative.py`, and sends the result with the ELM as `narratives` on `/api/translate`. The client renders what it receives and never parses a tag (`SPEC-NARRATIVE-NOTATION`).

## Where the Prose Comes From

There are two sources, applied field by field, in this order.

1. **The CQL tags:** root tags fill the Overview, and element tags fill each define's section. A tag wins the field it fills, and the losing text is dropped rather than kept beside the winner.
2. **The measure's FHIR `Measure` resource:** where the CQL has no root tag for a field, the server quotes these fields verbatim as `authored`, attributed to `Measure.publisher` (`SPEC-MEASURE-METADATA`). `description` fills `description`, `purpose` fills `intent`, `rationale` fills `clinicalRationale`, `clinicalRecommendationStatement` fills `clinicalRecommendation`, and `usage` fills `guidance`. The resource covers only the Overview, so Concepts and Rules get prose from CQL tags or have none.

A library with no tags and no `Measure` resource shows no prose. The page shows only `authored` prose (`APP-NARRATIVE-PROVENANCE`). Derived content, such as structure, polarity and metrics, never includes prose (`DOC-EXPLAIN-REMOVE`).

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

Every inline reference has its own `sourceSpan`. A phrase bound to a define, value set or read that the define uses directly gets the line of that use from the ELM (`SPEC-INLINE-ANCHOR`).

The server derives the reference set that a narrative resolves against from the ELM, one per library in the closure, and returns it from `/api/translate`. The client consumes that set and does not derive it again (`SPEC-EXPLAIN-INPUTS`).

Charts have no numbers of their own. The client fills a `progress` or `histogram` chart from the run, and the figures come from the metric set or the data profile (`SPEC-INLINE-CHART`). The parser reports `sparkline` as an authoring error.

## Translator Limits

The cqframework translator splits tag values in ways the notation has to avoid. The ELM has already lost the text by the time the Explorer reads it, so the check reads the raw comment text for each of these.

| In tag text | What the translator does | Write instead |
|---|---|---|
| a double quote `"` | keeps only the text from the first quote to the end of that line | backtick names, `` `Has Hypertension` `` |
| an `@` inside text | ends the tag there | "at" |
| a line starting with `*` | drops the `*` as comment decoration | `-` bullets |
| `*/` | ends the comment | nothing |

Single quotes, braces, brackets, backticks, `#`, `\`, pipes, blank lines and continuation lines survive as written.

## The Check

`check()` in `explain/narrative_check.py` takes a compiled closure and its CQL sources and returns findings. `explorer/scripts/check-narratives.sh [folder]` compiles a folder and runs the check. A test runs it over every library in `examples/measures/` except `FHIRHelpers` (`SPEC-NARRATIVE-CHECK`). It fails when:

| Rule | Fails when |
|---|---|
| `reference` | a reference does not resolve, takes an unknown parameter, or a line link points outside its define |
| `coverage` | a decision line of a define (`where`, `such that`, a comparison, a timing bound) has no link in that define's prose (`SPEC-EXPLAIN-ACCOUNTING`) |
| `figure` | a define that has a metric does not cite its own figure or chart |
| `description` | a define has no `@description` |
| `overview` | a measure library lacks `@description`, `@intent`, `@scope` or `@howToRead` |
| `vocabulary` | prose uses a word or phrase on the check's banned lists (`BANNED_WORDS`, `BANNED_PHRASES`) |
| `tag-text` | the raw tag text holds a construct the translator cuts |

## Settled Choices

- **Line ranges stay.** A range is counted by hand and breaks when the define is reformatted. The check fails when a range falls outside its define, and when a decision line has no link, so drift is loud.
- **A read is named by its type, with an optional value set.** In most defines, the type alone identifies one read. The value set distinguishes two reads of one profile.
- **The parser and the check run on the server.** They have no dependency on an editor, so the same tags can be parsed and checked outside the page.
- **Plain comments are not prose.** The Explorer reads only `t[]` and skips `s`, the source narrative, so a plain comment above a define does not show as prose (`SPEC-COMMENT-NARRATION`). The translator attaches a comment block to the declaration below it even when the block is about something else, so only a tag says which declaration a note belongs to.
