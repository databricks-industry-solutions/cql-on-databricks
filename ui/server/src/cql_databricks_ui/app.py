"""The UI App (`APP-UI-HOST`): the one Databricks App that serves every UI, and the shell they share.

It serves the built shell SPA (dist/), the routes every UI shares (health, the workspace host, the environments and the
cache revision), and each UI's own routes under ``/api/<id>/`` (`APP-UI-URLS`). Which UIs it serves is ``uis.json``'s
(`registry.py`); what a UI provides is ``contract.py``'s. Every data-touching call runs as the signed-in user
(`SEC-OBO`). Browser -> UI App -> Compiler Service / SQL warehouse.
"""
from __future__ import annotations

import logging
from collections.abc import Iterable, Sequence
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from cql_databricks_common import config
from cql_databricks_common.compiler import CompilerClient
from cql_databricks_common.environments import process_environments
from cql_databricks_common.warehouse import close_sessions
from cql_databricks_common.workspace import install_forwarded_identity

from . import registry
from .cache_stamp import CacheStamp, install as install_cache_revision
from .contract import UI, Host, Mount
from .routes import deployment as deployment_routes, environments as environments_routes

log = logging.getLogger("cql_databricks_ui")

#: APP-UI-SCOPES — the user API scopes the host's own routes call with: the environments are read on the user's
#: warehouse session. The App's scopes are these and every UI's together.
HOST_SCOPES = frozenset({"sql"})


def app_scopes(uis: Iterable[UI]) -> frozenset[str]:
    """APP-UI-SCOPES — every scope the App must declare: the host's and each UI's. Scopes belong to the App, not to a
    UI, so each UI's token carries them all."""
    out = set(HOST_SCOPES)
    for ui in uis:
        out |= ui.scopes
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


def _check_mount(ui: UI, mount: Mount) -> None:
    """APP-UI-URLS — every route of a UI sits under ``/api/<id>/``, so two UIs can never answer one path."""
    prefix = f"/api/{ui.id}/"
    outside = sorted(p for r in mount.routers for p in _routes(r) if not (p + "/").startswith(prefix))
    if outside:
        raise ValueError(f"UI {ui.id!r} serves routes outside {prefix}: {outside}")


def create_app(uis: Sequence[UI] | None = None) -> FastAPI:
    """The UI App. ``uis`` defaults to the servers ``uis.json`` lists; a test passes its own."""
    uis = registry.servers(registry.read()) if uis is None else tuple(uis)
    app = FastAPI(title="CQL on Databricks", version="0.1.0", lifespan=_lifespan)

    # PERF-RESPONSE-GZIP — /api/translate with include_elm returns ~3 MB of ELM JSON, which was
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
    # user for the process; the picker and every UI's runs share the one cache.
    environments = process_environments()
    host = Host(compiler=compiler, environments=environments)
    mounts = []
    for ui in uis:
        mount = ui.mount(host)
        _check_mount(ui, mount)
        mounts.append((ui, mount))

    # PERF-CACHE-REVISION — browser caching for the whole reading surface, with ONE thing that busts it. The stamp is a
    # digest of the stores each UI names and of the environments, plus this process's build, so a reload of any of
    # them invalidates every cached body here; `cache_stamp.py` holds the whole policy and states what the digest
    # cannot see. Each UI's readers are named `<id>.<name>`, so two UIs cannot collide.
    readers = {"environments": lambda: [environments.generation]}
    for ui, mount in mounts:
        readers.update({f"{ui.id}.{name}": read for name, read in mount.revision.items()})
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
    # APP-UI-URLS — each UI's routes, under `/api/<id>/`, in `uis.json`'s order.
    for _, mount in mounts:
        for router in mount.routers:
            app.include_router(router)

    # Serve the built SPA (Vite dist/) at the root, AFTER the /api routes. Absent until `npm run
    # ui:build`; tolerate that so the API is still usable in a fresh checkout.
    # APP-URL-ROUTING — the SPA uses BrowserRouter (history-based client-side routing). Non-API paths
    # that don't match a static asset must fall back to index.html so the React router can handle them
    # (e.g. /explorer/define or /welcome opened in a new tab or refreshed, `APP-UI-URLS`).
    dist = config.spa_dist_dir()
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
