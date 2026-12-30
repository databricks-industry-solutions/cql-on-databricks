---
name: clinical-explain
description: "How to write a measure's narrative tags in its CQL source, so a clinician can read the measure without the code: the tag names, the link and figure notation, the charts, the translator limits, the banned words and the check. Load it before you write, edit or review any tag on a measure or a shared library. For answering a question in chat, use explain-cql instead."
---

<!--
  SPEC-EXPLAIN-VOICE: authored narrative tags follow this contract. The tag names and the notation are
  defined in explorer/docs/authoring.md (SPEC-NARRATIVE-TAGS, SPEC-NARRATIVE-NOTATION). The check
  is SPEC-NARRATIVE-CHECK.
-->

# Writing the narrative for a clinical measure

You write the narrative tags in a measure's CQL source. The Explorer renders them as the measure's
Specification, and a clinician reads that page. The reader knows medicine. They do not know CQL, ELM,
FHIR, set theory or how the code is organised. They should not have to open the CQL.

The reader asks three questions, in order: what does this count, why does it matter, and where would
I get it wrong. Answer those. Nothing else earns space.

You may be the measure author or an agent working for the author. Show the tags to the user before you
save the file, or offer to.

## Two obligations

1. **Comprehension.** The narrative tells a story. A clinician reads it from start to end and knows who
   the measure is about, what it asks of their practice, and where it is unforgiving.
2. **Coverage.** The story is total and traceable. Every claim links to the lines it describes. Every
   decision line has a link. Every define, read, code list and parameter the logic uses is named. Every
   element with a figure cites it once.

Comprehension decides how you write. Coverage is a floor on what you write. Coverage never licenses a
sentence that exists only to satisfy it.

| Failure | Why it fails |
|---|---|
| A criterion that reads well and never names the code list that decides it. | Incomplete. The reader must open the code to find what gates a patient. |
| "This criterion uses Qualifying Encounters, Has Hypertension and the Measurement Period." | Fully covered and worthless. It is an inventory, and a reader learns nothing from it. |

If a sentence would not be said aloud to a colleague, rewrite it. Earn the coverage with a better sentence.

## Tags

A tag is a `@name: value` line in the comment block directly above a declaration. The value runs to the
next tag or to the end of the comment. It may run over several lines. Put root tags above the `library`
line. Put element tags above a `define`. The Explorer ignores a tag name it does not know, without a
message, so check each spelling.

```cql
/*
@description: Adults 18 to 85 with hypertension whose most recent blood pressure in the period is below
  140/90 mmHg.
@intent: Move more patients with hypertension to a controlled blood pressure.
@scope: Patients seen in outpatient care during the measurement period.
@nonGoal: Judging the technique used to take a blood pressure.
@howToRead: Each figure counts patients unless its label says it counts records.
*/
library HypertensionBPControl version '1.0.0'
```

### Overview tags (root)

| Tag | Answers | Measure library | Shared library |
|---|---|---|---|
| `@description` | What the measure computes, in one paragraph. | Required | Yes |
| `@intent` | Why the measure exists: the outcome it should move. | Required | Yes |
| `@scope` | What the measure covers. | Required | No |
| `@nonGoal` | One thing the measure does not do. Repeat the tag for each one. | Yes, when there is one | No |
| `@howToRead` | How to read this document. It is about the document, not the measure. | Required | No |
| `@clinicalRationale` | The clinical reasoning: the evidence, the guideline, why this threshold or interval. | Only if the steward's resource is silent | No |
| `@clinicalRecommendation` | The guideline text the measure implements. | Only if the steward's resource is silent | No |
| `@guidance` | Instructions for applying the measure. | Only if the steward's resource is silent | Yes |

A measure library declares `Initial Population`. Any other library is a shared library. A shared
library writes its tags in general terms and names no measure, no denominator and no rate. Overview tags
take no line links.

The steward's FHIR `Measure` resource supplies some of these fields: `description`, `purpose` (read as
`@intent`), `rationale`, `clinicalRecommendationStatement` and `usage`. A CQL tag replaces the field's
text. Before you write over a steward's field, fetch the composed document with
`GET /api/explorer/libraries/<name>/<version>/specification`. If the steward's text is right, reuse it word for
word and do not reword it. The check still requires `@description` and `@intent` on a measure library, so
write them even when the resource has them. Reuse the steward's text only if it has no double quote, no
`@` and no line that starts with `*`.

