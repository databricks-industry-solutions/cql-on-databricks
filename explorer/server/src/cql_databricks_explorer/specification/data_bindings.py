"""DOC-ENVIRONMENT-PICKER, KNOWLEDGE-LAKE-DIRECT, SEC-OBO — the environments' content an App process holds, per user.

Knowledge is read as the signed-in user, never as the App's service principal, so a user sees only the libraries and
measures Unity Catalog shows them. One :class:`~cql_databricks.data_bindings.ContentResolver` per user and
environment holds that user's corpus in memory once loaded. The environments are the user's, from the process's
cache (`CLIENT-ENVIRONMENT-CACHE`). The SQL warehouse is the App's configured warehouse; a read with none configured
fails loud, naming it.
"""
from __future__ import annotations

import threading
from collections.abc import Callable

from cql_databricks.resolvers.environment import Environment, EnvironmentResolver, quoted
from cql_databricks.compiler.libraries import LibraryFiles
from cql_databricks.data_bindings import ContentResolver, SqlRunner

from cql_databricks_common import config


def app_sql_runner() -> SqlRunner:
    """The App's held session on its warehouse, as its service principal, for the run log only (`APP-RUN-LOG`).
    Opened on first use, not at startup.

    RUN-CLIENT-SESSION-REUSE — one session for the process, closed at shutdown (``cql_databricks_common.warehouse``).
    """
    from cql_databricks_common.warehouse import service_principal_session
    return service_principal_session(config.warehouse_id() or "")


def user_sql_runner() -> SqlRunner:
    """SEC-OBO — the signed-in user's held session on the App's warehouse (`RUN-CLIENT-SESSION-REUSE`)."""
    from cql_databricks_common.warehouse import user_session
    warehouse = config.warehouse_id()
    if not warehouse:
        raise RuntimeError("WAREHOUSE_ID is not set: knowledge is read on a SQL warehouse")
    return user_session(warehouse)


def _signed_in_user() -> str:
    """The forwarded email, the key the user's environments and content are held under; locally (one person,
    `SEC-LOCAL-IDENTITY`) nothing is forwarded, so one entry."""
    from cql_databricks_common.workspace import forwarded_identity
    identity = forwarded_identity()
    return identity[1] if identity else ""


def _user_environments(run) -> EnvironmentResolver:
    from cql_databricks_common.environments import user_environments
    return user_environments(run)


class EnvironmentContents:
    """KNOWLEDGE-LAKE-DIRECT — each user's environments' content, held for the process; nothing is read until first
    asked.

    A user's content for an environment is held under the user and the environment's name, and found again when the
    environment's knowledge tables move, on :meth:`reload`, or on a restart. ``get(None)`` is the default
    environment's (`CLIENT-ENVIRONMENT`). Every call runs on the request's thread, which carries the user."""

    def __init__(self, runner: Callable[[], SqlRunner], *, caller: Callable[[], str] = _signed_in_user,
                 environments: Callable[[SqlRunner], EnvironmentResolver] = _user_environments,
                 reload_environments: Callable[[str], None] | None = None) -> None:
        self._runner = runner
        self._caller = caller
        self._environments = environments
        self._reload_environments = reload_environments
        self._lock = threading.Lock()
        self._held: dict[tuple[str, str], tuple[tuple, ContentResolver]] = {}
        self._generation = 0

    @property
    def generation(self) -> tuple:
        """The signed-in user's stamp: changes on every reload and with each of their held corpora; a cache key that
        never forces a load."""
        caller = self._caller()
        with self._lock:
            mine = sorted((name, held.generation) for (who, name), (_, held) in self._held.items() if who == caller)
            return (self._generation, *mine)

    def environment(self, name: str | None) -> Environment:
        """The environment ``name`` as the signed-in user sees it; None is the default."""
        return self._environments(self._runner()).resolve(name)

    def knowledge_schema(self, name: str | None) -> tuple[str, str, str | None]:
        """DOC-OPEN-SAVE — ``(catalog, schema, comment)`` of the environment ``name``'s knowledge schema, the one its
        ``library`` table sits in. The comment is the schema's Unity Catalog comment, which describes the
        environment's knowledge to a reader, or None when it has none."""
        catalog, schema, _ = self.environment(name).knowledge_table("library")
        rows = self._runner()(f"SELECT comment FROM {quoted(catalog, 'information_schema', 'schemata')} "
                              "WHERE schema_name = :schema", {"schema": schema})
        if not rows:
            raise LookupError(f"{catalog}.{schema} is not in {catalog}.information_schema.schemata")
        comment = (rows[0]["comment"] or "").strip()
        return catalog, schema, comment or None

    def get(self, name: str | None) -> ContentResolver:
        """The signed-in user's held content of the environment ``name``; None is the default's."""
        caller = self._caller()
        resolver = self._environments(self._runner())
        environment = resolver.resolve(name)
        key, where = (caller, environment.name), environment.knowledge
        with self._lock:
            held = self._held.get(key)
            if held is None or held[0] != where:
                held = (where, resolver.content(environment, self._runner))
                self._held[key] = held
            return held[1]

    def reload(self) -> None:
        """Forget the signed-in user's environments and corpora; the next read finds and loads them again."""
        caller = self._caller()
        with self._lock:
            self._held = {key: held for key, held in self._held.items() if key[0] != caller}
            self._generation += 1
        if self._reload_environments is not None:
            self._reload_environments(caller)


def app_contents() -> EnvironmentContents:
    """The one :class:`EnvironmentContents` of an App process, read as each signed-in user."""
    from cql_databricks_common.environments import process_environments
    return EnvironmentContents(user_sql_runner, reload_environments=lambda caller: process_environments().drop(caller))


def user_workspace_files() -> LibraryFiles:
    """RUN-ADDRESS-LOCATION — folder locations, read through the Workspace API as the signed-in user (`SEC-OBO`)."""
    from cql_databricks.compiler.workspace_files import WorkspaceLibraryFiles
    from cql_databricks_common.workspace import user_client
    return WorkspaceLibraryFiles(user_client)


def files_for(location: str | None) -> LibraryFiles | None:
    """RUN-ADDRESS-LOCATION — the signed-in user's file source when ``location`` is a folder, else None."""
    return user_workspace_files() if location and location.startswith("folder:") else None
