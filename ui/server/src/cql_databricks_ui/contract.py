"""APP-UI-CONTRACT — what a UI's server gives the UI App, and what the UI App gives it.

A UI is one product surface the UI App hosts: the Specification Explorer, the welcome tour, a review UI. A UI with a server
exposes one ``UI`` value. The UI App imports it by the module name ``uis.json`` gives (`APP-UI-HOST`), so the host
imports no UI by name in its code.

The host builds what every UI shares once (``Host``) and calls each UI's ``mount`` with it. A mount returns the UI's
routers, the stores its responses depend on (`PERF-CACHE-REVISION`), and which of its GETs a browser may cache. Every
route a UI serves sits under ``/api/<id>/`` (`APP-UI-URLS`), and the host refuses a mount with one outside it.
"""
from __future__ import annotations

from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass, field
from typing import Any

from fastapi import APIRouter

from cql_databricks.resolvers.environment import EnvironmentCache
from cql_databricks_common.compiler import CompilerClient


@dataclass(frozen=True)
class Host:
    """What the UI App builds once and hands every UI: the compiler's HTTP client and the environments, read as each
    signed-in user (`CLIENT-ENVIRONMENT-CACHE`), so every UI and the picker see one list."""

    compiler: CompilerClient
    environments: EnvironmentCache


def never_cacheable(path: str, query: str) -> bool:
    """A UI that names no cacheable GET has every response revalidated by a round trip."""
    return False


@dataclass(frozen=True)
class Mount:
    """One UI's HTTP surface, built from the ``Host``.

    ``revision`` names the stores whose contents move the revision (`PERF-CACHE-REVISION`), each a no-argument reader.
    ``cacheable`` says whether a GET of a path, with its query string, may be served from the browser's cache under
    revalidation. It is an allowlist, so a route nobody thought about is revalidated, never pinned.
    """

    routers: tuple[APIRouter, ...]
    revision: Mapping[str, Callable[[], Iterable[Any]]] = field(default_factory=dict)
    cacheable: Callable[[str, str], bool] = never_cacheable


@dataclass(frozen=True)
class UI:
    """One UI's server (`APP-UI-CONTRACT`).

    ``id`` is the UI's first path segment and its API prefix (`APP-UI-URLS`), and it must match its entry in
    ``uis.json``. ``scopes`` are the user API scopes its routes call with as the signed-in user (`APP-UI-SCOPES`).
    """

    id: str
    scopes: frozenset[str]
    mount: Callable[[Host], Mount]
