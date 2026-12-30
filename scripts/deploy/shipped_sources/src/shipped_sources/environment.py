"""DEPLOY-DEFAULT-ENVIRONMENT, DATA-ENVIRONMENT-LAYOUT — build an environment in a catalog, as the deployer.

An environment is a set of tagged schemas (`CLIENT-ENVIRONMENT`). The deploy gives each environment it builds four
schemas in one catalog, one per role, each named for its role after the environment's prefix: ``data``,
``knowledge``, ``results`` (official) and ``draft_results`` (draft), after ``schema_prefix`` in a sandbox
(`DEPLOY-SANDBOX`). The deploy's environment is in ``uc_catalog``: its schemas and grants are bundle resources
(``databricks.yml``), and the deploy fills them with :func:`fill`. :func:`build` also makes the schemas and grants, for an environment
landed outside the bundle under a prefix its caller names:

1. the schemas (:func:`build` only), then the tables the content is written to, in the data and knowledge schemas
   (the import and the population lander);
2. the tags, last, once everything a run reads exists: each schema's name and role, and the default tag only if no
   other environment the deployer can see is the default. Then the catalog tags an earlier release set are removed,
   after the schemas carry the name, so the environment is found throughout;
3. the grants of ``DEPLOY-DEFAULT-ENVIRONMENT`` (:func:`build` only).

Every statement is idempotent, and any failure raises, which fails the deploy.
"""
from __future__ import annotations

import logging
from collections.abc import Callable, Mapping

from cql_databricks.resolvers.environment import (DATA, DEFAULT_TAG, DRAFT, KNOWLEDGE, NAME_TAG, OFFICIAL, ROLE_TAG,
                                                  EnvironmentResolver)

log = logging.getLogger("shipped_sources.environment")

#: DATA-ENVIRONMENT-LAYOUT — the schema the deploy gives each role, before the prefix. The same names as
#: ``cql_databricks.resolvers.environment_rows.SCHEMAS``, which the shipped sources' tests check.
SCHEMA_NAMES: dict[str, str] = {DATA: "data", KNOWLEDGE: "knowledge", OFFICIAL: "results", DRAFT: "draft_results"}

#: DATA-ENVIRONMENT-LAYOUT — every schema of an environment, by name before the prefix, and what each holds. The
#: knowledge schema's describes the environment's knowledge in the Explorer's Open menu (`DOC-OPEN-SAVE`).
SCHEMAS: dict[str, str] = {
    "data": "Data: one table or view per FHIR type holding resource and patient_id (BIND-CONTRACT), and change_log",
    "knowledge": "Example measures, with their libraries and value sets",
    "results": "Published results, written by their publishers",
    "draft_results": "Each user's own results, one table per result, owned by its writer",
}

#: DEPLOY-DEFAULT-ENVIRONMENT — the catalog tags an earlier release made an environment with, which :func:`fill`
#: removes. The version tag marks that layout.
OLD_VERSION_TAG = "cql_databricks_environment_version"
OLD_CATALOG_TAGS = (NAME_TAG, OLD_VERSION_TAG, DEFAULT_TAG)

#: DATA-CHANGE-LOG-PERIODS — the change log's name among the data tables.
CHANGE_LOG = "change_log"

_CATALOG_TAGS = "SELECT tag_name, tag_value FROM system.information_schema.catalog_tags WHERE catalog_name = :catalog"


def quote(*parts: str) -> str:
    return ".".join("`" + part.replace("`", "``") + "`" for part in parts)


def _literal(value: str) -> str:
    return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"


def schema_name(role: str, prefix: str = "") -> str:
    """DEPLOY-SANDBOX — the schema of ``role``, after ``prefix``."""
    return prefix + SCHEMA_NAMES[role]


def schema_statements(catalog: str, prefix: str = "") -> list[str]:
    """DATA-ENVIRONMENT-LAYOUT — every schema of the environment in ``catalog``."""
    return [f"CREATE SCHEMA IF NOT EXISTS {quote(catalog, prefix + schema)} COMMENT {_literal(comment)}"
            for schema, comment in SCHEMAS.items()]


