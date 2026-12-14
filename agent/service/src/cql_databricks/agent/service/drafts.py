"""AGENT-SAVE-DRAFT-LIBRARY, AGENT-EXPLORER-LINK — save a measure the user drafted into a folder of their own.

``save_library``.

**A DRAFT IS THE USER'S, NEVER OFFICIAL.** The tool writes files into a ``/Workspace`` folder as the signed-in user
(`SEC-OBO`), through the one import path (`CONTENT-IMPORT-MEASURES`). It never writes an environment's knowledge
(`DEC-NO-CONTENT-PUBLISHING`), so nobody else's measure changes.

**A DRAFT IS A VARIANT OF A MEASURE.** The Specification Explorer needs a measure's scoring and populations, so the folder holds
a ``Measure`` beside the ``Library``: the base measure's, under the draft's name and version, with a
``derived-from`` link to the base. A draft takes a new name, so it never hides a library of the environment's
knowledge at its folder location (`RUN-ADDRESS-LOCATION`).

**INCLUDES AND VALUE SETS STAY IN THE ENVIRONMENT.** The folder holds only the draft. Its includes resolve from the
folder first, then the environment's knowledge, as every folder location's do. The translation check runs the same
way, so a missing include fails the save and names itself. A draft declares only value sets that libraries in the
environment's knowledge already declare, which a run reads from the environment's terminology.
"""
from __future__ import annotations

import base64
import copy
from collections.abc import Callable
from typing import Any
from urllib.parse import quote, urlencode

from cql_databricks.compiler.libraries import LibraryFiles
from cql_databricks.data_bindings import parse_value_set_declarations
from cql_databricks.data_bindings.measure_import import FolderWriter, ImportContentError, import_measures

from .definitions import CorpusSource
from .experiments import Translator

#: The folder under the user's home that drafts go to by default.
DRAFTS_FOLDER = "cql-drafts"

#: The only root a draft is saved under. A ``/Volumes`` folder would need another user scope (`files`).
WORKSPACE_ROOT = "/Workspace/"

PROVENANCE = "draft"

_LIBRARY_TYPE = {"coding": [{"system": "http://terminology.hl7.org/CodeSystem/library-type",
                             "code": "logic-library"}]}

#: Fields of the base ``Measure`` that describe that resource alone, so a derived one drops them.
_NOT_DERIVED = ("id", "meta", "text", "identifier", "date")


class DraftSaveError(ValueError):
    """The draft can't be saved as given. Nothing was written."""


