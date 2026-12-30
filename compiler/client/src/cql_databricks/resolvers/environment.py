"""CLIENT-ENVIRONMENT, CLIENT-ENVIRONMENT-RESOLVER: environments, and the resolver that finds them.

An environment is found by three tags (`CLIENT-ENVIRONMENT`):

| Tag | On | Holds |
|---|---|---|
| ``cql_databricks_environment`` | a catalog or a schema | the environment's name; everything under it inherits it |
| ``cql_databricks_role`` | a schema or a table | ``data``, ``knowledge``, ``draft`` or ``official``; the nearest tag wins |
| ``cql_databricks_environment_default`` | a catalog or a schema in the environment | ``true`` on the default |

A different name lower down is a conflict, so an object belongs to at most one environment. ``draft`` and
``official`` go on schemas only, and a table inside such a schema cannot change its role. An object with no role is
not a member. One environment's members may sit in different catalogs. A data table's FHIR type is its name in lower
case (``condition``), and ``change_log`` is its change log (`DATA-ENVIRONMENT-LAYOUT`). The knowledge tables are
``library``, ``measure`` and ``valueset``.

:class:`EnvironmentResolver` finds environments with one statement over ``catalog_tags``, ``schema_tags``,
``table_tags`` and the tables of each schema tagged ``data`` or ``knowledge``, as the caller, so only what the caller
can see is found. The once-per-process governance check runs beside that statement (`CLIENT-DISCOVERY-PARALLEL`).
An environment that breaks a rule is still listed, with its problems, and fails when a run resolves it. A run binds
each role's own relations by name (`BIND-PUBLISHED-VIEW`). No table shape is checked here: binding checks them
(`DATA-MODEL-SUBSET`), and a missing relation fails in the warehouse, naming it.

:class:`EnvironmentCache` keeps what each caller found for a process that serves many calls, an App, so a tool call or
request does not find them again (`CLIENT-ENVIRONMENT-CACHE`).

Part of the client core: SQL goes through the caller's SQL runner; nothing here imports Spark or a platform SDK.
"""
from __future__ import annotations

import contextvars
import re
import threading
import time
import warnings
from collections.abc import Callable, Iterable, Mapping
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field

from .in_flight import InFlight
from .data import SchemaDataResolver, TableDataResolver
from .interfaces import CallSite, Overlay, Relation, Resolvers, TableRelation
from .knowledge import TableKnowledgeResolver
from .terminology import TableTerminologyResolver

#: CLIENT-ENVIRONMENT: the tags that make objects an environment's members.
NAME_TAG = "cql_databricks_environment"
ROLE_TAG = "cql_databricks_role"
DEFAULT_TAG = "cql_databricks_environment_default"
TAGS = (NAME_TAG, ROLE_TAG, DEFAULT_TAG)
#: CLIENT-ENVIRONMENT, DEPLOY-ENVIRONMENT-TAG-POLICIES: the keys a shared deploy governs. The name is free-form, so it
#: is a plain tag: a governed tag takes only its listed values, and a name tag alone makes nothing a member.
GOVERNED_TAGS = (ROLE_TAG, DEFAULT_TAG)

#: CLIENT-ENVIRONMENT: the roles. ``draft`` and ``official`` are schema roles.
DATA, KNOWLEDGE, DRAFT, OFFICIAL = "data", "knowledge", "draft", "official"
ROLES = (DATA, KNOWLEDGE, DRAFT, OFFICIAL)
SCHEMA_ROLES = (DRAFT, OFFICIAL)

#: DATA-ENVIRONMENT-LAYOUT: the knowledge tables, by name, and the change log's name among the data tables.
KNOWLEDGE_TABLES = ("library", "measure", "valueset")
CHANGE_LOG = "change_log"

_KEYS = ", ".join(f"'{tag}'" for tag in TAGS)

