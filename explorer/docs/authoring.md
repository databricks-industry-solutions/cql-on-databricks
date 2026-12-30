# Authoring Narrative Tags

The Specification's prose comes from narrative tags, which are `@name: value` lines in the CQL comment above a declaration (`SPEC-NARRATIVE-TAGS`). This page covers how to write them: the tag names, the markdown a tag can hold, the links and embeds that tie prose to the CQL and to a run's figures, and what the CQL translator cuts.

## Tags

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the next tag or the end of the comment, over as many lines as it needs. The CQL specification allows any valid identifier as a tag name, so the vocabulary is open, and the Explorer ignores a tag it doesn't recognize.

| Placement | Tag Sits Above | Reaches |
|---|---|---|
| Root | the `library` declaration | the whole measure, in the Overview |
| Element | a `define` | that one population criterion, Concept, or Rule |

Root tags fill the Overview: `@description`, `@intent`, `@clinicalRationale`, `@clinicalRecommendation`, `@scope`, `@nonGoal` (repeatable, one item each), `@guidance`, and `@howToRead`. A measure library (one that declares `Initial Population`) must write `@description`, `@intent`, `@scope`, and `@howToRead`.

Element tags fill a define's section: `@title`, `@description`, `@include`, `@exclude`, `@criteria`, `@comment`, `@rationale`, and `@guidance`. Every define needs a `@description`. `@comment` is a standard cqframework tag. It renders as a separate field under the description and has no element of its own in the Specification.

```cql
/*
@description: A [visit to the emergency department](<#Emergency Department Visit>) that is [finished](#L2).
@guidance: A visit still in progress does not count. The run finds ![](<#Emergency Department Visits?unit=records>) visits.
*/
define "Emergency Department Visits":
  [Encounter: "Emergency Department Visit"] Visit
    where Visit.status = 'finished'
```

## Rule Sets

`@include`, `@exclude`, and `@criteria` each hold one rule set, usually a list. The page labels each one with its tag name (Include, Exclude, or Criteria), so a list's polarity comes from the tag the author chose, never from the wording around it. Use `@criteria` for a list that neither includes nor excludes. The list itself is plain markdown, and the sentence that introduces it says whether every item must hold or one is enough.

```cql
/*
@description: Patients are left out when any one of these holds:
@exclude:
  - [the standard exclusions](<#Exclusions.Standard Exclusions>)
  - [a pregnancy in the period](<#Exclusions.Pregnant During Period>)

The run finds ![](<#Denominator Exclusions>) patients.
*/
```

A rule-set tag may start with its list on the next line, as `@exclude` does here. Everything up to the next tag belongs to it, including the paragraph after the list.

## Markdown

A tag value is markdown in the dialect of the Explorer's own renderer:

- **Paragraphs:** A blank line starts a new paragraph. A single line break is a space.
- **Inline Markup:** `**bold**`, `` `inline code` ``, and `[text](https://...)` links to a web page (http or https only).
- **Lists:** `- item` for a bullet, one line per item, and `1. item` for a numbered list.
- **Tables:** A pipe table, with a `|---|` row under the header.
- **Code:** Fenced code, with three backticks on their own lines.

Headings, block quotes, images, nested lists, and raw HTML render as the characters typed.

## Links and Embeds

A reference to the CQL is a markdown link whose destination is a fragment, `#` and a target. There are two forms, and the `!` decides which one it is:

| Form | Writes | The Reader Sees |
|---|---|---|
| Link | `[words](#Target)` | the words, linked to the target |
| Embed | `![alt](#Target)` | a value from the run in place of the reference: a figure, a chart, or a parameter's value |

A target with a space goes in angle brackets, `(<#Has Hypertension>)`, which is CommonMark's form for a destination with spaces. A `#` anywhere else is text, so "#1 cause" stays as typed.

### Targets

A target is a CQL name, a retrieve, or a line of the define:

- **Names:** A define, value set, code, or parameter, written as CQL declares it (`<#Has Hypertension>`). The parser resolves the name the way CQL does, so the kind needs no saying. A name that starts with an include's alias and a dot belongs to that library (`<#Common.Qualifying Encounters>`).
- **Retrieves:** A retrieve the define makes, named by the type the CQL writes and marked with `kind=retrieve` (`#ConditionProblemsHealthConcerns?kind=retrieve`). Add `valueset=` only when the define retrieves one type twice with two value sets. In an Overview tag, the retrieve must be one the library makes.
- **Lines:** Lines of the define's own body, in GitHub's form, `#L3` for one line and `#L3-L5` for a range. Line 1 is the first line after the `define` line. A line link belongs in a define's tags, and two places need two links.

