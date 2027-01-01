"""The Explorer's App (`APP-EXPLORER-HOST`): the one Databricks App that serves every module of the Explorer.

It serves the built web SPA (dist/), the routes every module shares (health, the workspace host, the environments and
the cache revision), and each module's own routes under ``/api/<id>/`` (`APP-MODULE-URLS`). The modules with routes are
``MODULES``, and what a module provides is ``contract.py``'s. Every data-touching call runs as the signed-in user
(`SEC-OBO`). Browser -> the App -> Compiler Service / SQL warehouse.
"""
from __future__ import annotations

import logging
import re
from collections.abc import Iterable, Sequence
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, Request
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from cql_databricks_common import config
from cql_databricks_common.compiler import CompilerClient
from cql_databricks_common.environments import process_environments
from cql_databricks_common.warehouse import close_sessions
from cql_databricks_common.workspace import install_forwarded_identity

from .cache_stamp import CacheStamp, install as install_cache_revision
from .contract import Host, Module, Mount
from .routes import deployment as deployment_routes, environments as environments_routes
from .specification.module import MODULE as SPECIFICATION

log = logging.getLogger(__name__)

#: APP-EXPLORER-HOST — the modules with routes of their own. A module with no routes (the welcome tour) is listed only in
#: the web shell (`web/src/shell/modules.ts`).
MODULES: tuple[Module, ...] = (SPECIFICATION,)

#: APP-EXPLORER-SCOPES — the user API scopes the App's shared routes call with: the environments are read on the user's
#: warehouse session. The App's scopes are these and every module's together.
HOST_SCOPES = frozenset({"sql"})

#: APP-MODULE-URLS — a module id is its first path segment and its API prefix: lower-case letters, digits and hyphens.
_ID = re.compile(r"^[a-z][a-z0-9-]*$")

#: Path segments the App serves itself, which no module may take.
RESERVED_IDS = frozenset({"api", "assets"})


def app_scopes(modules: Iterable[Module]) -> frozenset[str]:
    """APP-EXPLORER-SCOPES — every scope the App must declare: its own and each module's. Scopes belong to the App, not to a
    module, so every module's token carries them all."""
    out = set(HOST_SCOPES)
    for module in modules:
        out |= module.scopes
    return frozenset(out)


@asynccontextmanager
async def _lifespan(app: FastAPI):
    """RUN-CLIENT-SESSION-REUSE — the held warehouse sessions end with the process."""
    try:
        yield
    finally:
        close_sessions()


def _routes(router) -> Iterable[str]:
    for route in router.routes:
        path = getattr(route, "path", None)
        if path is not None:
            yield path


def _check_ids(modules: Sequence[Module]) -> None:
    """APP-MODULE-URLS — a bad id, a reserved one or a repeated one fails the App before it serves anything."""
    ids = [m.id for m in modules]
    bad = [i for i in ids if not _ID.match(i) or i in RESERVED_IDS]
    if bad:
        raise ValueError(f"invalid module ids {bad}: lower-case letters, digits and hyphens, not {sorted(RESERVED_IDS)}")
    if len(set(ids)) != len(ids):
        raise ValueError(f"a module id is listed twice: {ids}")


def _check_mount(module: Module, mount: Mount) -> None:
    """APP-MODULE-URLS — every route of a module sits under ``/api/<id>/``, so two modules can never answer one path."""
    prefix = f"/api/{module.id}/"
    outside = sorted(p for r in mount.routers for p in _routes(r) if not (p + "/").startswith(prefix))
    if outside:
        raise ValueError(f"module {module.id!r} serves routes outside {prefix}: {outside}")


def spa_dist_dir() -> Path:
    """APP-EXPLORER-HOST, DEC-SPA-OUTPUT — the one path the Explorer App serves the built web SPA from: `dist/` inside this
    package. The build writes `explorer/web/dist`. The release build copies it here before it builds this package's
    wheel (`scripts/release/build.sh`), and `scripts/run-app.sh` copies the build here for a local run. Absent under
    `run-app.sh --dev`, where Vite serves the SPA: the App then serves the API only and logs it."""
    return Path(__file__).resolve().parent / "dist"