#: CLIENT-ENVIRONMENT: every environment tag the caller can see, and the tables of each schema whose role is data or
#: knowledge, which inherit it. One statement, so discovery is one round trip.
_DISCOVERY = f"""
WITH tags AS (
  SELECT 'catalog' AS level, catalog_name, CAST(NULL AS STRING) AS schema_name, CAST(NULL AS STRING) AS table_name,
         tag_name, tag_value
    FROM system.information_schema.catalog_tags WHERE tag_name IN ({_KEYS})
  UNION ALL
  SELECT 'schema', catalog_name, schema_name, NULL, tag_name, tag_value
    FROM system.information_schema.schema_tags WHERE tag_name IN ({_KEYS})
  UNION ALL
  SELECT 'table', catalog_name, schema_name, table_name, tag_name, tag_value
    FROM system.information_schema.table_tags WHERE tag_name IN ({_KEYS})
), members AS (
  SELECT DISTINCT catalog_name, schema_name FROM tags
   WHERE level = 'schema' AND tag_name = '{ROLE_TAG}' AND tag_value IN ('{DATA}', '{KNOWLEDGE}')
)
SELECT level, catalog_name, schema_name, table_name, tag_name, tag_value FROM tags
UNION ALL
SELECT 'listed', t.table_catalog, t.table_schema, t.table_name, NULL, NULL
  FROM system.information_schema.tables t
  JOIN members m ON t.table_catalog = m.catalog_name AND t.table_schema = m.schema_name
"""

_PLAIN = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")

#: DEPLOY-ENVIRONMENT-TAG-POLICIES: the environment tags that are governed, of those a deploy governs, in the caller's
#: account.
_GOVERNED = f"""
SELECT tag_key
  FROM system.tags.governed_tags
 WHERE deleted_at IS NULL AND tag_key IN ({", ".join(f"'{tag}'" for tag in GOVERNED_TAGS)})
"""
_governance_lock = threading.Lock()
_governance_checked = False
_ungoverned: tuple[str, ...] = ()


class UngovernedEnvironmentWarning(UserWarning):
    """CLIENT-ENVIRONMENT: the role or default tag is not governed, so anyone who can tag an object they own can make it
    a member of an environment or the default; or whether they are could not be read."""


class EnvironmentLookupError(LookupError):
    """No environment can be chosen: none is the default, two are, a name is not found, one breaks a rule, or the
    caller requires governed tags and they are not. It names what it found, never guesses."""


def check_governance(run, *, require: bool = False) -> None:
    """CLIENT-ENVIRONMENT, DEPLOY-ENVIRONMENT-TAG-POLICIES: read once per process, as the caller, whether the role and
    default tags (``GOVERNED_TAGS``) are governed in ``system.tags.governed_tags``. The first check warns, naming each tag that is not, or saying
    it could not read them. With ``require`` (a shared deploy's Apps, `DEPLOY-SANDBOX`), every check refuses while a
    tag is not governed, naming it. A read refused is a warning in both."""
    if _claim_governance_check():
        _warn(_governance_note(run))
    _refuse_ungoverned(require)


def _claim_governance_check() -> bool:
    """True for the first caller in the process, which then runs the check; False for every later one."""
    global _governance_checked
    with _governance_lock:
        if _governance_checked:
            return False
        _governance_checked = True
        return True


def _governance_note(run) -> str | None:
    """The governance warning's text, or None when the role and default tags are governed. Reads and records, never warns, so it
    may run on another thread and the warning still reaches the caller's (`CLIENT-DISCOVERY-PARALLEL`)."""
    global _ungoverned
    try:
        governed = {row["tag_key"] for row in run(_GOVERNED)}
    except Exception as error:  # noqa: BLE001 — a read refused here is reported, never a failed run
        return (f"could not check that the environment tags are governed ({type(error).__name__}: "
                f"{str(error).splitlines()[0] if str(error) else ''}); if they are not, anyone who can tag an "
                f"object they own can make it a member of an environment (DEPLOY-ENVIRONMENT-TAG-POLICIES)")
    missing = tuple(tag for tag in GOVERNED_TAGS if tag not in governed)
    _ungoverned = missing
    if missing:
        return (f"the environment tags {', '.join(missing)} are not governed tags: anyone who can tag an object "
                f"they own can make it a member of an environment or the default one; make them governed "
                f"(DEPLOY-ENVIRONMENT-TAG-POLICIES)")
    return None


