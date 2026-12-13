"""`python -m cql_databricks_ui` — run the UI App's backend with uvicorn (`APP-UI-HOST`).

Local dev: `PORT=3000 python -m cql_databricks_ui` (the Vite dev server proxies /api here). Requires a running CQL
Compiler Service (CQL_COMPILER_ENDPOINT); `scripts/run-app.sh` starts both.
"""
from __future__ import annotations

from cql_databricks_ui.serve import serve


def main() -> None:
    serve("cql_databricks_ui:create_app", default_port=3000, reload_dirs=_reload_dirs())


def _reload_dirs() -> list[str]:
    """APP-UI-HOST — a local run reloads on a change to the host or to any listed UI's server package."""
    import importlib.util
    from pathlib import Path

    from cql_databricks_ui import registry

    dirs = [str(Path(__file__).parent)]
    for entry in registry.read().uis:
        if entry.server:
            spec = importlib.util.find_spec(entry.server.split(".")[0])
            if spec and spec.submodule_search_locations:
                dirs.extend(spec.submodule_search_locations)
    return dirs


if __name__ == "__main__":
    main()