### Parameters

A target takes parameters after a `?`, joined by `&`, as in a URL query. Each has a default, so the common case needs none.

| Key | Values (Default First) | Applies To |
|---|---|---|
| `kind` | none (the CQL name lookup), `define`, `valueset`, `code`, `parameter`, or `retrieve` | any target but a line |
| `valueset` | a value set's name | `kind=retrieve` only |
| `show` | `count`, `share`, `progress`, or `histogram` | an embedded define |
| `unit` | `patients` or `records` | an embedded define |
| `by` | `age` or `sex` | `show=histogram` only, where it's required |

`kind` names the declaration a name means, which matters only when two kinds of declaration share a name. Without it, such a name is an error that asks for `kind=`. `share` is the count as a percentage of its base. `progress` draws a small bar of that share against its base. `histogram` draws the patients by age band at the start of the period or by sex, from the data profile. `unit=records` counts records rather than patients, and applies only to a define that returns a list.

### Examples

| Writes | The Reader Sees |
|---|---|
| `[a hypertension diagnosis](<#Has Hypertension>)` | the words, which open the define |
| `[essential hypertension](<#Essential Hypertension>)` | the words, which open the value set |
| `[the problem list](#ConditionProblemsHealthConcerns?kind=retrieve)` | the words, which open the retrieve |
| `[a palliative care entry](<#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Palliative Care>)` | the words, which open that retrieve |
| `[readings in the period](#L3-L5)` | the words, with a chip that opens lines 3 to 5 of the define |
| `![](#Numerator)` | the count of patients from the run |
| `![](#Numerator?show=share)` | the count as a percentage of its base |
| `![](#Numerator?show=progress)` | a small bar of the share against its base |
| `![](#Denominator?show=histogram&by=age)` | the patients by age band |
| `![](<#Emergency Department Visits?unit=records>)` | the count of records |
| `the ![](<#Measurement Period>) measurement period` | the parameter's current value, such as the period's year |

Only a define or a parameter can be embedded, and a parameter is only ever embedded. A define that returns a date or an interval has no figure. A link needs words, and an embed's alt text is optional. A reference can't sit inside a table cell, bold, or inline code.

### When a Reference Doesn't Resolve

A link that doesn't resolve shows its words as plain text, and an embed shows its alt text, or the absence mark (—) when it has none. An embed whose run hasn't computed the value shows the same thing. Write the sentence so it still reads with the value missing: "Of the ![](#Numerator?show=share) patients, most have a reading below 140/90" reads with an absence mark, and "The result is ![](#Numerator)" does not.

## Translator Limits

The cqframework translator splits tag values in ways the notation has to avoid. The ELM has already lost the text by the time the Explorer reads it, so the check reads the raw comment text for the first three constructs below. The fourth ends the comment itself, so it can't appear in tag text at all.

| In Tag Text | What the Translator Does | Write Instead |
|---|---|---|
| a double quote `"` | keeps only the text from the first quote to the end of that line | the name without quotes, `<#Has Hypertension>` |
| an `@` inside text | ends the tag there | "at" |
| a line starting with `*` | drops the `*` as comment decoration | `-` bullets |
| `*/` | ends the comment | nothing |

Single quotes, braces, brackets, backticks, `#`, `!`, `?`, `&`, `=`, `<`, `>`, `\`, pipes, blank lines, and continuation lines survive as written.

## Check the Tags

`explorer/scripts/check-narratives.sh [folder]` compiles a folder of CQL and runs the narrative check (`SPEC-NARRATIVE-CHECK`). It fails on a reference that doesn't resolve, a decision line of a define with no link in its prose, a define with a figure that doesn't embed it, a missing `@description` or Overview tag, a banned word or phrase, and tag text the translator cuts. Run it with no argument to check `examples/measures/`.

## Related Documents

- **Writing the Prose:** The [clinical-explain skill](../../agent/skills/clinical-explain/SKILL.md) holds the voice rules and the forms of prose (`SPEC-EXPLAIN-VOICE`), written for an agent but binding on any author.
- **How the Server Reads Tags:** [Narrative Tags](design.md#narrative-tags) in the Explorer design covers how the server parses, checks, and serves them.
