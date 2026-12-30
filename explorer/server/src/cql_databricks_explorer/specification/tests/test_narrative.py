"""SPEC-NARRATIVE-NOTATION / SPEC-INLINE-CHART / SPEC-INLINE-ANCHOR: tag text parsed into the prose model.

The library below is compiled by the real translator (`translator.py`), so every test reads what cqframework
actually keeps of a tag, not what we hoped it keeps.
"""
from __future__ import annotations

import json
import re
from pathlib import Path

import pytest

from ..explain.narrative import blocks, build_narratives, dedent
from .translator import repo_root, requires_translator, translate_sources

PROBE = """/*
@description: ![](<#Initial Population>) adults with [an essential hypertension diagnosis](<#Essential Hypertension>) in the ![](<#Measurement Period>) measurement period.
@intent: Move more patients to control, ![](<#Has Hypertension?show=progress>).
@howToRead: Read the populations in order. A # and #1 stay text, and so does [a site](https://example.org).
@nonGoal: Not a published measure.
@nonGoal: Not clinical guidance.
*/
library NotationProbe version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

valueset "Essential Hypertension": 'http://example.org/fhir/ValueSet/essential-hypertension'

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: A [hypertension diagnosis](<#Condition?kind=retrieve&valueset=Essential Hypertension>) recorded
  [during the period](#L2-L3).
@include: All of these:
  - [an essential hypertension code](<#Essential Hypertension>)
  - [a date in the period](#L2)

  A second paragraph with ![](<#Has Hypertension?show=share>) of the base.

  | Code | Display |
  |---|---|
  | 59621000 | Essential hypertension |

  ```
  C.onset during period
  ```
@exclude: Any one of these:
  - [a condition](#Condition?kind=retrieve)
@criteria: Both of these.
*/
define "Has Hypertension":
  exists [Condition: "Essential Hypertension"] C
    where C.onset as dateTime during "Measurement Period"
      and C.id is not null

/*
@description: Everyone with [hypertension](<#Has Hypertension>), ![](<#Initial Population?show=histogram&by=age>), ![none yet](<#Initial Population?unit=records>).
@rationale: ![](#Nope), [x](#L9), [y](#L1-1), ![](<#Initial Population?show=sparkline>), ![](<#Initial Population?bogus=1>), [](<#Has Hypertension>), [z](<#Measurement Period>), ![](#L1), ![](<#Has Hypertension?by=age>), [w](<#Has Hypertension?kind=table>).
*/
define "Initial Population":
  "Has Hypertension"
"""


@pytest.fixture(scope="module")
def compiled() -> dict:
    return translate_sources({"NotationProbe": PROBE})


@pytest.fixture(scope="module")
def narrative(compiled):
    narratives = build_narratives([compiled["NotationProbe"], compiled["FHIRHelpers"]])
    return next(n for n in narratives if n.library == "NotationProbe")


def _tag_text(source: str) -> list[tuple[str, str]]:
    """Each `@name: value` in the source's comment blocks, value exactly as typed, trailing space trimmed."""
    out: list[tuple[str, str]] = []
    for block in re.findall(r"/\*(.*?)\*/", source, re.S):
        for m in re.finditer(r"^@([A-Za-z]\w*): (.*?)(?=^@[A-Za-z]\w*:|\Z)", block, re.S | re.M):
            out.append((m.group(1), m.group(2).rstrip()))
    return out


@requires_translator
def test_the_notation_survives_the_translator_byte_for_byte(compiled):
    """SPEC-NARRATIVE-NOTATION: every tag comes back from `annotation[].t[]` exactly as written."""
    lib = compiled["NotationProbe"]["library"]
    got: list[tuple[str, str]] = [(t["name"], t["value"]) for a in lib.get("annotation", [])
                                  for t in a.get("t", []) or []]
    for stmt in lib["statements"]["def"]:
        got.extend((t["name"], t["value"]) for a in stmt.get("annotation", []) for t in a.get("t", []) or [])
    assert got == _tag_text(PROBE)


@requires_translator
def test_root_tags_reach_the_overview_with_references_resolved(narrative):
    """SPEC-NARRATIVE-TAGS: root tags are read, and `nonGoal` repeats."""
    d = narrative.to_dict()["overview"]
    assert d["description"]["segments"] == [
        {"kind": "metric", "library": "NotationProbe", "define": "Initial Population", "grain": "subject",
         "as": "count"},
        {"kind": "text", "text": " adults with "},
        {"kind": "terminology", "text": "an essential hypertension diagnosis", "library": "NotationProbe",
         "name": "Essential Hypertension"},
        {"kind": "text", "text": " in the "},
        {"kind": "parameter", "name": "Measurement Period"},
        {"kind": "text", "text": " measurement period."},
    ]
    assert d["intent"]["segments"][1] == {"kind": "chart", "chart": "progress", "library": "NotationProbe",
                                          "define": "Has Hypertension", "grain": "subject"}
    assert [n["text"] for n in d["nonGoals"]] == ["Not a published measure.", "Not clinical guidance."]
    # A `#` outside a link is text, and a link to a web page is markdown, not a reference.
    assert d["howToRead"]["text"] == "Read the populations in order. A # and #1 stay text, and so does a site."
    assert "segments" not in d["howToRead"]


@requires_translator
def test_retrieves_and_line_links_carry_their_lines(narrative):
    """SPEC-READ-REF / SPEC-INLINE-ANCHOR: a retrieve gets the line it is issued on, a line link its range."""
    segs = narrative.to_dict()["elements"]["Has Hypertension"]["description"]["segments"]
    assert segs[1] == {"kind": "read", "text": "hypertension diagnosis", "profile": "Condition",
                       "type": "Condition", "sourceSpan": "1"}
    assert segs[3] == {"kind": "span", "text": "during the period", "sourceSpan": "2-3"}