def _refuse_ungoverned(require: bool) -> None:
    if require and _ungoverned:
        raise EnvironmentLookupError(
            f"this deploy is shared, and the environment tags {', '.join(_ungoverned)} are not governed tags, so "
            f"anyone could make an object a member of an environment; a workspace admin makes them governed by "
            f"deploying again (DEPLOY-ENVIRONMENT-TAG-POLICIES, DEPLOY-SANDBOX)")


def _warn(note: str | None) -> None:
    if note:
        warnings.warn(note, UngovernedEnvironmentWarning, stacklevel=4)


def quoted(*parts: str) -> str:
    """``a.b.c``, each part quoted only when it needs to be, for a relation name the compiler embeds. A name of plain
    parts is unchanged, so a result's identity does not move with how it is written."""
    return ".".join(p if _PLAIN.match(p) else "`" + p.replace("`", "``") + "`" for p in parts)


Address = tuple[str, str, str]


@dataclass(frozen=True, kw_only=True)
class Environment:
    """CLIENT-ENVIRONMENT: one environment, as its tags describe it.

    ``data`` and ``knowledge`` map a table name to its ``(catalog, schema, table)``. ``data_schema`` is set when every
    data table is a member of one schema tagged ``data`` whose tables all keep that role, so the data binds by rule
    (`BIND-PUBLISHED-VIEW`). ``draft`` and ``official`` are ``(catalog, schema)``. ``problems`` lists every rule it
    breaks; :class:`EnvironmentResolver` refuses to resolve it while there are any."""
    name: str
    default: bool = False
    data: tuple[tuple[str, Address], ...] = ()
    data_schema: tuple[str, str] | None = None
    change_log: Address | None = None
    knowledge: tuple[tuple[str, Address], ...] = ()
    draft: tuple[str, str] | None = None
    official: tuple[str, str] | None = None
    problems: tuple[str, ...] = ()

    def knowledge_table(self, name: str) -> Address:
        """``(catalog, schema, table)`` of the knowledge table ``name``: ``library``, ``measure`` or ``valueset``."""
        return dict(self.knowledge)[name]

    def catalogs(self) -> tuple[str, ...]:
        """Every catalog a member sits in."""
        found = {a[0] for _, a in self.data} | {a[0] for _, a in self.knowledge}
        found |= {a[0] for a in (self.draft, self.official, self.change_log) if a}
        return tuple(sorted(found))


@dataclass
class _Building:
    default: bool = False
    data: dict[str, list[Address]] = field(default_factory=dict)
    knowledge: dict[str, list[Address]] = field(default_factory=dict)
    draft: list[tuple[str, str]] = field(default_factory=list)
    official: list[tuple[str, str]] = field(default_factory=list)
    problems: list[str] = field(default_factory=list)


def _dotted(address: Iterable[str]) -> str:
    return ".".join(address)


def _true(value: str | None) -> bool:
    return str(value or "").strip().lower() == "true"


