"""APP-MODULE-CONTRACT — what a module's server gives the Explorer's App, and what the App gives it.

A module is one visualization of the Explorer: the Specification, the welcome tour. A module with routes exposes one
``MODULE`` value, which the App lists in ``app.py`` (`APP-EXPLORER-HOST`).

The App builds what every module shares once (``Host``) and calls each module's ``mount`` with it. A mount returns the
module's routers, the stores its responses depend on (`PERF-CACHE-REVISION`), and which of its GETs a browser may cache.
Every route a module serves sits under ``/api/<id>/`` (`APP-MODULE-URLS`), and the App refuses a mount with one outside it.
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
    """What the App builds once and hands every module: the compiler's HTTP client and the environments, read as each
    signed-in user (`CLIENT-ENVIRONMENT-CACHE`), so every module and the picker see one list."""

    compiler: CompilerClient
    environments: EnvironmentCache


def never_cacheable(path: str, query: str) -> bool:
    """A module that names no cacheable GET has every response revalidated by a round trip."""
    return False


@dataclass(frozen=True)
class Mount:
    """One module's HTTP surface, built from the ``Host``.

    ``revision`` names the stores whose contents move the revision (`PERF-CACHE-REVISION`), each a no-argument reader.
    ``cacheable`` says whether a GET of a path, with its query string, may be served from the browser's cache under
    revalidation. It is an allowlist, so a route nobody thought about is revalidated, never pinned.
    """

    routers: tuple[APIRouter, ...]
    revision: Mapping[str, Callable[[], Iterable[Any]]] = field(default_factory=dict)
    cacheable: Callable[[str, str], bool] = never_cacheable


@dataclass(frozen=True)
class Module:
    """One module's server (`APP-MODULE-CONTRACT`).

    ``id`` is the module's first path segment and its API prefix (`APP-MODULE-URLS`), the same id its web side declares.
    ``scopes`` are the user API scopes its routes call with as the signed-in user (`APP-EXPLORER-SCOPES`).
    """

    id: str
    scopes: frozenset[str]
    mount: Callable[[Host], Mount]
