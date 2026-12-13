"""KNOWLEDGE-LAKE-DIRECT, BUILD-RESOLVE-COMPILE, APP-SPEC-MODEL — `/api/visualizer/translate` and `/api/visualizer/libraries/resolve` over the
shared resolution: the closure from the corpus, the root against every include, each include against its own."""
from __future__ import annotations

import json
from types import SimpleNamespace

from typing import Any

from fastapi import FastAPI
from fastapi.testclient import TestClient

from cql_databricks.data_bindings import KNOWLEDGE_TAG, Corpus, Library, TaggedSchema
from cql_databricks_common.compiler import CompilerError
from cql_databricks_visualizer.routes import compile as compile_routes

KNOWLEDGE = TaggedSchema(tag=KNOWLEDGE_TAG, name="quality_measures", catalog="k", schema="quality_measures")
ROOT = "library Root version '1.0.0'\ninclude Mid version '2.0.0'\ndefine X: 1\n"
MID = "library Mid version '2.0.0'\ninclude Base version '1.0.0'\ndefine Y: 1\n"
BASE = "library Base version '1.0.0'\ndefine Z: 1\n"


def _library(name: str, version: str, source: str) -> Library:
    return Library(name=name, version=version, url=f"http://x/Library/{name}", fhir_version=version, source=source,
                   description="", title="", kind="library", model="", data_requirements=[], knowledge=KNOWLEDGE)


class _Content:
    def __init__(self, libraries: list[Library]) -> None:
        self._corpus = Corpus(lambda *a: [], [KNOWLEDGE], libraries)

    def corpus(self) -> Corpus:
        return self._corpus


class _Compiler:
    def __init__(self, unreachable: set[str] = frozenset()) -> None:
        self.unreachable = unreachable
        self.calls: list[tuple[str, list[str]]] = []

    def translate(self, cql: str, includes: list[str] | None = None) -> dict[str, Any]:
        name = cql.split()[1]
        self.calls.append((name, [s.split()[1] for s in includes or []]))
        if name in self.unreachable:
            raise CompilerError(f"compiler unreachable translating {name}")
        return {"ok": True, "elm": "{}", "diagnostics": []}


def _client(compiler: _Compiler, libraries: list[Library]) -> TestClient:
    app = FastAPI()
    contents = SimpleNamespace(get=lambda name: _Content(libraries))
    app.include_router(compile_routes.router(compiler=compiler, contents=contents))
    return TestClient(app)


ALL = [_library("Root", "1.0.0", ROOT), _library("Mid", "2.0.0", MID), _library("Base", "1.0.0", BASE)]


def test_the_root_sees_its_closure_and_each_include_only_its_own() -> None:
    compiler = _Compiler()
    body = _client(compiler, ALL).post("/api/visualizer/translate", json={"cql": ROOT, "include_elm": True}).json()
    assert body["ok"] is True and body["diagnostics"] == []
    assert compiler.calls == [("Root", ["Base", "Mid"]), ("Base", []), ("Mid", ["Base"])]
    assert [(i["name"], i["version"], i["ok"]) for i in body["includes"]] == [("Base", "1.0.0", True),
                                                                              ("Mid", "2.0.0", True)]


def test_an_include_not_found_is_a_diagnostic() -> None:
    body = _client(_Compiler(), ALL[:2]).post("/api/visualizer/translate", json={"cql": ROOT}).json()
    assert body["ok"] is False
    assert body["diagnostics"] == ["Included library \"Base\" version 1.0.0 is not in the environment's knowledge."]


def test_an_include_the_compiler_cannot_reach_is_that_includes_diagnostic() -> None:
    body = _client(_Compiler(unreachable={"Mid"}), ALL).post(
        "/api/visualizer/translate", json={"cql": ROOT, "include_elm": True}).json()
    mid = next(i for i in body["includes"] if i["name"] == "Mid")
    assert mid["ok"] is False and "unreachable" in mid["diagnostics"][0]
    assert body["ok"] is True   # the root translated


def test_the_root_unreachable_is_a_502() -> None:
    r = _client(_Compiler(unreachable={"Root"}), ALL).post("/api/visualizer/translate", json={"cql": ROOT})
    assert r.status_code == 502


def test_explicit_includes_skip_resolution() -> None:
    compiler = _Compiler()
    body = _client(compiler, []).post("/api/visualizer/translate", json={"cql": ROOT, "includes": [MID, BASE]}).json()
    assert body["ok"] is True
    assert compiler.calls == [("Root", ["Mid", "Base"])]


class _ModeledTypes:
    """The one compiler call the modeled-types route makes. ``types=None`` is a compiler that cannot answer."""

    def __init__(self, types: list[str] | None) -> None:
        self.types = types

    def list_modeled_types(self) -> list[str]:
        if self.types is None:
            raise CompilerError("compiler unreachable listing modeled types")
        return self.types


def test_modeled_types_are_the_engines_resource_types() -> None:
    """SVC-RESOURCE-SCHEMA — the editor offers the types the engine models, and nothing else rides along."""
    body = _client(_ModeledTypes(["Encounter", "Patient"]), []).get("/api/visualizer/modeled-types").json()
    assert body == {"types": ["Encounter", "Patient"]}


def test_modeled_types_fail_loud_with_the_compilers_message_rather_than_an_empty_list() -> None:
    """SVC-RESOURCE-SCHEMA — an empty list would read as "the engine models nothing", so the failure is an
    error status carrying the compiler's own message."""
    response = _client(_ModeledTypes(None), []).get("/api/visualizer/modeled-types")
    assert response.status_code == 502
    assert response.json() == {"error": "compiler unreachable listing modeled types"}


class _TaggedCompiler(_Compiler):
    """Answers every library with ELM carrying one root tag, the way the translator writes it."""

    def translate(self, cql: str, includes: list[str] | None = None) -> dict[str, Any]:
        super().translate(cql, includes)
        name = cql.split()[1]
        elm = {"library": {"identifier": {"id": name, "version": "1.0.0"}, "annotation": [
            {"type": "Annotation", "t": [{"name": "description", "value": f"About {name}."}]}]}}
        return {"ok": True, "elm": json.dumps(elm), "diagnostics": []}


def test_the_narratives_ride_with_the_elm_they_were_parsed_from() -> None:
    """SPEC-NARRATIVE-NOTATION — every library's tags, parsed on the server, root first, on the response."""
    body = _client(_TaggedCompiler(), ALL).post("/api/visualizer/translate", json={"cql": ROOT, "include_elm": True}).json()
    assert [(n["library"], n["overview"]["description"]["text"]) for n in body["narratives"]] == [
        ("Root", "About Root."), ("Base", "About Base."), ("Mid", "About Mid.")]