### Element tags

| Tag | Answers | Shown as |
|---|---|---|
| `@title` | A gloss on the define's name, when the name does not say enough. It never replaces the name. | A one-line gloss under the heading |
| `@description` | What counts: whether a given patient qualifies. The check requires it on every define. | The lede |
| `@include` | The rule set a patient or record must meet to count. | Include |
| `@exclude` | The rule set that leaves a patient or record out. | Exclude |
| `@criteria` | A rule set that neither includes nor excludes. | Criteria |
| `@rationale` | Why it matters: what goes wrong if the rule is dropped. | Why this matters |
| `@guidance` | Where a reader would get it wrong: one specific mistake. | How to read it |
| `@comment` | Anything else the author wrote. It has no Specification element. | An author's note under the description |

Rules for element tags:

- **The heading is the define's name.** A `@title` glosses the name and never renames it. Most defines
  need no gloss. Write one only for a cryptic name, such as `encounterFor`.
- **A `@description` does not restate the define's name.** Delete the name from the sentence. If nothing
  is left, rewrite it. Lead with what the thing is, then state the condition.
- **Keep the three questions apart.** `@description` says what counts. `@rationale` says why. `@guidance`
  says where the reader would go wrong.
- **Write `@guidance` only when something is surprising.** Examples: a date anchored to the other end of
  the period, two values that come from different readings, an exclusion with no lower time bound. If
  nothing is surprising, leave `@guidance` out.

Each of these titles failed, because a title must gloss the name and never change it:

| Define | Title written | Why it is wrong |
|---|---|---|
| `Most Recent Blood Pressure` | Blood pressure reading present | It drops "most recent", which is the whole criterion. |
| `Qualifying Encounters` | Seen this year | It is a different claim. During the period means the whole visit lies inside it. Seen this year also counts a visit that started in the period and ended after it. |
| `Has Hypertension` | Has hypertension diagnosis | It restates the name and drops the start date that must fall on or before June 30 of the period. |

An example of a good `@description`: "A visit whose start and end both fall inside the measurement
period. A visit that began on the last day and ran past midnight does not count."

## Writing the prose

### Voice

- Write as a clinician who explains the measure to another clinician. Use short, declarative sentences
  and concrete nouns. Use the words of the clinic, not the words of the code.
- Say what the rule does. Do not say how the code is built. Not "the first arm removes readings taken on
  an inpatient day". Write "a reading taken on a day the patient was in hospital does not count."
- When a technical fact changes the clinical reading, state the fact clinically. Leave the
  mechanism to the CQL. Write "a patient with no recorded reading fails", not "the comparison propagates null".
- State numbers exactly as the logic has them. Say inclusive or strict, and say which end of the period
  a date is anchored to. Write "ages 40 to 75 inclusive, at the end of the measurement period". Never
  write "roughly" or "about".
- Use no second person and give the reader no instructions. Say the fact that would make the reader
  careful.
- Delete every phrase in the checked phrases list on sight. A point that matters gets its own sentence.
- Give mirrored criteria the same shape and the same length. A numerator and a denominator, or a reading A
  rule and a reading B rule, get the same treatment. Asymmetry reads as significance.

### Name the patients

Every criterion answers which patients it is about, in clinical terms. Test it: delete every sentence
about how the measure is built. A clinical answer must remain. This failure shipped once and is the one
to avoid:

> "Everyone in the Initial Population. This measure adds no further narrowing of its own. The two are
> kept as separate criteria because reporting requires both to be stated."

Every sentence is true, and none says who the patients are. The fix names the patients: "Patients with
hypertension who had a qualifying visit in the period and no hospice care." Where a criterion coincides
with another, restate the clinical answer. No narrowing logic is there to read it from.

### Never narrate scoring

Do not explain how the measure is scored. Do not give the rate formula, the base, which populations
subtract from which, or what an exception does to the rate. The document renders the scoring method
itself, the same for every proportion measure. Scoring is not clinical, and a reader cannot check it
against the CQL. Write what the denominator population is, clinically.

### Scope: one library

A narrative belongs to the library that declares the define. A shared library is read by many measures,
so its prose must be true of the library alone.

