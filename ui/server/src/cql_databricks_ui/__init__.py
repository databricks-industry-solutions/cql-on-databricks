"""The UI App (`APP-UI-HOST`): the one Databricks App that serves every UI, and the shell they share.

``contract.py`` says what a UI provides, ``registry.py`` reads which UIs ship (``uis.json``), and ``app.py`` builds the
App from them. The UIs themselves (the Specification Explorer, the welcome tour) are their own features.
"""

__all__ = ["create_app"]


def create_app():
    """Lazy re-export so `python -m cql_databricks_ui` and tests can import the package without importing FastAPI
    until the app is actually built."""
    from .app import create_app as _create

    return _create()