def data_table(catalog: str, fhir_type: str, prefix: str = "") -> str:
    """BIND-PUBLISHED-VIEW, BIND-CONTRACT, DATA-SUBJECT-KEY — ``fhir_type``'s table in the data schema, named for the
    type in lower case, which holds the contract itself: the subject key ``patient_id`` and the ``resource`` struct."""
    return quote(catalog, schema_name(DATA, prefix), fhir_type.lower())


def change_log_statement(catalog: str, prefix: str = "") -> str:
    """DATA-CHANGE-LOG-PERIODS — the change log table in the data schema."""
    return (f"CREATE TABLE IF NOT EXISTS {quote(catalog, schema_name(DATA, prefix), CHANGE_LOG)} "
            f"(parameters MAP<STRING, STRING>, changed_at TIMESTAMP) "
            f"COMMENT 'DATA-CHANGE-LOG-PERIODS: which evaluation sets changed, by parameter value; an empty map is "
            f"every open evaluation set'")


def change_log_all_statement(catalog: str, prefix: str = "") -> str:
    """One change-log row saying every open evaluation set changed now: what a whole-population reload logs."""
    return f"INSERT INTO {quote(catalog, schema_name(DATA, prefix), CHANGE_LOG)} VALUES (map(), current_timestamp())"


def tag_statements(catalog: str, *, name: str, default: bool, prefix: str = "",
                   old_catalog_tags: bool = False) -> list[str]:
    """CLIENT-ENVIRONMENT, DEPLOY-DEFAULT-ENVIRONMENT — the tags that make the four schemas the environment ``name``:
    on each its name and role, and the default tag with ``default``. With ``old_catalog_tags``, then the removal of
    the catalog tags an earlier release set, after the schemas carry the name."""
    statements = []
    for role in SCHEMA_NAMES:
        tags = {NAME_TAG: name, ROLE_TAG: role, **({DEFAULT_TAG: "true"} if default else {})}
        pairs = ", ".join(f"{_literal(k)} = {_literal(v)}" for k, v in tags.items())
        statements.append(f"ALTER SCHEMA {quote(catalog, schema_name(role, prefix))} SET TAGS ({pairs})")
    if old_catalog_tags:
        statements.append(f"ALTER CATALOG {quote(catalog)} UNSET TAGS "
                          f"({', '.join(_literal(t) for t in OLD_CATALOG_TAGS)})")
    return statements


def catalog_grant(catalog: str, principal: str) -> str:
    """DEPLOY-DEFAULT-ENVIRONMENT — ``USE CATALOG`` on the environment's catalog, which a schema grant needs."""
    return f"GRANT USE CATALOG ON CATALOG {quote(catalog)} TO {quote(principal)}"


def maintenance_grant(catalog: str, principal: str, prefix: str = "") -> str:
    """RUN-CLIENT-MAINTENANCE — ``MANAGE`` on the draft schema, so the maintenance Job expires its tables."""
    return f"GRANT USE SCHEMA, MANAGE ON SCHEMA {quote(catalog, schema_name(DRAFT, prefix))} TO {quote(principal)}"


def grant_statements(catalog: str, *, users: str, maintenance: str | None, prefix: str = "") -> list[str]:
    """DEPLOY-DEFAULT-ENVIRONMENT, RUN-CLIENT-DRAFT-RESULTS — the grants of an environment outside the bundle; the
    default environment's schema grants are ``databricks.yml``'s, the same set.

    ``users`` (the App users' group) read the data, knowledge and official schemas and create their own tables in the
    draft schema, with no ``SELECT`` or ``MODIFY`` on it, so each reads only the tables they own. ``maintenance``, the
    maintenance Job's principal, gets ``MANAGE`` on the draft schema to expire its tables (`RUN-CLIENT-MAINTENANCE`).
    No App principal is granted anything: the Apps read as the signed-in user (`KNOWLEDGE-LAKE-DIRECT`)."""
    statements = [catalog_grant(catalog, users),
                  *(f"GRANT USE SCHEMA, SELECT ON SCHEMA {quote(catalog, schema_name(role, prefix))} TO {quote(users)}"
                    for role in (DATA, KNOWLEDGE, OFFICIAL)),
                  f"GRANT USE SCHEMA, CREATE TABLE ON SCHEMA {quote(catalog, schema_name(DRAFT, prefix))} "
                  f"TO {quote(users)}"]
    if maintenance:
        statements += [catalog_grant(catalog, maintenance), maintenance_grant(catalog, maintenance, prefix)]
    return statements