def create_app(modules: Sequence[Module] | None = None) -> FastAPI:
    """The App. ``modules`` defaults to ``MODULES``; a test passes its own."""
    modules = MODULES if modules is None else tuple(modules)
    _check_ids(modules)
    app = FastAPI(title="CQL on Databricks", version="0.1.0", lifespan=_lifespan)

    # PERF-RESPONSE-GZIP — /api/explorer/translate with include_elm returns ~3 MB of ELM JSON, which was
    # going over the wire uncompressed even though the browser asks for gzip. ELM is extremely
    # repetitive: measured on a nine-library closure, level 6 takes it to 250 KB (8.2%) for 18 ms of
    # CPU, where level 9 buys 0.8% more for 3.4x the cost. Starlette excludes text/event-stream by
    # default (DEFAULT_EXCLUDED_CONTENT_TYPES), so the SSE progress streams are untouched — their
    # chunks would otherwise sit in zlib's buffer, since the responder never flushes per chunk.
    #
    # THAT EXCLUSION IS A VERSION FLOOR, NOT A PROPERTY OF THE MIDDLEWARE (starlette>=0.46, pinned in
    # pyproject.toml AND deploy/requirements.txt). It arrived in 0.46 and the deployed App ran below it
    # for a while, gzipping every SSE stream: the compute gauge sat on the client's own "connecting…"
    # for the whole of a Job that was running normally, then took the entire run's events at once when
    # the stream closed. Nothing here can detect that — the middleware reports no encoding decision — so
    # the floor is the only thing holding it, and lowering it re-opens the bug in the deployed App only.
    app.add_middleware(GZipMiddleware, minimum_size=1024, compresslevel=6)

    compiler = CompilerClient(config.compiler_endpoint(), config.compiler_token())
    # DOC-ENVIRONMENT-PICKER, CLIENT-ENVIRONMENT-CACHE — the environments, read as each signed-in user and kept per
    # user for the process; the picker and every module's runs share the one cache.
    environments = process_environments()
    host = Host(compiler=compiler, environments=environments)
    mounts = []
    for module in modules:
        mount = module.mount(host)
        _check_mount(module, mount)
        mounts.append((module, mount))

    # PERF-CACHE-REVISION — browser caching for the whole reading surface, with ONE thing that busts it. The stamp is a
    # digest of the stores each module names and of the environments, plus this process's build, so a reload of any of
    # them invalidates every cached body here; `cache_stamp.py` holds the whole policy and states what the digest
    # cannot see. Each module's readers are named `<id>.<name>`, so two modules cannot collide.
    readers = {"environments": lambda: [environments.generation]}
    for module, mount in mounts:
        readers.update({f"{module.id}.{name}": read for name, read in mount.revision.items()})
    cacheable = tuple(mount.cacheable for _, mount in mounts)
    install_cache_revision(app, CacheStamp(version=app.version, readers=readers,
                                           cacheable=lambda path, query: any(c(path, query) for c in cacheable)))

    # SEC-OBO — bind the signed-in user's forwarded credentials to the request context, so that
    # `workspace.user_client()` can act as them from anywhere in the call graph.
    #
    # INSTALLED LAST, SO IT RUNS FIRST: Starlette runs the last-registered middleware outermost. The
    # cache stamp above is computed in its own middleware, per user; registered before it,
    # the binding ran inside the stamp and the stamp saw no user at all.
    install_forwarded_identity(app)

    # ---------------------------------------------------------------- the HTTP surface
    #
    # One router per concern (`routes/`), each built from an already-assembled collaborator set.
    #
    # ORDER IS LOAD-BEARING, and it is stated here rather than inside any router. Everything below is
    # registered BEFORE the SPA catch-all, because that catch-all matches `/{path:path}` and swallows
    # whatever follows it. `tests/test_app_routes.py` pins the order for exactly that reason.
    app.include_router(deployment_routes.router(compiler=compiler))
    app.include_router(environments_routes.router(environments=environments))
    # APP-MODULE-URLS — each module's routes, under `/api/<id>/`, in `MODULES`' order.
    for _, mount in mounts:
        for router in mount.routers:
            app.include_router(router)

    # Serve the built SPA (Vite dist/) at the root, AFTER the /api routes. Absent until `npm run
    # explorer:build`; tolerate that so the API is still usable in a fresh checkout.
    # APP-URL-ROUTING — the SPA uses BrowserRouter (history-based client-side routing). Non-API paths
    # that don't match a static asset must fall back to index.html so the React router can handle them
    # (e.g. /explorer/define or /welcome opened in a new tab or refreshed, `APP-MODULE-URLS`).
    dist = spa_dist_dir()
    if dist.is_dir():
        index_html = dist / "index.html"
        app.mount("/assets", StaticFiles(directory=str(dist / "assets")), name="assets")

        @app.get("/{path:path}")
        async def _spa_fallback(request: Request, path: str) -> FileResponse:
            # Serve the actual file if it exists in dist/ (favicon, manifest, etc.), else index.html.
            candidate = dist / path
            if candidate.is_file():
                return FileResponse(str(candidate))
            return FileResponse(str(index_html))
    else:
        log.warning("SPA dist not found at %s; serving the API only. `scripts/run-app.sh` without --dev builds the "
                    "SPA and copies it here.", dist)

    return app