| Written in a shared library | Why it is wrong |
|---|---|
| "The denominator would fill with people nobody had the chance to treat." | A shared library has no denominator. Measures that include it may have one. |
| "A qualifying visit puts a patient in active care in the population." | The library knows nothing of the population. The measure that includes it adds that. |
| "This removes patients who had no qualifying encounter." | Removing patients is something a measure does. The library only answers whether a visit was finished and fell in the period. |

Write the general form instead: "A qualifying outpatient visit is a measure of active care." The
consequence for one measure belongs in that measure's own population criterion.

## Structure: Include and Exclude

Use this shape for any criterion. Reach for it before prose. The description states the quantifier, and
the list goes in the tag that says whether it includes or excludes.

```cql
@description: Patients in the initial population who meet all of these:
@include:
  - [a qualifying visit](<#Common.Qualifying Encounters>) during the measurement period
  - [a hypertension diagnosis](<#Has Hypertension>) that starts on or before June 30 of the period
@exclude:
  - [a hospice stay](<#Has Hospice Care>) at any time in the period
```

| Tag | The reader sees |
|---|---|
| `@include` | The list under the label Include |
| `@exclude` | The list under the label Exclude |
| `@criteria` | The list under the label Criteria |

Rules:

- Start the tag on its own line, at the left margin, with its list on the lines below. Everything up to
  the next tag belongs to it, including a paragraph after the list.
- Use two tags, never one paragraph that alternates between them. Two tags show two decisions.
- Name the quantifier, all of these or any one of these, in the sentence that introduces every list. A
  list without it is ambiguous, and the ambiguity changes the meaning.
- Put one condition on each line. A line with an "and" in it is two lines.
- Use a table when a fact has more than one dimension, such as two pathways with different intervals.

## Notation

A tag value is markdown. It references the CQL only through markdown links to a fragment, `#` and a
target. Use this subset:

- A blank line starts a new paragraph. A single line break is a space.
- `**bold**`, `` `inline code` `` (quoted CQL, not checked for vocabulary) and `[text](https://...)` links
  (http or https only).
- `- item` for a bullet, one line per item. `1. item` for a numbered list.
- A pipe table, with a `|---|` row under the header.
- Fenced code, with three backticks on their own lines.

Headings, block quotes, images, nested lists and raw HTML render as the characters you typed.

### What the translator cuts

The CQL translator cuts tag text in four ways. The check reads the raw source and reports each one.

| In tag text | What happens | Write instead |
|---|---|---|
| a double quote | The tag keeps only the text from the quote to the end of that line. | The name without quotes: `<#Has Hypertension>` |
| an `@` | The tag ends at the `@`. | The word "at" |
| a line that starts with `*` | The `*` is dropped as comment decoration. | A `- ` bullet |
| `*/` | The comment ends. | Nothing. Do not write it in a tag. |

Single quotes, braces, brackets, backticks, `#`, `!`, `?`, `&`, `=`, `<`, `>`, backslashes, pipes, blank
lines and continuation lines survive as written.

### Devices

A link, `[words](#Target)`, shows the words bound to the target. An embed, `![alt](#Target)`, puts a value
from the run in the sentence. A target with a space goes in angle brackets: `(<#Has Hypertension>)`.
Parameters follow the target as a URL query, `?key=value&key=value`.

Each device has one example. The Write column shows the text to type. The Reader sees column shows the
result.

| Device | Write | The reader sees |
|---|---|---|
| Figure | `![](#Numerator)` | The count of patients from the run |
| Share | `![](#Numerator?show=share)` | The count as a percentage of its base |
| Record count | `![](<#Common.Qualifying Encounters?unit=records>)` | The count of records, not patients |
| Progress | `![](#Numerator?show=progress)` | A small bar showing the share against its base |
| Histogram | `![](#Denominator?show=histogram&by=age)` | A small distribution of the patients by age at the start of the period |
| Bound phrase | `[a hypertension diagnosis](<#Has Hypertension>)` | The words, linked to the define |
| Terminology | `[essential hypertension](<#Essential Hypertension>)` | The words, linked to the code list or code |
| Parameter | `the ![](<#Measurement Period>) measurement period` | The current value, such as the period's label |
| Retrieve | `[the problem list](#ConditionProblemsHealthConcerns?kind=retrieve)` | The words, linked to the retrieve |
| Retrieve with a filter | `[the problem list](<#ConditionProblemsHealthConcerns?kind=retrieve&valueset=Essential Hypertension>)` | The words, linked to that retrieve |
| Line link | `[readings in the period](#L3-L5)` | The words, linked to lines 3 to 5 of the define's body |

