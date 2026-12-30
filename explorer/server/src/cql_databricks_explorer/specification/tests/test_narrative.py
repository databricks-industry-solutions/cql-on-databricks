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
@description: #`Initial Population` adults with [an essential hypertension diagnosis](#`Essential Hypertension`) in the [](#`Measurement Period`) measurement period.
@intent: Move more patients to control, #`Has Hypertension`{progress}.
@howToRead: Read the populations in order. A literal \\# and #1 stay text.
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
@description: A [hypertension diagnosis](#[Condition: `Essential Hypertension`]) recorded
  [during the period](#L2).
@guidance: {include all}
  - [an essential hypertension code](#`Essential Hypertension`)
  - [a date in the period](#L2)

  A second paragraph with #`Has Hypertension`{share} of the base.

  | Code | Display |
  |---|---|
  | 59621000 | Essential hypertension |

  ```
  C.onset during period
  ```
*/
define "Has Hypertension":
  exists [Condition: "Essential Hypertension"] C
    where C.onset as dateTime during "Measurement Period"

/*
@description: Everyone with [hypertension](#`Has Hypertension`), #`Initial Population`{histogram by=age}.
@rationale: #`Nope`, [x](#L9), #`Initial Population`{sparkline}, #`Initial Population`{bogus}, [](#`Has Hypertension`).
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
    # `\\#` is a literal and `#1` is not a reference.
    assert d["howToRead"]["text"] == "Read the populations in order. A literal # and #1 stay text."


@requires_translator
def test_reads_and_line_links_carry_their_lines(narrative):
    """SPEC-READ-REF / SPEC-INLINE-ANCHOR: a read gets the line it is issued on, a line link its range."""
    segs = narrative.to_dict()["elements"]["Has Hypertension"]["description"]["segments"]
    assert segs[1] == {"kind": "read", "text": "hypertension diagnosis", "profile": "Condition",
                       "type": "Condition", "sourceSpan": "1"}
    assert segs[3] == {"kind": "span", "text": "during the period", "sourceSpan": "2"}


@requires_translator
def test_blocks_keep_kind_quantifier_and_order(narrative):
    """SPEC-NARRATIVE-NOTATION: a list marker states kind and quantifier. Paragraphs, tables and code keep
    their place after the lead."""
    guidance = narrative.to_dict()["elements"]["Has Hypertension"]["guidance"]
    kinds = [b["block"] for b in guidance["blocks"]]
    assert kinds == ["list", "paragraph", "table", "code"]
    listed = guidance["blocks"][0]
    assert (listed["kind"], listed["quantifier"]) == ("include", "all")
    assert listed["items"][0]["segments"][0]["sourceSpan"] == "1"
    assert guidance["blocks"][1]["segments"][1] == {
        "kind": "metric", "library": "NotationProbe", "define": "Has Hypertension", "grain": "subject",
        "as": "share"}
    assert guidance["blocks"][2]["rows"] == [["59621000", "Essential hypertension"]]
    assert guidance["blocks"][3]["text"] == "C.onset during period"


@requires_translator
def test_a_bound_define_and_a_histogram(narrative):
    """SPEC-DEFINE-REF / SPEC-INLINE-CHART."""
    segs = narrative.to_dict()["elements"]["Initial Population"]["description"]["segments"]
    assert segs[1] == {"kind": "define", "text": "hypertension", "library": "NotationProbe",
                       "define": "Has Hypertension", "elementKind": "concept", "sourceSpan": "1"}
    assert segs[3] == {"kind": "chart", "chart": "histogram", "library": "NotationProbe",
                       "define": "Initial Population", "grain": "subject", "by": "age"}


@requires_translator
def test_what_does_not_resolve_keeps_its_words_and_is_reported(narrative):
    """A reference that does not resolve degrades to its words or the absence mark, and is a diagnostic."""
    messages = [d.message for d in narrative.diagnostics]
    assert messages == [
        "`Nope` does not resolve in NotationProbe",
        "#L9 is outside Initial Population, whose body has 1 lines",
        "the sparkline chart is unsupported (explorer/docs/design.md#narrative-tags)",
        "unknown parameter bogus on #Initial Population",
        "a define reference needs link text: `Has Hypertension`",
    ]
    rationale = narrative.to_dict()["elements"]["Initial Population"]["rationale"]
    assert rationale["text"].startswith("—, x, —")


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
