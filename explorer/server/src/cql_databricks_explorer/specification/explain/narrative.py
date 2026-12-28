"""SPEC-NARRATIVE-NOTATION: a CQL annotation tag's text, parsed once, into the Specification's prose model.

An author writes the Specification's prose as annotation tags in the `.cql` source (`SPEC-NARRATIVE-TAGS`).
A tag's text is markdown in the app's one dialect (`explorer/web/src/specification/markdown.tsx`) plus `#` references to the
library's own declarations. `explorer/docs/design.md#narrative-tags` defines the notation. This module reads it.

ONE PARSER, ON THE SERVER. The translate route builds every library's narrative here and sends it with the
ELM it came from (`APP-SPEC-MODEL`). The client renders the segments and blocks and never parses a tag.
The narrative check (`narrative_check.py`) reads the same result, so the page and the check cannot
disagree about what a tag says.

ONLY TAGS. A tag says which declaration it belongs to. The free comment text (`annotation.s`) does not,
since the translator attaches the comment block above a declaration whatever it is about
(`SPEC-COMMENT-NARRATION`).

NOTHING IS GUESSED. A reference resolves against the declarations the ELM states, the way CQL resolves the
same name. One that does not resolve keeps its words (a bare figure keeps the absence mark), and the parse
reports it as a `Diagnostic`, which the check turns into a failure.
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Any

from ..document.model import (
    ChartReference, DefineReference, ListItem, MetricReference, NarratedCode, NarratedList,
    NarratedParagraph, NarratedTable, NarratedText, ParameterReference, ReadReference, Segment,
    SpanReference, TerminologyReference, TextRun,
)
from .reference_set import ReferenceSet, _grain, _has_metric, build_reference_set

#: SPEC-NARRATIVE-TAGS: the tags read above `library`, in Overview order. `nonGoal` repeats.
ROOT_TAGS = ("description", "intent", "clinicalRationale", "clinicalRecommendation", "scope", "nonGoal",
             "guidance", "howToRead")
#: The tags read above a `define`.
ELEMENT_TAGS = ("title", "description", "comment", "rationale", "guidance")

#: The mark a figure leaves in the plain-text projection, and in place of a figure that does not resolve.
ABSENT = "—"

#: SPEC-INLINE-CHART: the chart kinds a reference may ask for, and the ones built.
CHART_KINDS = ("progress", "sparkline", "histogram")
BUILT_CHARTS = ("progress", "histogram")

_IDENT = r"(?:[A-Za-z_][A-Za-z0-9_]*|`[^`\n]+`)"
_NAME = rf"{_IDENT}(?:\.{_IDENT})?"
_READ = rf"\[{_IDENT}(?:\s*:\s*{_IDENT})?\]"
_LINE = r"L\d+(?:-\d+)?"
_PARAMS = r"(?:\{[^{}\n]*\})?"
#: A link `[words](#target){params}` or a bare `#target{params}`, leftmost first. A bare `#` needs a name
#: or a read right after it, so `#1` and `# heading` stay text, and `\#` is a literal `#`.
_REFERENCE = re.compile(
    rf"\[(?P<ltext>[^\]\n]*)\]\(#(?P<ltarget>{_READ}|{_LINE}|{_NAME})\)(?P<lparams>{_PARAMS})"
    rf"|(?<![\\\w])#(?P<btarget>{_READ}|{_NAME})(?P<bparams>{_PARAMS})")
_LINE_TARGET = re.compile(r"^L(\d+)(?:-(\d+))?$")
_LIST_MARKER = re.compile(r"^\{\s*(?:(include|exclude)\s+)?(all|any)\s*\}$")

# The block grammar of `markdown.tsx`'s `blocks()`, line for line. `narrative-dialect.json` holds cases
# both parsers run, so the two cannot drift apart unnoticed.
_BULLET = re.compile(r"^\s*[-*]\s+(.+?)\s*$")
_NUMBERED = re.compile(r"^\s*\d+[.)]\s+(.+?)\s*$")
_FENCE = re.compile(r"^\s*```(.*)$")


@dataclass
class Diagnostic:
    """One thing a tag says that the notation cannot honour. The check reports each as a failure."""

    library: str
    define: str | None
    tag: str
    message: str

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {"library": self.library, "tag": self.tag, "message": self.message}
        if self.define is not None:
            out["define"] = self.define
        return out


@dataclass
class LibraryIndex:
    """What one library declares, read off its ELM, with the reference set that locates each use."""

    name: str
    version: str
    aliases: dict[str, str]
    defines: dict[str, Any]
    value_sets: set[str]
    codes: set[str]
    parameters: set[str]
    reference_set: ReferenceSet
    root_tags: list[tuple[str, str]]
    element_tags: dict[str, list[tuple[str, str]]]


@dataclass
class LibraryNarrative:
    """One library's authored prose, as the wire carries it (`narratives` on `/api/explorer/translate`)."""

    library: str
    version: str
    overview: dict[str, NarratedText] = field(default_factory=dict)
    non_goals: list[NarratedText] = field(default_factory=list)
    elements: dict[str, dict[str, NarratedText]] = field(default_factory=dict)
    diagnostics: list[Diagnostic] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        overview: dict[str, Any] = {k: v.to_dict() for k, v in self.overview.items()}
        if self.non_goals:
            overview["nonGoals"] = [n.to_dict() for n in self.non_goals]
        return {
            "library": self.library, "version": self.version, "overview": overview,
            "elements": {d: {k: v.to_dict() for k, v in f.items()} for d, f in self.elements.items()},
        }