def read_environments(rows: Iterable[Mapping[str, object]]) -> list[Environment]:
    """CLIENT-ENVIRONMENT: the environments the discovery statement's ``rows`` describe, by name, each with every
    rule it breaks (`CLIENT-ENVIRONMENT-RESOLVER`)."""
    catalogs: dict[str, dict[str, str]] = {}
    schemas: dict[tuple[str, str], dict[str, str]] = {}
    tables: dict[Address, dict[str, str]] = {}
    listed: set[Address] = set()
    for row in rows:
        level, catalog = row["level"], str(row["catalog_name"])
        if level == "listed":
            listed.add((catalog, str(row["schema_name"]), str(row["table_name"])))
            continue
        tag, value = str(row["tag_name"]), str(row["tag_value"] or "")
        if level == "catalog":
            catalogs.setdefault(catalog, {})[tag] = value
        elif level == "schema":
            schemas.setdefault((catalog, str(row["schema_name"])), {})[tag] = value
        else:
            tables.setdefault((catalog, str(row["schema_name"]), str(row["table_name"])), {})[tag] = value

    built: dict[str, _Building] = {}

    def env(name: str) -> _Building:
        return built.setdefault(name, _Building())

    def schema_env(catalog: str, schema: str) -> str | None:
        return schemas.get((catalog, schema), {}).get(NAME_TAG) or catalogs.get(catalog, {}).get(NAME_TAG) or None

    # The names, and a different name lower down.
    for catalog, tags in sorted(catalogs.items()):
        if tags.get(NAME_TAG):
            env(tags[NAME_TAG]).default |= _true(tags.get(DEFAULT_TAG))
    for (catalog, schema), tags in sorted(schemas.items()):
        own, above = tags.get(NAME_TAG), catalogs.get(catalog, {}).get(NAME_TAG)
        if own and above and own != above:
            note = (f"schema {catalog}.{schema} is tagged {NAME_TAG} = {own!r} inside catalog {catalog}, tagged "
                    f"{above!r}: an object belongs to at most one environment")
            env(own).problems.append(note)
            env(above).problems.append(note)
        name = schema_env(catalog, schema)
        if name:
            env(name).default |= _true(tags.get(DEFAULT_TAG))

    # Schema roles. A draft or official schema is a member as a schema.
    schema_roles: dict[tuple[str, str], str] = {}
    for (catalog, schema), tags in sorted(schemas.items()):
        role, name = tags.get(ROLE_TAG), schema_env(catalog, schema)
        if role is None or name is None:
            continue
        if role not in ROLES:
            env(name).problems.append(f"schema {catalog}.{schema} has {ROLE_TAG} = {role!r}; a role is one of "
                                      f"{', '.join(ROLES)}")
            continue
        schema_roles[(catalog, schema)] = role
        if role == DRAFT:
            env(name).draft.append((catalog, schema))
        elif role == OFFICIAL:
            env(name).official.append((catalog, schema))

    # Table roles, the nearest tag winning.
    mixed: set[tuple[str, str]] = set()
    for address in sorted(listed | set(tables)):
        catalog, schema, table = address
        name, tags = schema_env(catalog, schema), tables.get(address, {})
        if NAME_TAG in tags:
            for holder in sorted({n for n in (tags[NAME_TAG], name) if n}):
                env(holder).problems.append(f"table {_dotted(address)} is tagged {NAME_TAG}: the name goes on a "
                                            f"catalog or a schema")
        if name is None:
            continue
        if DEFAULT_TAG in tags:
            env(name).problems.append(f"table {_dotted(address)} is tagged {DEFAULT_TAG}: the default goes on a "
                                      f"catalog or a schema")
        own, inherited = tags.get(ROLE_TAG), schema_roles.get((catalog, schema))
        if own is not None:
            if own in SCHEMA_ROLES:
                env(name).problems.append(f"table {_dotted(address)} has {ROLE_TAG} = {own!r}: {DRAFT} and "
                                          f"{OFFICIAL} go on a schema only")
                continue
            if inherited in SCHEMA_ROLES:
                env(name).problems.append(f"table {_dotted(address)} has {ROLE_TAG} = {own!r} inside the "
                                          f"{inherited} schema {catalog}.{schema}: a table there cannot change its "
                                          f"role")
                continue
            if own not in ROLES:
                env(name).problems.append(f"table {_dotted(address)} has {ROLE_TAG} = {own!r}; a role is one of "
                                          f"{', '.join(ROLES)}")
                continue
            if inherited is not None and own != inherited:
                mixed.add((catalog, schema))
        role = own if own is not None else inherited
        if role == DATA:
            env(name).data.setdefault(table, []).append(address)
        elif role == KNOWLEDGE and table in KNOWLEDGE_TABLES:
            env(name).knowledge.setdefault(table, []).append(address)

    return sorted((_environment(name, b, schema_roles, mixed) for name, b in built.items()), key=lambda e: e.name)


