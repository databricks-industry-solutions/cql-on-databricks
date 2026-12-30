"""The Specification module's server (`APP-MODULE-CONTRACT`, `APP-EXPLORER-HOST`).

The App lists ``MODULE`` in ``app.py``. ``mount`` builds the Specification's routes from what the App shares. Its id is
``explorer``, the first segment of its URLs, so every route sits under ``/api/explorer/`` (`APP-MODULE-URLS`) and runs as
the signed-in user (`SEC-OBO`).
"""
from __future__ import annotations

from cql_databricks_common import config
from cql_databricks_common.compiler import compile_provider

from ..contract import Host, Module, Mount

from . import caching
from .calculation_env import calculation_env
from .data_bindings import app_contents
from .routes import (
    compile as compile_routes,
    genie as genie_routes,
    knowledge as knowledge_routes,
    runs as runs_routes,
    explorer as explorer_routes,
)

#: APP-EXPLORER-SCOPES — what the Specification's routes call with as the signed-in user.
#:   sql — every warehouse statement: durable calculations, result reads, the data-source lookups and the knowledge
#:         views.
#:   ai-gateway — the Genie panel's calls to the Genie One MCP server (`APP-GENIE-PANEL`).
#:   workspace.workspace, files — opening a library from a workspace folder or a volume (`RUN-ADDRESS-LOCATION`).
SCOPES = frozenset({"sql", "ai-gateway", "workspace.workspace", "files"})


def mount(host: Host) -> Mount:
    """The Specification's routers, built from the App's compiler client."""
    # KNOWLEDGE-LAKE-DIRECT — each environment's content, held per process; nothing is read until first asked.
    contents = app_contents()
    routers = (
        compile_routes.router(compiler=host.compiler, contents=contents),
        knowledge_routes.router(contents=contents),
        explorer_routes.router(contents=contents),
        # RUN-CLIENT-MIGRATION — caller-owned durable calculations and complete-selection reads.
        runs_routes.router(compiler=compile_provider(config.compiler_endpoint(), config.compiler_token()),
                           env=calculation_env(contents)),
        # APP-GENIE-PANEL — Genie One's View, hosted by the Specification; these routes reach Genie One as the user.
        genie_routes.router(),
    )
    # `generation` moves on every load and reload, and reading it never forces a load.
    return Mount(routers=routers, revision={"knowledge": lambda: [contents.generation]},
                 cacheable=caching.cacheable)


MODULE = Module(id="explorer", scopes=SCOPES, mount=mount)