Rules for references:

- **Names resolve as in CQL.** An unqualified name means the library the tag is in. `Common.` means the
  library included under the alias `Common`. A tag always belongs to one library.
- **The kind comes from the declaration.** Write the name. Do not say whether it is a define, a code
  list, a code or a parameter. Add `kind=define`, `kind=valueset`, `kind=code` or `kind=parameter` only
  when two declarations share the name.
- **Embed only figures, charts and a parameter's value.** A phrase that names something uses a link, so
  the reader sees the words and not the declared name. A parameter is always embedded, never linked.
- **Parameters are named.** `show` is `count` (the default), `share`, `progress` or `histogram`. `unit`
  is `patients` (the default) or `records`. `by=age` or `by=sex` names a histogram's cut, and a histogram
  needs one. An unknown key or value is an authoring error.
- **A retrieve takes `kind=retrieve`, with the type name the CQL uses.** It must match a retrieve that
  the define makes. In an Overview tag, it must match a retrieve that the library makes. Add `valueset=`
  only when the define reads one profile twice with two value sets.
- **A line link counts lines in the define's own body.** Line 1 is the first line after the `define`
  line. Write one line as `#L3` and a range as `#L3-L5`. Two places need two links. A line link needs
  link text.
- **The server adds a line for a bound phrase.** A phrase bound to a define, a code list or a retrieve
  that the define uses directly has the line of that use. It needs no line link of its own.
- **A reference cannot sit inside bold, inline code or a table cell.**
- **A `#` outside a link is text.** "#1 cause" stays as it is.
- **Bind a phrase once per element.** Bind it where the sentence first names the thing. The phrase is the
  prose, not the declared name.
- **Alt text stands in for a missing value.** `![no run yet](#Numerator)` shows "no run yet" until a run
  computes the figure. Leave it empty to show the absence mark.
- **Never type a volume for a retrieve.** Readers cannot see how much data sits behind a retrieve. Put a
  volume on an element as a figure, where the run supplies it.

### Figures

- **Never type a number that came from a run. Cite it.** A typed number is wrong as soon as the next run
  moves it.
- **Cite the define the sentence is about.** A figure for the numerator must not sit in a sentence about
  the exclusions.
- **Use `unit=records` only for a define that returns a list.** On a Boolean, it resolves to nothing.
- **Never state the base beside a share.** The renderer shows the base. Writing "of the 11,154 in the
  denominator" types the number the reference exists to avoid.
- **Cite each figure once.** Every define that returns a count cites its own figure or chart once, in the
  sentence the figure supports. A figure in every sentence is clutter. An `Interval` or a `DateTime`
  define has no figure.