def _environment(name: str, b: _Building, schema_roles: Mapping[tuple[str, str], str],
                 mixed: set[tuple[str, str]]) -> Environment:
    """CLIENT-ENVIRONMENT: one environment from what was found for it, every rule it breaks in ``problems``."""
    problems = list(b.problems)
    data: dict[str, Address] = {}
    for table, found in sorted(b.data.items()):
        if len(found) > 1:
            problems.append(f"the data table {table} is found {len(found)} times: "
                            f"{', '.join(_dotted(a) for a in found)}")
        data[table] = found[0]
    knowledge: dict[str, Address] = {}
    for table in KNOWLEDGE_TABLES:
        found = b.knowledge.get(table, [])
        if len(found) > 1:
            problems.append(f"the knowledge table {table} is found {len(found)} times: "
                            f"{', '.join(_dotted(a) for a in found)}")
        if found:
            knowledge[table] = found[0]
        else:
            problems.append(f"no knowledge table {table}: tag its schema or the table {ROLE_TAG} = {KNOWLEDGE}")
    change_log = data.pop(CHANGE_LOG, None)
    if not data:
        problems.append(f"no data table: tag a schema or a table {ROLE_TAG} = {DATA}")
    for role, found in ((DRAFT, b.draft), (OFFICIAL, b.official)):
        if len(found) > 1:
            problems.append(f"{len(found)} schemas have {ROLE_TAG} = {role}: "
                            f"{', '.join(_dotted(a) for a in found)}; an environment has one")
        elif not found:
            problems.append(f"no schema has {ROLE_TAG} = {role}")
    schemas = {a[:2] for a in data.values()} | ({change_log[:2]} if change_log else set())
    rule = next(iter(schemas)) if len(schemas) == 1 else None
    if rule is not None and (schema_roles.get(rule) != DATA or rule in mixed):
        rule = None
    return Environment(name=name, default=b.default, data=tuple(sorted(data.items())), data_schema=rule,
                       change_log=change_log, knowledge=tuple(sorted(knowledge.items())),
                       draft=b.draft[0] if b.draft else None, official=b.official[0] if b.official else None,
                       problems=tuple(problems))


@dataclass(frozen=True)
class Discovery:
    """What one discovery found: the environments, and the governance warning to give the caller, if any."""
    environments: tuple[Environment, ...]
    note: str | None = None
    require: bool = False

    def emit(self) -> list[Environment]:
        """The environments, after warning on the calling thread, or refusing them when governed tags are required
        and they are not (`CLIENT-ENVIRONMENT`)."""
        _warn(self.note)
        _refuse_ungoverned(self.require)
        return list(self.environments)


def discover_environments(run, *, require: bool = False) -> Discovery:
    """CLIENT-DISCOVERY-PARALLEL: the environments ``run`` can see, with the process's one governance check run beside
    the discovery statement, on its own thread, instead of after it. Warns nothing, so it may itself run off the
    caller's thread; :meth:`Discovery.emit` warns. ``run`` is called from two threads at once on the first discovery,
    the second in a copy of the caller's context, so a runner that reads the request's identity sees the caller's."""
    if not _claim_governance_check():
        return Discovery(tuple(read_environments(run(_DISCOVERY))), require=require)
    with ThreadPoolExecutor(max_workers=1, thread_name_prefix="cql-governance") as pool:
        note = pool.submit(contextvars.copy_context().run, _governance_note, run)
        found = read_environments(run(_DISCOVERY))
        return Discovery(tuple(found), note.result(), require=require)


def find_environments(run, *, require: bool = False) -> list[Environment]:
    """CLIENT-ENVIRONMENT-RESOLVER: :func:`discover_environments`, warning on this thread."""
    return discover_environments(run, require=require).emit()


class EnvironmentDataResolver(TableDataResolver):
    """CLIENT-DATA-RESOLVER, BIND-PUBLISHED-VIEW: an environment's data tables when they do not all keep one schema's
    role, bound per site by table name (`BIND-CALL-SITE`): the CQL is described, then compiled with the map. A type
    with no table fails before the compiler is asked, naming the environment."""

    def __init__(self, environment: str, tables: Mapping[str, str]) -> None:
        super().__init__(tables)
        self.environment = environment

    def retrieve(self, site: CallSite) -> Relation:
        table = self._tables.get(site.request.fhir_type.lower())
        if table is None:
            raise LookupError(f"environment {self.environment!r} has no data table {site.request.fhir_type.lower()} "
                              f"(DATA-ENVIRONMENT-LAYOUT)")
        return TableRelation(name=table)