def catalog_tags(run, catalog: str) -> dict[str, str]:
    """The environment tags ``catalog`` itself carries, as ``run`` sees them."""
    return {str(r["tag_name"]): str(r["tag_value"] or "") for r in run(_CATALOG_TAGS, {"catalog": catalog})
            if r["tag_name"] in OLD_CATALOG_TAGS}


def other_defaults(run, names: set[str]) -> list[str]:
    """CLIENT-ENVIRONMENT-RESOLVER — the default environments ``run`` can see, other than those in ``names``."""
    return [e.name for e in EnvironmentResolver(run).environments() if e.default and e.name not in names]


def fill(sql: Callable[[str], object], run, *, catalog: str, name: str, default: bool,
         load: Callable[[], Mapping[str, int]], prefix: str = "", earlier_name: str = "") -> dict[str, int]:
    """DEPLOY-DEFAULT-ENVIRONMENT — fill the environment ``name`` in ``catalog``, whose schemas exist: ``load`` (which
    writes the data and knowledge tables) and the tags. ``sql`` runs a statement and ``run`` is a SQL runner
    (``spark_runner``) for the tag queries. With ``default``, the schemas are tagged the default only when no other
    environment the deployer can see is. ``earlier_name`` is the name an earlier release tagged the same schemas
    with, so it is no other default: the tags replace it. A catalog tagged by an earlier release has those tags
    removed. A catalog whose own name tag names another environment fails: its schemas would belong to two. Returns
    ``load``'s counts."""
    held = catalog_tags(run, catalog)
    old = OLD_VERSION_TAG in held
    if held.get(NAME_TAG) and not old and held[NAME_TAG] != name:
        raise RuntimeError(f"catalog {catalog} is tagged {NAME_TAG} = {held[NAME_TAG]!r}, so every schema in it "
                           f"belongs to that environment; {name!r} cannot be built there (CLIENT-ENVIRONMENT)")
    counts = dict(load())
    # The environment the old catalog tags made is this deploy's own, so it is no other default.
    own = {name, earlier_name} - {""} | ({held.get(NAME_TAG, "")} if old else set())
    others = other_defaults(run, own) if default else []
    if others:
        log.warning("%s is not tagged the default environment: %s already is (CLIENT-ENVIRONMENT-RESOLVER)",
                    name, ", ".join(others))
    is_default = default and not others
    for statement in tag_statements(catalog, name=name, default=is_default, prefix=prefix, old_catalog_tags=old):
        sql(statement)
    log.info("built environment %s in %s (schemas %s*)%s", name, catalog, prefix, " (default)" if is_default else "")
    return counts


def build(sql: Callable[[str], object], run, *, catalog: str, name: str, default: bool,
          load: Callable[[], Mapping[str, int]], users: str, prefix: str,
          maintenance: str | None = None) -> dict[str, int]:
    """DATA-ENVIRONMENT-LAYOUT — build the environment ``name`` as schemas prefixed ``prefix`` in ``catalog``, schemas
    the bundle does not hold: the schemas, :func:`fill`, and the grants. Returns ``load``'s counts."""
    for statement in schema_statements(catalog, prefix):
        sql(statement)
    counts = fill(sql, run, catalog=catalog, name=name, default=default, load=load, prefix=prefix)
    for statement in grant_statements(catalog, users=users, maintenance=maintenance, prefix=prefix):
        sql(statement)
    return counts