def save_library(cql: str, base: str, *, corpus: CorpusSource, translate: Translator,
                 files: Callable[[], LibraryFiles], writer: Callable[[], FolderWriter],
                 home: Callable[[], str], explorer: Callable[[], str], folder: str | None = None,
                 define: str | None = None, overwrite: bool = False, dry_run: bool = False) -> dict[str, Any]:
    """AGENT-SAVE-DRAFT-LIBRARY — save ``cql``, a variant of the measure ``base`` (``Name`` or ``Name@version``), as a
    draft measure in ``folder`` (default ``<home>/cql-drafts/<Name>-<version>``), and return a Specification Explorer link that
    opens it (`AGENT-EXPLORER-LINK`). ``dry_run`` checks everything and writes nothing. Raises
    :class:`DraftSaveError` naming what is wrong."""
    source = corpus()
    base_name, _, base_version = base.partition("@")
    base_lib = source.library(base_name, base_version or None)
    if base_lib is None:
        raise DraftSaveError(f"no library {base!r} in the environment's knowledge to derive the draft from")
    base_measure = source.measure_resource(base_lib.name, base_lib.version)
    if base_lib.kind != "measure" or base_measure is None:
        raise DraftSaveError(f"{base_lib.name} {base_lib.version} is a library, not a measure: a draft is a variant "
                             "of a measure, whose scoring and populations it keeps")

    translated = translate(cql, None)
    name, version = translated.get("library") or "", translated.get("version") or ""
    if not name or not version:
        raise DraftSaveError("the CQL has no library header with a name and a version: "
                             "write `library <Name> version '<version>'` first")
    if source.library(name) is not None:
        raise DraftSaveError(f"the environment's knowledge holds a library named {name}: give the draft a new name in "
                             "its library header, so it never hides that library")

    target = (folder or f"{home().rstrip('/')}/{DRAFTS_FOLDER}/{name}-{version}").rstrip("/")
    if not target.startswith(WORKSPACE_ROOT):
        raise DraftSaveError(f"{target} is not a /Workspace folder: a draft is saved only under /Workspace")
    folder_files = files()
    location = f"folder:{target}"
    if folder_files.is_dir(target):
        translated = translate(cql, location)
    if not translated.get("ok"):
        raise DraftSaveError(f"the CQL does not translate at {location}:\n- " +
                             "\n- ".join(_messages(translated.get("diagnostics") or [])))

    library_url = _sibling(base_lib.url, name)
    measure = _derived_measure(base_measure, name=name, version=version, library_url=library_url)
    library = _library(cql, name=name, version=version, url=library_url,
                       derived_from=f"{base_lib.url}|{base_lib.version}")
    known = {url for lib in source.libraries for _, url in parse_value_set_declarations(lib.source)}
    try:
        summary = import_measures([measure, library], folder=target, dry_run=dry_run, replace=overwrite,
                                  known_valuesets=known, files=folder_files, writer=writer())
    except ImportContentError as e:
        raise DraftSaveError(str(e)) from e

    out: dict[str, Any] = {"library": name, "version": version, "base": f"{base_lib.name}@{base_lib.version}",
                           "location": location, "measure": f"{measure['url']}|{version}",
                           "link": explorer_link(explorer(), location, name, version, define),
                           "dryRun": dry_run, "provenance": PROVENANCE}
    if not dry_run:
        out["files"] = summary.files
    return out


def explorer_link(ui_url: str, location: str, name: str, version: str, define: str | None = None) -> str:
    """AGENT-EXPLORER-LINK — the Specification Explorer URL that opens ``name@version`` at ``location`` in the Specification
    view (`APP-EXPLORER-URL`). It names no environment: the agent's tools run in the default one
    (`AGENT-DEFAULT-ENVIRONMENT`), which a link without ``env`` opens."""
    query = {"at": location, "open": f"{name}@{version}"}
    if define:
        query["crit"] = define
    return f"{ui_url.rstrip('/')}/explorer/define?{urlencode(query, quote_via=quote, safe=':/@')}"


def _sibling(canonical: str, name: str) -> str:
    """``canonical`` with its last segment replaced by ``name``: the draft's URL beside the base's."""
    return f"{canonical.split('|', 1)[0].rstrip('/').rsplit('/', 1)[0]}/{name}"


def _derived_measure(base: dict[str, Any], *, name: str, version: str, library_url: str) -> dict[str, Any]:
    """The base ``Measure`` under the draft's name: its scoring, populations and the rest kept as written."""
    measure = {k: v for k, v in copy.deepcopy(base).items() if k not in _NOT_DERIVED}
    derived_from = {"type": "derived-from", "resource": f"{base.get('url')}|{base.get('version')}"}
    title = base.get("title") or base.get("name") or name
    measure.update(url=_sibling(str(base.get("url") or library_url), name), name=name, version=version,
                   title=f"{title} (draft)", status="draft", experimental=True, library=[f"{library_url}|{version}"],
                   relatedArtifact=[*(measure.get("relatedArtifact") or []), derived_from])
    return measure


def _library(cql: str, *, name: str, version: str, url: str, derived_from: str) -> dict[str, Any]:
    return {"resourceType": "Library", "url": url, "name": name, "version": version, "status": "draft",
            "experimental": True, "type": _LIBRARY_TYPE,
            "relatedArtifact": [{"type": "derived-from", "resource": derived_from}],
            "content": [{"contentType": "text/cql", "data": base64.b64encode(cql.encode("utf-8")).decode("ascii")}]}


def _messages(diagnostics: list[Any]) -> list[str]:
    out = []
    for d in diagnostics:
        out.append(str(d.get("message") or d) if isinstance(d, dict) else str(d))
    return out or ["the translator reported no diagnostic"]