class EnvironmentResolver:
    """CLIENT-ENVIRONMENT-RESOLVER: the environments ``run`` (the caller's SQL runner) can see, and the resolvers of
    each. The environments are read once, on first use.

    ``found`` replaces where the list comes from: an :class:`EnvironmentCache`, or a discovery already started
    (`CLIENT-DISCOVERY-PARALLEL`). ``refresh``, when given, finds the list again; a name not in the list, or a default
    that is missing or doubled, asks it once before failing, since a held list can be older than the tags
    (`CLIENT-ENVIRONMENT-CACHE`). ``require`` refuses environments while their tags are not governed
    (`DEPLOY-SANDBOX`)."""

    def __init__(self, run, *, found: Callable[[], list[Environment]] | None = None,
                 refresh: Callable[[], list[Environment]] | None = None, require: bool = False) -> None:
        self._run = run
        self._find = found if found is not None else (lambda: find_environments(run, require=require))
        self._refresh = refresh
        self._found: list[Environment] | None = None

    def environments(self) -> list[Environment]:
        """Every environment the caller can see, by name, each with its problems."""
        if self._found is None:
            self._found = list(self._find())
        return self._found

    def _refreshed(self) -> bool:
        """Find the list again, once per resolver, when it has a ``refresh``. True when it did."""
        if self._refresh is None:
            return False
        refresh, self._refresh = self._refresh, None
        self._found = list(refresh())
        return True

    def default(self) -> Environment:
        """The default environment. Two visible defaults fail, naming both; none fails, naming the tag."""
        defaults = [e for e in self.environments() if e.default]
        if len(defaults) != 1 and self._refreshed():
            defaults = [e for e in self.environments() if e.default]
        if len(defaults) > 1:
            raise EnvironmentLookupError(f"{len(defaults)} environments are tagged {DEFAULT_TAG} = true: "
                                         f"{', '.join(e.name for e in defaults)}; untag all but one "
                                         f"(CLIENT-ENVIRONMENT-RESOLVER)")
        if not defaults:
            visible = ", ".join(e.name for e in self.environments()) or "none"
            raise EnvironmentLookupError(f"no environment you can see is tagged {DEFAULT_TAG} = true; environments "
                                         f"you can see: {visible} (CLIENT-ENVIRONMENT-RESOLVER)")
        return _usable(defaults[0])

    def get(self, name: str) -> Environment:
        """The environment named ``name``. One not found fails, naming those that are."""
        env = self._named(name)
        if env is None and self._refreshed():
            env = self._named(name)
        if env is not None:
            return _usable(env)
        visible = ", ".join(e.name for e in self.environments()) or "none"
        raise EnvironmentLookupError(f"no environment named {name!r} is visible to you; environments you can see: "
                                     f"{visible} (CLIENT-ENVIRONMENT-RESOLVER)")

    def _named(self, name: str) -> Environment | None:
        return next((env for env in self.environments() if env.name == name), None)

    def resolve(self, name: str | None = None) -> Environment:
        """The environment named ``name``, or the default when None."""
        return self.default() if name is None else self.get(name)

    # ------------------------------------------------------------------ the resolvers of one environment

    def data(self, env: Environment) -> SchemaDataResolver | EnvironmentDataResolver:
        """BIND-PUBLISHED-VIEW: the environment's data: by rule over ``data_schema`` when it has one, in one compiler
        call; else per site over its tables, in two."""
        if env.data_schema is not None:
            return SchemaDataResolver(quoted(*env.data_schema))
        return EnvironmentDataResolver(env.name, {table: quoted(*a) for table, a in env.data})

    def terminology(self, env: Environment) -> TableTerminologyResolver:
        """BIND-PUBLISHED-VIEW: the environment's ``valueset`` table, by rule."""
        return TableTerminologyResolver(quoted(*env.knowledge_table("valueset")), self._run)

    def knowledge_source(self, env: Environment):
        """KNOWLEDGE-LAKE-DIRECT: the environment's ``library`` and ``measure`` tables, as the corpus reads them. Its
        identity is the ``library`` table's schema."""
        from cql_databricks.data_bindings.tags import KNOWLEDGE_TAG, TaggedSchema

        library, measure = env.knowledge_table("library"), env.knowledge_table("measure")
        return TaggedSchema(tag=KNOWLEDGE_TAG, name=env.name, catalog=library[0], schema=library[1],
                            tables=(("library", library), ("measure", measure)))

    def content(self, env: Environment, runner: Callable | None = None):
        """The environment's knowledge as a :class:`~cql_databricks.data_bindings.ContentResolver`."""
        from cql_databricks.data_bindings import ContentResolver

        return ContentResolver(runner or (lambda: self._run), self.knowledge_source(env))

    def knowledge(self, env: Environment, content=None) -> TableKnowledgeResolver:
        """BIND-PUBLISHED-VIEW: the environment's knowledge, which runs read and the client never writes
        (`DEC-NO-CONTENT-PUBLISHING`)."""
        held = content if content is not None else self.content(env)
        return TableKnowledgeResolver(lambda: held)

    def resolvers(self, env: Environment, results=None) -> Resolvers:
        """CLIENT-RESOLVERS: a run's resolvers in ``env``: its data and terminology, and ``results``, one of
        :meth:`results`, :meth:`draft_store` or :meth:`official_store`, when the run keeps or reuses results."""
        return Resolvers(data=self.data(env), terminology=self.terminology(env), results=results,
                         environment=env.name)

    def results(self, env: Environment) -> Overlay:
        """CLIENT-RESULT-RESOLVER: the caller's own results in ``env``'s draft schema over the official ones in its
        official schema (`RUN-CLIENT-RESULT-OWNERSHIP`). Writes nothing."""
        from cql_databricks.result.store import SchemaResultResolver

        return Overlay(SchemaResultResolver(env.draft, self._run), self._official(env))

    def reader(self, env: Environment, destination) -> object:
        """RUN-CLIENT-REQUEST-REOPEN: the read-only result resolver a selection written to ``destination`` reopens
        through: :meth:`results` for ``env``'s draft schema, and ``env``'s official results alone for a publisher's.
        Any other schema fails, naming it."""
        destination = tuple(destination)
        if destination == env.draft:
            return self.results(env)
        if destination == env.official:
            return self._official(env)
        raise ValueError(f"{'.'.join(destination)} is not a result schema of environment {env.name!r} "
                         f"({_dotted(env.draft or ())} or {_dotted(env.official or ())})")

    def draft_store(self, env: Environment, *, capacity: int | None = None) -> Overlay:
        """RUN-CLIENT-DRAFT-RESULTS: the caller's own results in ``env``'s draft schema, where it writes, over the
        official ones: the Explorer's runs."""
        from cql_databricks.result.store import SchemaResultStore

        return Overlay(SchemaResultStore(env.draft, self._run, capacity=capacity), self._official(env))

    def official_store(self, env: Environment) -> Overlay:
        """RUN-CLIENT-DRAFT-RESULTS: the caller's own results in ``env``'s official schema, where it writes, over any
        writer's there, for its publishers. It takes only a calculation of ``env``'s own content: its data and
        terminology, and a library from its knowledge."""
        from cql_databricks.result.store import SchemaResultStore

        return Overlay(SchemaResultStore(env.official, self._run, requires=official_identities(self, env)),
                       self._official(env))

    def _official(self, env: Environment):
        """RUN-CLIENT-RESULT-OWNERSHIP: any writer's results in ``env``'s official schema, official by construction."""
        from cql_databricks.result.store import OFFICIAL as REUSE_OFFICIAL, SchemaResultResolver

        return SchemaResultResolver(env.official, self._run, reuse=REUSE_OFFICIAL)


