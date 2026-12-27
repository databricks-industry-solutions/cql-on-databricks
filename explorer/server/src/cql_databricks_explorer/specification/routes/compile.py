"""The compiler proxy (`SVC-PROTOCOL`, `BUILD-COMPILE-LINK`).

Everything here reaches the CQL Compiler Service over HTTP and holds no state of its own. It is a
PROXY and not a compiler: `APP-DECOUPLE` is what lets the BFF have no engine dependency at all, and the
one thing this layer adds is the include closure — resolved from knowledge, then sent as `deps` so the
engine can link a multi-library measure's cross-library `FunctionRef`s.

The example data source is provisioned by the deploy (`scripts/deploy/provision-examples.py`, CONTENT-EXAMPLE-PRELOAD); a
rerun of the deploy step repairs it.
"""
from __future__ import annotations

from typing import Any

import json
import logging

from fastapi import APIRouter
from fastapi.responses import JSONResponse

from cql_databricks_common.compiler import CompilerClient
from cql_databricks_common.compiler import CompilerError
from cql_databricks_explorer.specification.explain.narrative import build_narratives
from cql_databricks_explorer.specification.explain.reference_set import build_reference_set
from cql_databricks.compiler.resolve import ResolutionError, resolve, translate_includes, translate_root
from cql_databricks_explorer.specification.data_bindings import EnvironmentContents, files_for
from cql_databricks_explorer.specification.dto import TranslateRequest

log = logging.getLogger("cql_databricks_explorer")


def router(*, compiler: CompilerClient, contents: EnvironmentContents) -> APIRouter:

    router = APIRouter()

    @router.get("/api/explorer/modeled-types")
    def modeled_types() -> Any:
        # SVC-RESOURCE-SCHEMA — the FHIR resource types the engine actually models, so the Data Sources editor
        # offers only bindable entities (APP-NO-UI-MOCK). A compiler that cannot answer is an error with the
        # compiler's message, never an empty list: an empty list reads as "the engine models nothing".
        try:
            return {"types": compiler.list_modeled_types()}
        except CompilerError as e:
            return JSONResponse(status_code=502, content={"error": str(e)})

    @router.post("/api/explorer/translate")
    def translate(req: TranslateRequest) -> dict[str, Any]:
        # KNOWLEDGE-LAKE-DIRECT, BUILD-RESOLVE-COMPILE: when the caller doesn't pass explicit includes, resolve the
        # ``include`` closure from the knowledge corpus with the resolution every compiler caller uses, so
        # multi-library measures validate as authored. A truly-unresolvable include is surfaced as a diagnostic.
        # RUN-ADDRESS-LOCATION — with a location, includes resolve there first; a folder is read as the signed-in user.
        try:
            # DOC-ENVIRONMENT-PICKER: the includes not in the location resolve from the picked environment's knowledge.
            resolution = resolve(contents.get(req.environment), cql=req.cql or "", location=req.location,
                                 files=files_for(req.location))
        except (ResolutionError, ValueError) as e:
            return JSONResponse(status_code=400, content={"error": str(e)})
        has_explicit_includes = bool(req.includes)
        try:
            result = (compiler.translate(req.cql or "", req.includes) if has_explicit_includes
                      else translate_root(compiler.translate, resolution).to_dict())
        except CompilerError as e:
            return JSONResponse(status_code=502, content={"error": str(e)})
        extra = [] if has_explicit_includes else resolution.unresolved_messages()
        diagnostics = [*extra, *result.get("diagnostics", [])]
        response: dict[str, Any] = {
            "elm": result.get("elm"), "diagnostics": diagnostics,
            "ok": bool(result.get("ok")) and len(extra) == 0,
        }
        if req.include_elm and not has_explicit_includes:
            response["includes"] = [t.to_dict() for t in translate_includes(_reported(compiler), resolution)]
            # SPEC-EXPLAIN-INPUTS — the resolved reference set rides back WITH the ELM it was derived
            # from, rather than being fetched from a route of its own.
            #
            # WHY HERE AND NOT A `GET .../reference-set`. A separate route would have to compile the
            # closure a SECOND time to answer, and the two compiles could disagree — the client would
            # then hold an ELM-derived model and a reference set built from a different ELM, which is
            # precisely the two-determinations failure this is meant to END. Deriving it from the ELM
            # already in hand costs one walk, guarantees they describe the same compilation, and is the
            # only shape in which "one determination" is a property of the system rather than a hope.
            #
            # The BATCH case keeps its own path: `reference_set.py` has a CLI. That is not a second
            # derivation — it is the same function, run from a different entry point.
            response["referenceSets"] = _reference_sets(response)
            # SPEC-NARRATIVE-NOTATION — the closure's tags, parsed once here from the same ELM, so the client
            # renders them and never parses a tag (and the check reads the same parse).
            response["narratives"] = _narratives(response)
        return response

    def _reported(client: CompilerClient):
        """APP-SPEC-MODEL — an include the compiler cannot reach is that include's diagnostic, not the request's 502:
        the editor still shows the root and every include that did translate."""
        def translate(cql: str, includes) -> dict[str, Any]:
            try:
                return client.translate(cql, list(includes))
            except CompilerError as e:
                return {"elm": None, "diagnostics": [str(e)], "ok": False}
        return translate

    def _reference_sets(translated: dict[str, Any]) -> list[dict[str, Any]]:
        """SPEC-EXPLAIN-INPUTS — one reference set per library in the closure, root first.

        Derived from the ELM in this very response, so the client's document model and the reference set
        it resolves references against cannot describe two different compilations (`APP-SPEC-MODEL`).

        A library whose ELM is absent or unparseable is SKIPPED rather than faked: it means that library
        failed to compile, its diagnostics are already on the response, and an empty reference set for it
        would read as "this library reads nothing".
        """
        out: list[dict[str, Any]] = []
        for elm_json in [translated.get("elm"), *(i.get("elm") for i in translated.get("includes", []))]:
            if not elm_json:
                continue
            try:
                out.append(build_reference_set(json.loads(elm_json)).to_dict())
            except (ValueError, TypeError, AttributeError) as e:
                # Non-fatal by design: the document stands without it (references degrade to prose),
                # and taking a whole compile down over one unparseable library would be the wrong trade.
                log.warning("Reference set not derivable for one library in the closure: %s", e)
        return out

    def _narratives(translated: dict[str, Any]) -> list[dict[str, Any]]:
        """SPEC-NARRATIVE-NOTATION — one narrative per library in the closure, root first.

        Built from the ELM in this very response, like the reference sets. A library whose ELM is absent
        failed to compile, and its diagnostics are already on the response."""
        elms: list[dict[str, Any]] = []
        for elm_json in [translated.get("elm"), *(i.get("elm") for i in translated.get("includes", []))]:
            if not elm_json:
                continue
            try:
                elms.append(json.loads(elm_json) if isinstance(elm_json, str) else elm_json)
            except ValueError as e:
                log.warning("Narrative not derivable for one library in the closure: %s", e)
        return [n.to_dict() for n in build_narratives(elms)]

    return router
