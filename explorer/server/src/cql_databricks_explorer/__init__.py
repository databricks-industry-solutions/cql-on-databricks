"""Specification Explorer — the living Specification document, as a UI of the UI App (`APP-UI-CONTRACT`).

What it owns (`docs/architecture.md`): the Specification document (narrative and its provenance, lenses, outline, composition),
the derivations for reading it (`explain/`, the narration loader, the sample deck), opening and running a library
without editing it, the run log and the Genie panel. It owns no bindings and does not run measures: it asks the
client, like any other caller. ``ui.py`` is what the UI App mounts. The App itself, its shared routes and the SPA it
serves are the UI App's (`cql_databricks_ui`).
"""
