"""SPEC-NARRATIVE-CHECK: holds a library's narrative tags to the notation and the authoring rules.

A FUNCTION, NOT ONLY A TEST. `check()` takes the compiled closure (and, when it has them, the CQL sources)
and returns findings. The test over `examples/measures/` calls it, the command line below calls it, and
any future writer of tags (a Genie agent, an editing view) can call it before saving. It reads the same
parse the page renders (`narrative.py`), so a tag the check passes is the tag the reader sees.

Usage:
    python -m cql_databricks_explorer.specification.explain.narrative_check <elm-dir> [--cql <cql-dir>]
or, compiling first: `explorer/scripts/check-narratives.sh [cql-dir]`.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterable

from ..document.model import (
    ChartReference, DefineReference, MetricReference, NarratedCode, NarratedList, NarratedParagraph,
    NarratedText, ReadReference, Segment, SpanReference, TerminologyReference,
)
from .narrative import LibraryIndex, LibraryNarrative, index_library, narrate, plain
from .reference_set import _has_metric

#: Libraries the check skips: published as they are, never narrated here.
SKIP = frozenset({"FHIRHelpers"})

#: SPEC-EXPLAIN-VOICE: the implementation words a clinician's sentence never needs. Matched as whole words,
#: any case. The skill (`agent/skills/clinical-explain/SKILL.md`) lists the same words, and a test holds the
#: two lists equal. Words with an everyday clinical sense ("list" in *problem list*, "arm", "set aside")
#: are the skill's judgement, not this list's.
BANNED_WORDS = (
    "union", "intersection", "predicate", "operand", "expression", "query", "retrieve", "value set",
    "define", "library", "boolean", "null", "truthy", "cardinality", "parse", "evaluate",
)
#: SPEC-EXPLAIN-VOICE: hyperbole and throat-clearing, matched as phrases, any case.
BANNED_PHRASES = (
    "the distinction matters", "it is important to note", "critically", "notably", "the key insight",
    "this is the single most", "deceptively simple", "the real substance of",
)

#: SPEC-NARRATIVE-CHECK: the Overview tags every measure library writes itself.
MEASURE_TAGS = ("description", "intent", "scope", "howToRead")

_TAG_START = re.compile(r"^\s*@([A-Za-z][A-Za-z0-9_]*):")
_COMMENT = re.compile(r"/\*(.*?)\*/", re.S)


@dataclass(frozen=True)
class Finding:
    """One rule a library's narrative breaks."""

    library: str
    define: str | None
    rule: str
    message: str

    def __str__(self) -> str:
        where = f"{self.library}.{self.define}" if self.define else self.library
        return f"{where}: [{self.rule}] {self.message}"

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"library": self.library, "rule": self.rule, "message": self.message}
        if self.define:
            out["define"] = self.define
        return out


def check(elms: list[dict[str, Any]], sources: dict[str, str] | None = None) -> list[Finding]:
    """Every finding for every library in the closure except `SKIP`.

    `sources` maps a library name to its CQL text. With it, the check also reads the raw tag text, which
    is the only way to catch what the translator drops (see `tag_text_findings`)."""
    indexes = [index_library(e) for e in elms]
    closure = {i.name: i for i in indexes}
    out: list[Finding] = []
    for index in indexes:
        if index.name in SKIP:
            continue
        narrative = narrate(index, closure)
        out.extend(library_findings(index, narrative))
        if sources and index.name in sources:
            out.extend(tag_text_findings(index.name, sources[index.name]))
    return out


