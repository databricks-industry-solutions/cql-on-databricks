"""The Explorer's server (`APP-EXPLORER-HOST`): the one Databricks App that serves every module of the Explorer.

``contract.py`` says what a module provides, and ``app.py`` lists the modules with routes and builds the App from them.
Each module with routes is a subpackage (``specification/``), and the welcome tour has no routes.
"""

__all__ = ["create_app"]


def create_app():
    """Lazy re-export so `python -m cql_databricks_explorer` and tests can import the package without importing FastAPI
    until the app is actually built."""
    from .app import create_app as _create

    return _create()