@requires_translator
def test_rule_set_tags_hold_plain_lists_and_blocks_keep_their_order(narrative):
    """SPEC-NARRATIVE-TAGS / SPEC-NARRATIVE-NOTATION: `@include`, `@exclude` and `@criteria` are element tags,
    a list is plain markdown, and paragraphs, tables and code keep their place after the lead."""
    fields = narrative.to_dict()["elements"]["Has Hypertension"]
    assert {"include", "exclude", "criteria"} <= set(fields)
    include = fields["include"]
    assert include["text"] == "All of these:"
    assert [b["block"] for b in include["blocks"]] == ["list", "paragraph", "table", "code"]
    listed = include["blocks"][0]
    assert set(listed) == {"block", "items"}
    assert listed["items"][0]["segments"][0]["sourceSpan"] == "1"
    assert include["blocks"][1]["segments"][1] == {
        "kind": "metric", "library": "NotationProbe", "define": "Has Hypertension", "grain": "subject",
        "as": "share"}
    assert include["blocks"][2]["rows"] == [["59621000", "Essential hypertension"]]
    assert include["blocks"][3]["text"] == "C.onset during period"
    assert fields["exclude"]["blocks"][0]["items"][0]["segments"][0]["kind"] == "read"
    assert fields["criteria"]["text"] == "Both of these."


@requires_translator
def test_a_bound_define_a_histogram_and_alt_text(narrative):
    """SPEC-DEFINE-REF / SPEC-INLINE-CHART / SPEC-METRIC-REF: an embed's alt text rides with it."""
    segs = narrative.to_dict()["elements"]["Initial Population"]["description"]["segments"]
    assert segs[1] == {"kind": "define", "text": "hypertension", "library": "NotationProbe",
                       "define": "Has Hypertension", "elementKind": "concept", "sourceSpan": "1"}
    assert segs[3] == {"kind": "chart", "chart": "histogram", "library": "NotationProbe",
                       "define": "Initial Population", "grain": "subject", "by": "age"}
    assert segs[5] == {"kind": "metric", "library": "NotationProbe", "define": "Initial Population",
                       "grain": "element", "as": "count", "alt": "none yet"}


@requires_translator
def test_what_does_not_resolve_keeps_its_words_and_is_reported(narrative):
    """A reference that does not resolve degrades to its words or the absence mark, and is a diagnostic."""
    messages = [d.message for d in narrative.diagnostics if d.define == "Initial Population"]
    assert messages == [
        "Initial Population has no records to count, only patients",
        "Nope does not resolve in NotationProbe",
        "#L9 is outside Initial Population, whose body has 1 lines",
        "L1-1 does not resolve in NotationProbe",
        "unknown show=sparkline on #Initial Population. Use one of count, share, progress, histogram",
        "unknown parameter bogus on #Initial Population",
        "a link needs text: [words](#Has Hypertension)",
        "a parameter's value is embedded, not linked: ![](#Measurement Period)",
        "a line is linked, not embedded: [words](#L3)",
        "by= applies to show=histogram only, on #Has Hypertension",
        "unknown kind=table on #Has Hypertension. Use one of define, valueset, code, parameter, retrieve",
    ]
    rationale = narrative.to_dict()["elements"]["Initial Population"]["rationale"]
    assert rationale["text"].startswith("—, x, y, —")


@requires_translator
def test_kind_keeps_the_lookup_to_one_kind_of_declaration():
    """SPEC-NARRATIVE-NOTATION: `kind=` names the declaration a name means, and a wrong kind does not resolve."""
    source = PROBE.replace("@criteria: Both of these.",
                           "@criteria: [a code list](<#Essential Hypertension?kind=valueset>) and "
                           "[no define](<#Essential Hypertension?kind=define>).")
    elms = translate_sources({"NotationProbe": source})
    narrative = next(n for n in build_narratives([elms["NotationProbe"], elms["FHIRHelpers"]])
                     if n.library == "NotationProbe")
    criteria = narrative.to_dict()["elements"]["Has Hypertension"]["criteria"]
    assert criteria["segments"][0]["kind"] == "terminology"
    assert [d.message for d in narrative.diagnostics if d.tag == "criteria"] == [
        "Essential Hypertension does not resolve in NotationProbe as a define"]


def test_dedent_removes_the_comment_indent_only():
    assert dedent("First line\n    second\n      indented\n    third") == [
        "First line", "second", "  indented", "third"]


# SPEC-NARRATIVE-NOTATION: one dialect. The Python block parser must read markdown exactly as
# `markdown.tsx` does. `markdownDialect.test.tsx` runs the same cases against it.
DIALECT = repo_root() / "explorer" / "web" / "src" / "specification" / "__fixtures__" / "markdown-dialect.json"


def _as_markdown_tsx(text: str) -> list[dict]:
    out: list[dict] = []
    for b in blocks(text.split("\n")):
        if b.kind == "p":
            out.append({"kind": "p", "text": b.text})
        elif b.kind == "list":
            out.append({"kind": "ol" if b.numbered else "ul", "items": b.items})
        elif b.kind == "table":
            out.append({"kind": "table", "head": b.head, "rows": b.rows})
        elif b.kind == "code":
            out.append({"kind": "code", "text": b.text, "lang": b.lang})
    return out


@pytest.mark.parametrize("case", json.loads(DIALECT.read_text(encoding="utf-8")), ids=lambda c: c["name"])
def test_the_block_grammar_matches_markdown_tsx(case):
    assert _as_markdown_tsx(case["text"]) == case["blocks"]
