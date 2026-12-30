"""SPEC-NARRATIVE-CHECK: the narrative check, its rules, and every example library held to it.

`CONTENT-EXAMPLE-STANDARDS`: every library in `examples/measures/` except FHIRHelpers carries a full narrative,
and this is the test that says so. It compiles the folder with the real translator (`translator.py`).
"""
from __future__ import annotations

import pytest

from ..explain.narrative_check import BANNED_WORDS, check, tag_text_findings
from .translator import EXAMPLES, requires_translator, translate_folder, translate_sources

MEASURE = """/*
@description: Adults counted, ![](<#Initial Population>).
@intent: The query decides it.
*/
library CheckProbe version '1.0.0'

using FHIR version '4.0.1'

include FHIRHelpers version '4.0.1' called FHIRHelpers

parameter "Measurement Period" Interval<DateTime>

context Patient

/*
@description: Has a condition in the period: ![](<#Has Condition>).
*/
define "Has Condition":
  exists [Condition] C
    where C.recordedDate during "Measurement Period"

/*
@description: Everyone with [a condition](<#Has Condition>).
*/
define "Initial Population":
  "Has Condition"

define "Numerator":
  "Initial Population"
"""


@pytest.fixture(scope="module")
def findings():
    elms = translate_sources({"CheckProbe": MEASURE})
    return check(list(elms.values()), {"CheckProbe": MEASURE})


def _rules(findings, define=None):
    return sorted({f.rule for f in findings if f.define == define})


@requires_translator
def test_each_rule_fires_where_it_should(findings):
    # The library: missing Overview tags, and an implementation word in @intent.
    assert _rules(findings) == ["overview", "vocabulary"]
    assert {f.message for f in findings if f.rule == "overview"} == {
        "a measure library writes @scope", "a measure library writes @howToRead"}
    # A decision line (the `where` and its `during`) with no link in the define's prose.
    assert [f.message for f in findings if f.define == "Has Condition"] == ["no link covers decision line 2"]
    # The population cites no figure of its own, and the finding gives the embed to write.
    assert [f.message for f in findings if f.define == "Initial Population"] == [
        "embed its own figure once: ![](<#Initial Population>)"]
    # No @description at all, and no figure.
    assert _rules(findings, "Numerator") == ["description", "figure"]


@requires_translator
def test_the_check_skips_fhir_helpers(findings):
    assert not [f for f in findings if f.library == "FHIRHelpers"]


def test_tag_text_catches_what_the_translator_drops():
    """SPEC-NARRATIVE-NOTATION: read from the source, since the ELM has already lost it."""
    source = '/*\n@description: Names a "quoted" define, mails a@b and\n  * stars a line.\n*/\nlibrary X'
    assert sorted(f.message for f in tag_text_findings("X", source)) == [
        "@description: a double quote cuts the tag. Write names as `Name`",
        "@description: a line starting with * loses it. Write lists with -",
        "@description: an @ inside text ends the tag",
    ]


def test_a_comment_without_tags_is_not_tag_text():
    assert tag_text_findings("X", '/* a "plain" comment @ here */\nlibrary X') == []


def test_checked_words_are_whole_words():
    """`define` is checked, and `defined` is ordinary English and is not."""
    assert "define" in BANNED_WORDS and "defined" not in BANNED_WORDS


@requires_translator
def test_every_example_library_passes_the_check():
    """CONTENT-EXAMPLE-STANDARDS / SPEC-NARRATIVE-CHECK: zero findings over `examples/measures/`."""
    elms = translate_folder(EXAMPLES)
    sources = {}
    for path in EXAMPLES.glob("*.cql"):
        text = path.read_text(encoding="utf-8")
        name = next(line.split()[1] for line in text.splitlines() if line.startswith("library "))
        sources[name] = text
    found = check(list(elms.values()), sources)
    assert not found, "\n".join(map(str, found))
