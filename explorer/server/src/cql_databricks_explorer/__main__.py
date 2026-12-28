"""`python -m cql_databricks_explorer` — run the Explorer's App with uvicorn (`APP-EXPLORER-HOST`).

Local dev: `PORT=3000 python -m cql_databricks_explorer` (the Vite dev server proxies /api here). Requires a running
CQL Compiler Service (CQL_COMPILER_ENDPOINT); `scripts/run-app.sh` starts both.
"""
from __future__ import annotations

from pathlib import Path

from cql_databricks_explorer.serve import serve


def main() -> None:
    # A local run reloads on a change anywhere in the package, every module's server included.
    serve("cql_databricks_explorer:create_app", default_port=3000, reload_dirs=[str(Path(__file__).parent)])


if __name__ == "__main__":
    main()