def library_findings(index: LibraryIndex, narrative: LibraryNarrative) -> list[Finding]:
    """The rules that read the parsed narrative."""
    out = [Finding(d.library, d.define, "reference", d.message) for d in narrative.diagnostics]
    lib = index.name

    if "Initial Population" in index.defines:
        for tag in MEASURE_TAGS:
            if tag not in narrative.overview:
                out.append(Finding(lib, None, "overview", f"a measure library writes @{tag}"))

    for tag, prose in [*narrative.overview.items(), *(("nonGoal", n) for n in narrative.non_goals)]:
        out.extend(_vocabulary(lib, None, tag, prose))

    for name, define in index.defines.items():
        if define.is_function:
            continue
        fields = narrative.elements.get(name, {})
        if "description" not in fields:
            out.append(Finding(lib, name, "description", "every define has a @description"))
        for tag, prose in fields.items():
            out.extend(_vocabulary(lib, name, tag, prose))
        segments = [s for prose in fields.values() for s in _segments(prose)]
        covered: set[int] = set()
        for s in segments:
            span = getattr(s, "source_span", None)
            if span:
                lo, _, hi = span.partition("-")
                covered.update(range(int(lo), int(hi or lo) + 1))
        missing = [line for line in define.decisions if line not in covered]
        if missing:
            out.append(Finding(lib, name, "coverage",
                               f"no link covers decision line{'s' if len(missing) > 1 else ''} "
                               f"{', '.join(map(str, missing))}"))
        if _has_metric(define.returns) and not any(
                isinstance(s, (MetricReference, ChartReference)) and s.define == name and s.library == lib
                for s in segments):
            target = f"<#{name}>" if " " in name else f"#{name}"
            out.append(Finding(lib, name, "figure", f"embed its own figure once: ![]({target})"))
    return out


def tag_text_findings(library: str, source: str) -> list[Finding]:
    """SPEC-NARRATIVE-NOTATION: what the CQL translator (cqframework 4.8.0) cannot carry in a tag.

    Read from the SOURCE, because the ELM has already lost it: a double quote makes the translator keep
    only the text from the quote to the end of its line, an `@` inside text ends the tag, and a line
    starting with `*` loses the `*` as comment decoration."""
    out: list[Finding] = []
    for m in _COMMENT.finditer(source):
        body = m.group(1)
        lines = body.split("\n")
        if not any(_TAG_START.match(l) for l in lines):
            continue
        tag = "?"
        for line in lines:
            start = _TAG_START.match(line)
            if start:
                tag = start.group(1)
                text = line[start.end():]
            else:
                text = line
                if line.lstrip().startswith("*"):
                    out.append(Finding(library, None, "tag-text",
                                       f"@{tag}: a line starting with * loses it. Write lists with -"))
            if '"' in text:
                out.append(Finding(library, None, "tag-text",
                                   f"@{tag}: a double quote cuts the tag. Write names as `Name`"))
            if "@" in text:
                out.append(Finding(library, None, "tag-text", f"@{tag}: an @ inside text ends the tag"))
    return out


def _segments(prose: NarratedText) -> Iterable[Segment]:
    yield from prose.segments
    for b in prose.blocks:
        if isinstance(b, NarratedParagraph):
            yield from b.segments
        elif isinstance(b, NarratedList):
            for item in b.items:
                yield from item.segments


def _vocabulary(library: str, define: str | None, tag: str, prose: NarratedText) -> list[Finding]:
    texts = [plain(list(prose.segments))]
    for b in prose.blocks:
        if isinstance(b, NarratedParagraph):
            texts.append(plain(b.segments))
        elif isinstance(b, NarratedList):
            texts.extend(plain(i.segments) for i in b.items)
        elif not isinstance(b, NarratedCode):
            texts.extend(" ".join(r) for r in [b.columns, *b.rows])
    # Inline code is quoted CQL, not prose.
    text = re.sub(r"`[^`]*`", " ", " ".join(texts)).lower()
    out: list[Finding] = []
    for word in BANNED_WORDS:
        if re.search(rf"\b{re.escape(word)}\b", text):
            out.append(Finding(library, define, "vocabulary", f"@{tag} uses the implementation word '{word}'"))
    for phrase in BANNED_PHRASES:
        if phrase in text:
            out.append(Finding(library, define, "vocabulary", f"@{tag} uses '{phrase}'"))
    return out


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("elm_dir", type=Path, help="a folder of ELM JSON, one file per library")
    parser.add_argument("--cql", type=Path, default=None, help="the folder of the CQL sources")
    args = parser.parse_args(argv)
    elms = [json.loads(p.read_text(encoding="utf-8")) for p in sorted(args.elm_dir.glob("*.json"))]
    sources = None
    if args.cql:
        sources = {}
        for p in sorted(args.cql.glob("*.cql")):
            text = p.read_text(encoding="utf-8")
            m = re.search(r"^\s*library\s+([A-Za-z_][A-Za-z0-9_]*)", text, re.M)
            if m:
                sources[m.group(1)] = text
    findings = check(elms, sources)
    for f in findings:
        print(f)
    print(f"{len(findings)} finding{'s' if len(findings) != 1 else ''} in {len(elms)} libraries")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
