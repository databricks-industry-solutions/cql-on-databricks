"""CLIENT-ENVIRONMENT: the rows the discovery statement returns for an environment tagged the way the deploy tags one
(`DEPLOY-DEFAULT-ENVIRONMENT`), for tests of every package that resolves environments without a workspace.

Each of four schemas in ``catalog`` carries the name, its role and, on the default, the default tag: ``data``,
``knowledge``, ``results`` (official) and ``draft_results`` (draft), each after ``prefix``. The data and knowledge
schemas list their tables.
"""
from __future__ import annotations

from .environment import DATA, DEFAULT_TAG, DRAFT, KNOWLEDGE, NAME_TAG, OFFICIAL, ROLE_TAG

#: DEPLOY-DEFAULT-ENVIRONMENT: the schema of each role, by name.
SCHEMAS = {DATA: "data", KNOWLEDGE: "knowledge", OFFICIAL: "results", DRAFT: "draft_results"}

DATA_TABLES = ("patient", "condition", "encounter", "observation", "change_log")
KNOWLEDGE_TABLES = ("library", "measure", "valueset")


def tag(level: str, catalog: str, schema: str | None, table: str | None, name: str, value: str) -> dict:
    """One discovery row: a tag on a catalog, schema or table."""
    return {"level": level, "catalog_name": catalog, "schema_name": schema, "table_name": table, "tag_name": name,
            "tag_value": value}


def listed(catalog: str, schema: str, table: str) -> dict:
    """One discovery row: a table of a schema whose role is data or knowledge."""
    return {"level": "listed", "catalog_name": catalog, "schema_name": schema, "table_name": table,
            "tag_name": None, "tag_value": None}


def environment_rows(name: str, catalog: str, *, default: bool = False, prefix: str = "",
                     data: tuple[str, ...] = DATA_TABLES) -> list[dict]:
    """The rows of the environment ``name`` in ``catalog``, as the deploy tags it."""
    rows = []
    for role, schema in SCHEMAS.items():
        schema = prefix + schema
        rows += [tag("schema", catalog, schema, None, NAME_TAG, name),
                 tag("schema", catalog, schema, None, ROLE_TAG, role)]
        if default:
            rows.append(tag("schema", catalog, schema, None, DEFAULT_TAG, "true"))
        tables = data if role == DATA else KNOWLEDGE_TABLES if role == KNOWLEDGE else ()
        rows += [listed(catalog, schema, table) for table in tables]
    return rows


def standard_environment(name: str, catalog: str, *, default: bool = False, prefix: str = ""):
    """The :class:`~.environment.Environment` :func:`environment_rows` describe."""
    from .environment import read_environments

    (found,) = read_environments(environment_rows(name, catalog, default=default, prefix=prefix))
    return found
