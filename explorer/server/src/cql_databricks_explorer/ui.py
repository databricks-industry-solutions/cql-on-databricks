"""The Specification Explorer as a UI of the UI App (`APP-UI-CONTRACT`, `APP-UI-HOST`).

``uis.json`` names this module, and the UI App imports its ``UI`` value. ``mount`` builds the Specification Explorer's routes from
what the host shares. Every route sits under ``/api/explorer/`` (`APP-UI-URLS`) and runs as the signed-in user
(`SEC-OBO`).
"""
from __future__ import annotations

from cql_databricks_common import config
from cql_databricks_common.compiler import compile_provider

from cql_databricks_ui.contract import UI as UIServer, Host, Mount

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

#: APP-UI-SCOPES — what the Specification Explorer's routes call with as the signed-in user.
#:   sql — every warehouse statement: durable calculations, result reads, the data-source lookups and the knowledge
#:         views.
#:   ai-gateway — the Genie panel's calls to the Genie One MCP server (`APP-GENIE-PANEL`).
#:   workspace.workspace, files — opening a library from a workspace folder or a volume (`RUN-ADDRESS-LOCATION`).
SCOPES = frozenset({"sql", "ai-gateway", "workspace.workspace", "files"})


def mount(host: Host) -> Mount:
    """The Specification Explorer's routers, built from the host's compiler client."""
    # KNOWLEDGE-LAKE-DIRECT — each environment's content, held per process; nothing is read until first asked.
    contents = app_contents()
    routers = (
        compile_routes.router(compiler=host.compiler, contents=contents),
        knowledge_routes.router(contents=contents),
        explorer_routes.router(contents=contents),
        # RUN-CLIENT-MIGRATION — caller-owned durable calculations and complete-selection reads.
        runs_routes.router(compiler=compile_provider(config.compiler_endpoint(), config.compiler_token()),
                           env=calculation_env()),
        # APP-GENIE-PANEL — Genie One's View, hosted by the Specification Explorer; these routes reach Genie One as the user.
        genie_routes.router(),
    )
    # `generation` moves on every load and reload, and reading it never forces a load.
    return Mount(routers=routers, revision={"knowledge": lambda: [contents.generation]},
                 cacheable=caching.cacheable)


UI = UIServer(id="explorer", scopes=SCOPES, mount=mount)