#: CLIENT-ENVIRONMENT-CACHE: how long an App keeps a caller's environments before finding them again.
CACHE_MAX_AGE_SECONDS = 300.0


class EnvironmentCache:
    """CLIENT-ENVIRONMENT-CACHE: the environments each caller can see, kept for the process that holds the cache.

    An App serves many calls for many users, and each call builds its resolvers anew, so a resolver's own once-only
    read does not outlive the call. This keeps each caller's list, keyed by whatever names the caller to the holder
    (an App keys by the signed-in user, as its held warehouse sessions are), never shared between callers, since
    each sees only what Unity Catalog shows them. It holds environments, never a runner: a forwarded token expires.

    A list is found again when it is older than ``max_age`` seconds, when :meth:`drop` drops it, and once when a
    resolver from :meth:`resolver` cannot find a name or a single default in it. Calls for one caller while their
    list is being found share that one lookup. An object retagged is seen at the latest after ``max_age``. ``require`` refuses environments while their tags are not governed (`DEPLOY-SANDBOX`)."""

    def __init__(self, *, max_age: float = CACHE_MAX_AGE_SECONDS, clock: Callable[[], float] = time.monotonic,
                 require: bool = False) -> None:
        self._max_age = max_age
        self._clock = clock
        self._require = require
        self._lock = threading.Lock()
        self._held: dict[str, tuple[list[Environment], float]] = {}
        #: Each caller's lookup in flight, which their other calls wait on.
        self._finding: InFlight[list[Environment]] = InFlight()
        self._generation = 0

    @property
    def generation(self) -> int:
        """Moves when a caller's list changes or is dropped; reading it never finds anything."""
        return self._generation

    def resolver(self, caller: str, run) -> EnvironmentResolver:
        """An :class:`EnvironmentResolver` on ``run`` whose list is ``caller``'s, held here."""
        return EnvironmentResolver(run, found=lambda: self.environments(caller, run),
                                   refresh=lambda: self.reload(caller, run))

    def environments(self, caller: str, run) -> list[Environment]:
        """``caller``'s held list, or the one ``run`` finds when none is held or it is too old."""
        with self._lock:
            held = self._held.get(caller)
        if held is not None and self._clock() - held[1] < self._max_age:
            _refuse_ungoverned(self._require)
            return list(held[0])
        return self.reload(caller, run)

    def reload(self, caller: str, run) -> list[Environment]:
        """Find ``caller``'s list through ``run`` and hold it. The lookup runs outside the lock: it takes seconds, and
        another caller's must not wait on it. A call for ``caller`` while one of theirs is finding waits for that
        lookup's list, or its error, instead of running another: a page's reads arrive together, and each would
        otherwise find the list again on the user's one session."""
        def find() -> list[Environment]:
            found = find_environments(run, require=self._require)
            with self._lock:
                before = self._held.get(caller)
                self._held[caller] = (found, self._clock())
                if before is None or before[0] != found:
                    self._generation += 1
            return found

        return list(self._finding.run(caller, find))

    def drop(self, caller: str) -> None:
        """Forget ``caller``'s list; the next read finds it again."""
        with self._lock:
            self._held.pop(caller, None)
            self._generation += 1


def official_identities(environments: EnvironmentResolver, env: Environment) -> dict[str, frozenset[str]]:
    """RUN-CLIENT-DRAFT-RESULTS: the resolver identities a calculation of ``env``'s own content binds, by role: its data
    and terminology, and its knowledge, read by name or from its location ``store:<catalog>.<schema>``."""
    knowledge = environments.knowledge_source(env)
    where = f"{knowledge.catalog}.{knowledge.schema}"
    return {"data": frozenset({environments.data(env).identity()}),
            "terminology": frozenset({environments.terminology(env).identity()}),
            "knowledge": frozenset({where, f"store:{where}"})}


def _usable(env: Environment) -> Environment:
    """CLIENT-ENVIRONMENT-RESOLVER: ``env``, or a failure naming every rule it breaks."""
    if env.problems:
        raise EnvironmentLookupError(f"environment {env.name!r} cannot be used: {'; '.join(env.problems)} "
                                     f"(CLIENT-ENVIRONMENT)")
    return env