def index_library(elm: dict[str, Any]) -> LibraryIndex:
    """One library's declarations and tags, from its ELM."""
    lib = elm.get("library") or elm
    ident = lib.get("identifier") or {}
    aliases: dict[str, str] = {}
    for inc in (lib.get("includes") or {}).get("def", []):
        if inc.get("localIdentifier") and inc.get("path"):
            aliases[inc["localIdentifier"]] = inc["path"].rsplit("/", 1)[-1]
    refset = build_reference_set(elm)
    defines = {d.name: d for d in refset.defines}
    element_tags: dict[str, list[tuple[str, str]]] = {}
    for stmt in (lib.get("statements") or {}).get("def", []):
        name = stmt.get("name")
        if isinstance(name, str) and name not in element_tags:
            tags = _tags(stmt.get("annotation"))
            if tags:
                element_tags[name] = tags
    return LibraryIndex(
        name=ident.get("id") or "?", version=ident.get("version") or "?", aliases=aliases,
        defines=defines,
        value_sets={v.get("name", "") for v in (lib.get("valueSets") or {}).get("def", [])},
        codes={c.get("name", "") for c in (lib.get("codes") or {}).get("def", [])},
        parameters={p.get("name", "") for p in (lib.get("parameters") or {}).get("def", [])},
        reference_set=refset, root_tags=_tags(lib.get("annotation")), element_tags=element_tags,
    )


def build_narratives(elms: list[dict[str, Any]]) -> list[LibraryNarrative]:
    """SPEC-NARRATIVE-NOTATION: every library's narrative, resolved against the whole closure.

    `elms` is the closure as compiled: the root and its includes. A qualified reference
    (`Common.`Qualifying Encounters``) resolves into the included library through the ELM's own include
    table, never by assuming an alias and a library name match.
    """
    indexes = [index_library(e) for e in elms]
    by_name = {i.name: i for i in indexes}
    return [narrate(i, by_name) for i in indexes]