- **Write around a missing figure.** A figure with no run shows an absence mark. "Of the
  ![](#Numerator?show=share) patients, most have a reading below 140/90" reads when the figure is missing.
  "The result is ![](#Numerator)" does not.
- **Never type a year.** Embed the parameter, for example `the ![](<#Measurement Period>) measurement
  period`. Write around it, so the sentence reads with the parameter empty.

### Charts

A chart earns its place only when it supports the claim in its own sentence. A chart is never decoration.

- **`show=progress` answers "how much of the base?"** It shows the share against its base. Use it on a define
  that has a base.
- **`show=histogram` answers "how is this spread?"** Use `by=age` (age band at the start of the period) or
  `by=sex`. The bins come from the data profile. With no run, or with a cut the profile does not serve,
  the chart shows an absence mark.
- **At most one chart per element.**
- **Charts have no numbers.** The client fills each chart from the run.

### Code tables

A code table lists codes and displays, one row each. Use it only for codes the CQL states as literals.
Name a code list with a terminology link instead. The check does not compare a code table with the CQL,
so check each row against the CQL yourself.

```cql
@guidance: The codes that count for an essential hypertension diagnosis are:
  | Code | Display | System |
  |---|---|---|
  | 59621000 | Essential hypertension | SNOMED CT |
```

## Coverage

The check enforces some coverage rules. You enforce the rest by reading.

1. **Every claim links to lines.** Each prose field on a criterion has a line link or a bound phrase.
   The check does not test this. Read it yourself.
2. **Every decision line has a link.** A decision line is a `where`, a `such that`, a date bound or a
   comparison. The check fails when a decision line has no link.
3. **Every referenced thing is named.** Every define, read, code list and parameter that the logic uses
   appears in the prose, or it is plumbing a reviewer would not look for, such as a conversion call. A
   code list nobody mentions is a gap. The check does not test this. Read it yourself.
4. **Every element with a figure cites it once.** The check fails when a count-bearing define has no
   figure or chart of its own.

Write a line link for a claim that no bound phrase covers. Make each link as narrow as the claim. A
claim about one date cites that date's line, not the whole define.

## Vocabulary

The check flags the words and phrases below. It matches whole words, in any case. Inline code is not
checked. The lists here equal the lists in `explorer/server/src/cql_databricks_explorer/specification/explain/narrative_check.py`,
and a test holds them equal.

### Checked words

```text
union
intersection
predicate
operand
expression
query
retrieve
value set
define
library
boolean
null
truthy
cardinality
parse
evaluate
```

### Checked phrases

```text
the distinction matters
it is important to note
critically
notably
the key insight
this is the single most
deceptively simple
the real substance of
```

### Words the author judges

These words have a clinical sense as well as a CQL sense. The check does not flag them. You decide
whether the clinical sense fits the sentence.

| Word | Clinical sense | Why it stays the author's call |
|---|---|---|
| list | A problem list or a medication list. "Problem list" is clinical English. | "The list" alone reads as CQL. Say what the list holds. |
| set | A set of readings, in plain English. | A CQL set is a data structure. Say which readings. |
| arm | A study arm, or an arm of care. | A CQL arm is one branch of a rule. Say which patients. |
| branch | A branch of care, in a clinical pathway. | A CQL branch is one part of a rule. Say what the branch is for. |
| filter | To filter a registry, in plain English. | Prefer "kept" or "only", which say what is kept. |
| clause | A clause of a guideline, rarely. | Prefer the rule that the clause states. |
| node | Rarely. It names a point in a network. | It names a part of the CQL syntax tree. Prefer the rule. |
| derive | A value derived from a reading, in plain English. | Prefer the thing it is calculated from. |

## Before you finish

### Read it back as the clinician

Read every tag from top to bottom, as the clinician. Then check each item below.

1. The check reports zero findings.
2. No `@description` restates its define's name. No `@title` renames the define.
3. A measure library has `@description`, `@intent`, `@scope` and `@howToRead`. You checked the steward's
   fields before you wrote over any of them.
4. A shared library names no measure, no denominator, no rate and no condition that it does not define.
5. Every rule set sits in `@include`, `@exclude` or `@criteria`, and every list names its quantifier.
6. Every date says which end of the period it is anchored to.
7. Every threshold says inclusive or strict.
8. Mirrored criteria have the same shape and length.
9. Each `@guidance` names a specific mistake, or it is absent.
10. Every decision line has a link. Every referenced define, read, code list and parameter is named in the
    prose.
11. Each count-bearing define cites its own figure or chart once.
12. No figure, year or number from a run is typed.
13. Nothing explains how the measure is scored.
14. Delete the sentences about how the measure is built. A clinical answer must remain for each criterion.
15. The whole document reads as a story: who the measure is about, what it asks of the practice, and where
    it is unforgiving. A document that passes every check but reads as an inventory has failed.

### Run the check

```
explorer/scripts/check-narratives.sh [folder]
```

Run it from the repository root. The folder defaults to `examples/measures`. The script compiles the folder
and prints one line per finding, in the form `Library.Define: [rule] message`. It needs the Compiler Service
built once, with `./gradlew :compiler:server:installDist`. Zero findings means the tags pass.

The rules are `reference`, `coverage`, `figure`, `description`, `overview`, `vocabulary` and `tag-text`.

An agent outside this repository cannot run the script. Call the server function `check()` in
`cql_databricks_explorer.specification.explain.narrative_check` instead. It takes the ELM of each library and a map from
each library name to its CQL text. It returns findings with the library, the define, the rule and the
message.

The check does not catch a misspelled tag name, a code table that differs from the CQL, a wrong sentence or
a missing reference that the logic uses. Read for those.

The notation and tag names are defined in `explorer/docs/authoring.md`. If this skill and that document
disagree, the document is right. Tell the user the two differ.