def narrate(index: LibraryIndex, closure: dict[str, LibraryIndex]) -> LibraryNarrative:
    """One library's tags as prose. Unknown tags are ignored: the CQL vocabulary is open."""
    out = LibraryNarrative(library=index.name, version=index.version)
    seen: set[str] = set()
    for tag, value in index.root_tags:
        if tag not in ROOT_TAGS:
            continue
        if tag != "nonGoal" and tag in seen:
            continue
        seen.add(tag)
        prose = _Parser(index, closure, define=None, tag=tag, diagnostics=out.diagnostics).parse(value)
        if prose is None:
            continue
        if tag == "nonGoal":
            out.non_goals.append(prose)
        else:
            out.overview[tag] = prose
    for define, tags in index.element_tags.items():
        fields: dict[str, NarratedText] = {}
        for tag, value in tags:
            if tag not in ELEMENT_TAGS or tag in fields:
                continue
            prose = _Parser(index, closure, define=define, tag=tag, diagnostics=out.diagnostics).parse(value)
            if prose is not None:
                fields[tag] = prose
        if fields:
            out.elements[define] = fields
    return out


def _tags(annotation: Any) -> list[tuple[str, str]]:
    """The `{name, value}` pairs on an ELM element, in source order, from `Annotation` entries only."""
    out: list[tuple[str, str]] = []
    for entry in annotation if isinstance(annotation, list) else []:
        if not isinstance(entry, dict) or entry.get("type") != "Annotation":
            continue
        for t in entry.get("t") or []:
            if isinstance(t, dict) and isinstance(t.get("name"), str) and isinstance(t.get("value"), str):
                out.append((t["name"], t["value"]))
    return out


def dedent(value: str) -> list[str]:
    """A tag value as lines, with the comment's indentation removed.

    The translator keeps the first line from after `@name:` and every continuation line with the
    indentation it had inside the comment. The common indent of the continuation lines is that
    indentation, so it is removed: a fenced block keeps its own inner indentation and nothing else."""
    lines = value.strip("\n").split("\n")
    rest = [l for l in lines[1:] if l.strip()]
    cut = min((len(l) - len(l.lstrip()) for l in rest), default=0)
    return [lines[0].strip()] + [l[cut:].rstrip() if len(l) >= cut else l.strip() for l in lines[1:]]


@dataclass
class _Block:
    kind: str  # p | list | table | code
    text: str = ""
    items: list[str] = field(default_factory=list)
    numbered: bool = False
    marker: tuple[str, str] | None = None
    head: list[str] = field(default_factory=list)
    rows: list[list[str]] = field(default_factory=list)
    lang: str = ""


def blocks(lines: list[str]) -> list[_Block]:
    """The block structure, as `markdown.tsx` `blocks()` reads it, plus the list marker.

    A list marker is a line holding only `{include all}`, `{include any}`, `{exclude all}`,
    `{exclude any}`, `{all}` or `{any}`, directly above a list. It is part of the tag notation, not of
    the markdown dialect, since a FHIR markdown field has no use for it."""
    out: list[_Block] = []
    prose: list[str] = []
    marker: tuple[str, str] | None = None

    def flush() -> None:
        nonlocal prose
        for para in "\n".join(prose).split("\n\n") if prose else []:
            text = " ".join(l.strip() for l in para.split("\n")).strip()
            if text:
                out.append(_Block("p", text=text))
        prose = []

    i = 0
    while i < len(lines):
        line = lines[i]
        fence = _FENCE.match(line)
        if fence:
            flush()
            body: list[str] = []
            i += 1
            while i < len(lines) and not _FENCE.match(lines[i]):
                body.append(lines[i])
                i += 1
            out.append(_Block("code", text="\n".join(body), lang=fence.group(1).strip()))
            i += 1
            continue
        m = _LIST_MARKER.match(line.strip())
        if m:
            flush()
            marker = (m.group(1) or "plain", m.group(2))
            out.append(_Block("marker"))
            i += 1
            continue
        pattern = _BULLET if _BULLET.match(line) else _NUMBERED if _NUMBERED.match(line) else None
        if pattern:
            flush()
            items: list[str] = []
            while i < len(lines):
                item = pattern.match(lines[i])
                if item:
                    items.append(item.group(1))
                    i += 1
                    continue
                if lines[i].strip() == "" and i + 1 < len(lines) and pattern.match(lines[i + 1]):
                    i += 1
                    continue
                break
            own = marker if out and out[-1].kind == "marker" else None
            if own is not None:
                out.pop()
            out.append(_Block("list", items=items, numbered=pattern is _NUMBERED, marker=own))
            marker = None
            continue
        if "|" in line and i + 1 < len(lines) and _is_delimiter(lines[i + 1]):
            flush()
            head = _cells(line)
            rows: list[list[str]] = []
            i += 2
            while i < len(lines) and "|" in lines[i]:
                rows.append(_cells(lines[i]))
                i += 1
            out.append(_Block("table", head=head, rows=rows))
            continue
        prose.append(line)
        i += 1
    flush()
    return out


def _is_delimiter(line: str) -> bool:
    return "|" in line and "-" in line and re.fullmatch(r"[\s|:-]+", line) is not None


def _cells(line: str) -> list[str]:
    return [c.strip() for c in re.sub(r"\|$", "", re.sub(r"^\|", "", line.strip())).split("|")]


class _Parser:
    """One tag value, parsed and resolved in the library and the declaration it belongs to."""

    def __init__(self, index: LibraryIndex, closure: dict[str, LibraryIndex], *, define: str | None,
                 tag: str, diagnostics: list[Diagnostic]):
        self.index = index
        self.closure = closure
        self.define = index.defines.get(define) if define else None
        self.define_name = define
        self.tag = tag
        self.diagnostics = diagnostics

    def report(self, message: str) -> None:
        self.diagnostics.append(Diagnostic(self.index.name, self.define_name, self.tag, message))

    def parse(self, value: str) -> NarratedText | None:
        if "" in value:
            self.report("tag text holds a private-use character")
        parsed = blocks(dedent(value))
        lead: list[Segment] = []
        out_blocks: list[Any] = []
        for n, b in enumerate(parsed):
            if b.kind == "marker":
                self.report("a list marker must sit directly above a list")
                continue
            if b.kind == "p":
                segments = self.inline(b.text)
                if n == 0:
                    lead = segments
                else:
                    out_blocks.append(NarratedParagraph(segments=segments))
            elif b.kind == "list":
                kind, quantifier = b.marker if b.marker else ("plain", None)
                out_blocks.append(NarratedList(
                    kind=kind, quantifier=quantifier, numbered=b.numbered,
                    items=[ListItem(text=plain(segs), segments=segs) for segs in (self.inline(t) for t in b.items)]))
            elif b.kind == "table":
                for cell in [*b.head, *(c for r in b.rows for c in r)]:
                    if _REFERENCE.search(cell):
                        self.report("a table cell cannot hold a reference")
                out_blocks.append(NarratedTable(columns=b.head, rows=b.rows))
            elif b.kind == "code":
                out_blocks.append(NarratedCode(text=b.text, lang=b.lang))
        if not lead and not out_blocks:
            return None
        return NarratedText(text=plain(lead), provenance="authored", source_tag=self.tag,
                            segments=lead or [TextRun("")], blocks=out_blocks)

    def inline(self, text: str) -> list[Segment]:
        out: list[Segment] = []
        last = 0
        for m in _REFERENCE.finditer(text):
            if m.start() > last:
                out.append(TextRun(_unescape(text[last:m.start()])))
            out.append(self.reference(m))
            last = m.end()
        if last < len(text):
            out.append(TextRun(_unescape(text[last:])))
        return _merge(out)

    def reference(self, m: re.Match[str]) -> Segment:
        bare = m.group("btarget") is not None
        target = m.group("btarget") if bare else m.group("ltarget")
        words = "" if bare else m.group("ltext")
        params = _params(m.group("bparams") if bare else m.group("lparams"))
        fallback: Segment = TextRun(ABSENT if bare else words)

        line = _LINE_TARGET.match(target)
        if line:
            return self.line_link(line, words, params, bare, fallback)
        if target.startswith("["):
            return self.read(target, words, params, bare, fallback)

        found = self.resolve(target)
        if found is None:
            return fallback
        library, name, kind = found
        if kind == "parameter":
            if words:
                self.report(f"a parameter reference has no link text: [{words}]")
            if params:
                self.report(f"a parameter reference takes no parameters: {sorted(params)}")
            return ParameterReference(name=name)
        if kind in ("valueset", "code"):
            if bare:
                self.report(f"a value set or code needs link text: #{target}")
                return fallback
            if params:
                self.report(f"a value set or code takes no parameters: {sorted(params)}")
            return TerminologyReference(text=words, library=library, name=name,
                                        source_span=self.site(library, name, kind))
        if kind == "function":
            self.report(f"a function is not an element: {target}")
            return fallback
        # A define.
        if bare:
            return self.figure(library, name, params, fallback)
        if params:
            self.report(f"a bound phrase takes no parameters: {sorted(params)}")
        if not words.strip():
            self.report(f"a define reference needs link text: {target}")
            return fallback
        return DefineReference(text=words, library=library, define=name, kind="concept",
                               source_span=self.site(library, name, "define"))

    def resolve(self, target: str) -> tuple[str, str, str] | None:
        """`(declaring library, declared name, kind)` for a name, as CQL resolves it from this library."""
        parts = _split_name(target)
        if parts is None:
            self.report(f"not a CQL identifier: {target}")
            return None
        alias, name = parts
        if alias is None:
            lib = self.index
        else:
            path = self.index.aliases.get(alias)
            lib = self.closure.get(path) if path else None
            if lib is None:
                self.report(f"no include called {alias} in {self.index.name}")
                return None
        if name in lib.defines:
            return lib.name, name, "function" if lib.defines[name].is_function else "define"
        if name in lib.value_sets:
            return lib.name, name, "valueset"
        if name in lib.codes:
            return lib.name, name, "code"
        if name in lib.parameters:
            return lib.name, name, "parameter"
        self.report(f"{target} does not resolve in {lib.name}")
        return None

    def figure(self, library: str, name: str, params: dict[str, str], fallback: Segment) -> Segment:
        lib = self.closure[library]
        d = lib.defines[name]
        rendering, grain, chart, by = "count", "subject", None, None
        for key, value in params.items():
            if key in ("count", "share") and value == "":
                rendering = key
            elif key in ("subject", "element") and value == "":
                grain = key
            elif key in CHART_KINDS and value == "":
                chart = key
            elif key == "by" and value:
                by = value
            else:
                self.report(f"unknown parameter {key}{'=' + value if value else ''} on #{name}")
        if not _has_metric(d.returns):
            self.report(f"{name} has no figure (its result is a date or an interval)")
            return fallback
        if grain == "element" and _grain(d.returns) != "element":
            self.report(f"{name} has no element grain")
        if chart is None:
            if by is not None:
                self.report(f"by= applies to a histogram only, on #{name}")
            return MetricReference(library=library, define=name, grain=grain, rendering=rendering)
        if chart not in BUILT_CHARTS:
            self.report(f"the {chart} chart is unsupported (explorer/docs/design.md#narrative-tags)")
            return fallback
        if rendering != "count":
            self.report(f"a chart takes no share parameter, on #{name}")
        if chart == "histogram" and not by:
            self.report(f"a histogram names its cut: #{name}{{histogram by=age}}")
            return fallback
        if chart == "progress" and by is not None:
            self.report(f"by= applies to a histogram only, on #{name}")
        return ChartReference(chart=chart, library=library, define=name, grain=grain, by=by)

    def line_link(self, line: re.Match[str], words: str, params: dict[str, str], bare: bool,
                  fallback: Segment) -> Segment:
        if bare:
            self.report("a line link needs link text: [words](#L3)")
            return fallback
        if self.define is None:
            self.report("a line link belongs in a define's tags, not above the library")
            return TextRun(words)
        if params:
            self.report(f"a line link takes no parameters: {sorted(params)}")
        start = int(line.group(1))
        end = int(line.group(2) or start)
        if start < 1 or end < start or end > self.define.body_lines:
            self.report(f"#L{start}{'-' + str(end) if end != start else ''} is outside "
                        f"{self.define_name}, whose body has {self.define.body_lines} lines")
            return TextRun(words)
        return SpanReference(text=words, source_span=str(start) if start == end else f"{start}-{end}")

    def read(self, target: str, words: str, params: dict[str, str], bare: bool, fallback: Segment) -> Segment:
        inner = target[1:-1]
        written, _, filt = inner.partition(":")
        written = _unquote(written.strip())
        value_set = _unquote(filt.strip()) if filt else None
        if bare:
            self.report(f"a read needs link text: [words](#{target})")
            return fallback
        if params:
            self.report(f"a read takes no parameters: {sorted(params)}")
        pool = self.define.reads if self.define is not None else [
            r for d in self.index.defines.values() for r in d.reads]
        matches = [r for r in pool if r.written == written
                   and (value_set is None or value_set in (r.value_set, r.written_filter))]
        if not matches:
            where = self.define_name or self.index.name
            self.report(f"{target} is not a read {where} makes")
            return TextRun(words)
        # A QI-Core medication read expands into helper retrieves with no location of their own. The one
        # the author wrote is the located one.
        matches = [r for r in matches if r.line is not None] or matches
        profiles = {r.profile for r in matches}
        if len(profiles) > 1:
            self.report(f"{target} matches reads of {len(profiles)} profiles")
        r = matches[0]
        span = str(r.line) if self.define is not None and r.line is not None else None
        return ReadReference(text=words, profile=r.profile, resource_type=r.resource_type, source_span=span)

    def site(self, library: str, name: str, kind: str) -> str | None:
        """SPEC-INLINE-ANCHOR: the line where THIS define uses the thing, when it uses it directly."""
        if self.define is None:
            return None
        if kind == "define":
            for r in self.define.references:
                if r.name == name and (self.index.aliases.get(r.library, r.library) if r.library else
                                       self.index.name) == library:
                    return str(r.line) if r.line is not None else None
            return None
        pool = self.define.value_sets if kind == "valueset" else self.define.codes
        for r in pool:
            if r.name == name and r.library == library and r.line is not None:
                return str(r.line)
        return None


def _split_name(target: str) -> tuple[str | None, str] | None:
    m = re.fullmatch(rf"(?:(?P<alias>{_IDENT})\.)?(?P<name>{_IDENT})", target)
    if not m:
        return None
    return (_unquote(m.group("alias")) if m.group("alias") else None), _unquote(m.group("name"))


def _unquote(ident: str) -> str:
    return ident[1:-1] if len(ident) >= 2 and ident[0] == "`" and ident[-1] == "`" else ident


def _params(raw: str | None) -> dict[str, str]:
    out: dict[str, str] = {}
    for token in (raw or "").strip("{}").split():
        key, _, value = token.partition("=")
        out[key] = value
    return out


def _unescape(text: str) -> str:
    return text.replace("\\#", "#")


def _merge(segments: list[Segment]) -> list[Segment]:
    out: list[Segment] = []
    for s in segments:
        if isinstance(s, TextRun) and out and isinstance(out[-1], TextRun):
            out[-1] = TextRun(out[-1].text + s.text)
        elif not (isinstance(s, TextRun) and s.text == ""):
            out.append(s)
    return out


_INLINE_MARKUP = re.compile(r"\*\*([^*]+)\*\*|`([^`]+)`|\[([^\]]+)\]\((?:https?://)[^)\s]+\)")


def plain(segments: list[Segment]) -> str:
    """The plain-text projection: a nav row, a title, a tooltip. A figure or chart reads as the absence
    mark, a parameter as nothing, a bound phrase as its words, and inline markup as its text."""
    parts: list[str] = []
    for s in segments:
        if isinstance(s, TextRun):
            parts.append(s.text)
        elif isinstance(s, (MetricReference, ChartReference)):
            parts.append(ABSENT)
        elif isinstance(s, ParameterReference):
            continue
        else:
            parts.append(getattr(s, "text", ""))
    text = "".join(parts)
    return re.sub(r"\s+", " ", _INLINE_MARKUP.sub(lambda m: m.group(1) or m.group(2) or m.group(3), text)).strip()
