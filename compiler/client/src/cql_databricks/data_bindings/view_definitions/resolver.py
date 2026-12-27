"""BIND-VIEWDEF: tables made by SQL on FHIR v2 ViewDefinitions, bound as a data source in notebooks and Jobs.

:func:`publish_view_definitions` rebuilds each FHIR type from its ViewDefinition's table (`BIND-VIEWDEF-REBUILD`) and
writes the rebuild as a view, ``<catalog>.<schema>.<type in lower case>``, in a schema the caller names. It writes no
data, and tags nothing: the schema is not an environment, so the Apps never bind it. :func:`bind_view_definitions` makes
the same rebuilds for one Spark session, from DataFrames of the tables, and writes nothing to a catalog. When the caller
gives FHIR for the same tables, both check every fact and assertion first (`BIND-VIEWDEF-DECLARE`) and refuse on a false
one. :func:`run_forward` makes a ViewDefinition's table from FHIR, as a DataFrame (`BIND-VIEWDEF-FORWARD`).

The :class:`ViewDefinitionDataResolver` each returns binds each retrieve to its type's rebuild: a view, or a DataFrame
bound as :class:`~cql_databricks.resolvers.DataFrameDataResolver` binds one (`BIND-RELATION`). Before it binds
anything, it checks the library (`BIND-VIEWDEF-CHECK`) and refuses unless every data requirement is shown safe or
declared. No setting skips the check. Its identity covers the views, the rebuilds and the declarations, so a kept result
is tied to them (`CLIENT-RESOLVER-IDENTITY`). A result over DataFrames is never kept. A run under declarations logs each
one at WARNING and keeps the report in :attr:`ViewDefinitionDataResolver.last_report`.
"""
from __future__ import annotations

import hashlib
import logging
import re
from collections.abc import Mapping, Sequence

from cql_databricks.compiler.reshape import RESOURCE, model_client, quote_name, table_name
from cql_databricks.data_bindings.runner import spark_runner
from cql_databricks.resolvers.interfaces import CallSite, DataFrameRelation, DataResolver, Relation, TableRelation, \
    TerminologyResolver, layers

from . import fhirpath as fp
from . import labels as lb
from .check import CheckReport, ValueSetCodes, ViewDefinitionRefused, check
from .declarations import (ALL_MATCH, ASSERTION, FACT, ONLY_FORM, Declaration, DeclarationError, FactCheck,
                           assertions_for, digest, violations_sql)
from .reader import ViewDefinition
from .rebuild import Rebuild, RebuildError, rebuild

log = logging.getLogger(__name__)

_SCHEMA_NAME = re.compile(r"^[^./`\s]+\.[^./`\s]+$")


class ViewDefinitionDataResolver(DataResolver):
    """BIND-VIEWDEF: every retrieve from the rebuild of its type, after the library passes the check. The rebuilds are
    ``views``, by name, or ``frames``, DataFrames of one Spark session: one of the two. A run over frames is never kept
    (``reusable`` is false), and a SQL warehouse run refuses it (`BIND-RELATION`)."""

    def __init__(self, *, rebuilds: Mapping[str, Rebuild], structs: Mapping[str, object],
                 views: Mapping[str, str] | None = None, frames: Mapping[str, object] | None = None,
                 declarations: Sequence[Declaration] = (), checks: Sequence[FactCheck] = ()) -> None:
        if (views is None) == (frames is None):
            raise ValueError("ViewDefinitionDataResolver takes its rebuilds as views or as frames, one of the two")
        if not (views or frames):
            raise ValueError("ViewDefinitionDataResolver needs at least one FHIR type and its rebuild")
        self.views = None if views is None else {t: table_name(v) for t, v in sorted(views.items())}
        self.frames = None if frames is None else dict(sorted(frames.items()))
        self.reusable = frames is None
        self.rebuilds = dict(rebuilds)
        self.structs = dict(structs)
        self.declarations = tuple(declarations)
        self.checks = tuple(checks)
        self.last_report: CheckReport | None = None

    def identity(self) -> str:
        body = "\n".join(self.rebuilds[t].sql for t in sorted(self.rebuilds))
        sql = hashlib.sha256(body.encode()).hexdigest()[:16]
        where = (",".join(f"{t}={v}" for t, v in self.views.items()) if self.views is not None
                 else "session:" + ",".join(self.frames))
        return f"viewdefs:{where}:sql={sql}:declarations={digest(self.declarations)}"

    def types(self) -> frozenset[str]:
        return frozenset(self.views if self.views is not None else self.frames)

    def retrieve(self, site: CallSite) -> Relation:
        t = site.request.fhir_type
        if self.views is not None:
            return TableRelation(name=self.views[t])
        return DataFrameRelation(frame=self.frames[t], fhir_type=t)

    def report(self, graph, *, library: str | None, terminology: TerminologyResolver | None, run) -> CheckReport:
        """BIND-VIEWDEF-CHECK: the check of one library's ``describe`` graph, without refusing."""
        return check(measure=library, requirements=graph.data_requirements, rebuilds=self.rebuilds,
                     structs=self.structs, codes=value_set_codes(terminology, run), declarations=self.declarations)

    def admit(self, graph, *, library: str | None, terminology: TerminologyResolver | None, run) -> None:
        """BIND-VIEWDEF-CHECK: refuse ``library`` unless every data requirement is shown safe or declared."""
        report = self.report(graph, library=library, terminology=terminology, run=run)
        self.last_report = report
        if report.refusals:
            raise ViewDefinitionRefused(report)
        for d in report.declarations:
            log.warning("%s runs under a declaration: %s", library or "The library", d.describe())


def value_set_codes(terminology: TerminologyResolver | None, run) -> ValueSetCodes | None:
    """The codes of a value set, read from the run's terminology tables in precedence order, or None when there is no
    terminology or it is not tables (the check then refuses what needs the codes)."""
    if terminology is None or run is None:
        return None
    relation = terminology.rule()
    if relation is None:
        return None
    tables = [r for r in layers(relation)]
    if not all(isinstance(r, TableRelation) for r in tables):
        return None
    cache: dict[str, list[tuple[str, str]]] = {}

    def codes(value_set: str) -> list[tuple[str, str]]:
        if value_set not in cache:
            found: list[tuple[str, str]] = []
            for t in tables:
                rows = run(f"SELECT DISTINCT system, code FROM {quote_name(t.name)} WHERE valueset_id = :id",
                           {"id": value_set})
                if rows:
                    found = sorted((str(r["system"]), str(r["code"])) for r in rows)
                    break
            cache[value_set] = found
        return cache[value_set]
    return codes


def _loss_for(rb: Rebuild, d: Declaration) -> lb.Loss | None:
    """The loss a fact is checked against: a subset with its criterion, or the arm a choice keeps."""
    own = rb.labels.kept.get(d.relative_path, frozenset())
    want = lb.SUBSET if d.fact == ALL_MATCH else lb.ARM_ONLY if d.fact == ONLY_FORM else None
    matches = [x for x in own if x.kind == want]
    return matches[0] if matches else None


def publish_view_definitions(spark, schema: str, *, view_definitions: Sequence[ViewDefinition],
                             tables: Mapping[str, str], client=None, declarations: Sequence[Declaration] = (),
                             fhir: Mapping[str, str] | None = None) -> ViewDefinitionDataResolver:
    """BIND-VIEWDEF: rebuild each FHIR type from the table its ViewDefinition made, write the rebuilds as views in
    ``schema`` (``catalog.schema``), and return the resolver that binds them. ``tables`` maps a ViewDefinition's name to
    its table, ``catalog.schema.table``. ``fhir`` maps a FHIR type to a table on the data contract holding FHIR for the
    same tables; with it, every fact and assertion is checked first. Runs as the caller, who needs ``CREATE TABLE`` on
    ``schema`` and ``SELECT`` on the tables."""
    if not _SCHEMA_NAME.match(schema or ""):
        raise ValueError(f"a schema is named catalog.schema, not {schema!r}")
    run = spark_runner(spark)
    rebuilds, structs, checks = _rebuild_all(spark, view_definitions, {n: table_name(t) for n, t in tables.items()},
                                             client=client, declarations=declarations, fhir=fhir, run=run)
    views = {t: f"{schema}.{t.lower()}" for t in rebuilds}
    for t in sorted(rebuilds):
        run(f"CREATE OR REPLACE VIEW {quote_name(views[t])} AS {rebuilds[t].sql}")
    return ViewDefinitionDataResolver(views=views, rebuilds=rebuilds, structs=structs, declarations=declarations,
                                      checks=checks)


def bind_view_definitions(spark, *, view_definitions: Sequence[ViewDefinition], frames: Mapping[str, object],
                          client=None, declarations: Sequence[Declaration] = (),
                          fhir: Mapping[str, str] | None = None) -> ViewDefinitionDataResolver:
    """BIND-VIEWDEF: the rebuilds :func:`publish_view_definitions` makes, for this Spark session only. ``frames`` maps a
    ViewDefinition's name to a DataFrame of its table. Each frame is registered as a temporary view the client owns,
    and each rebuild is a DataFrame over it, so nothing is written to a catalog. ``reset(spark)`` drops the views
    (`CLIENT-SESSION-RESET`). ``fhir`` is as :func:`publish_view_definitions` takes it."""
    from cql_databricks.compiler.relations import VIEW_PREFIX

    sources: dict[str, str] = {}
    for name, frame in sorted(frames.items()):
        source = VIEW_PREFIX + hashlib.sha256(f"viewdef\x1f{name}\x1f{id(frame)}".encode()).hexdigest()[:16]
        frame.createOrReplaceTempView(source)
        sources[name] = source
    rebuilds, structs, checks = _rebuild_all(spark, view_definitions, sources, client=client,
                                             declarations=declarations, fhir=fhir, run=spark_runner(spark))
    return ViewDefinitionDataResolver(frames={t: spark.sql(rb.sql) for t, rb in sorted(rebuilds.items())},
                                      rebuilds=rebuilds, structs=structs, declarations=declarations, checks=checks)


def run_forward(spark, view: ViewDefinition, *, fhir: str):
    """BIND-VIEWDEF-FORWARD: the table ``view`` makes from ``fhir``, a table on the data contract (``catalog.schema.table``)
    holding ``view.resource``, as a DataFrame. Its ``resource`` column's own type types every path."""
    from .forward import forward_sql

    table = table_name(fhir)
    struct = spark.table(table).schema[RESOURCE].dataType
    return spark.sql(forward_sql(view, relation=quote_name(table), struct=struct))


def _rebuild_all(spark, view_definitions: Sequence[ViewDefinition], tables: Mapping[str, str], *, client,
                 declarations: Sequence[Declaration], fhir: Mapping[str, str] | None, run):
    """BIND-VIEWDEF-REBUILD, BIND-VIEWDEF-DECLARE: the rebuild of each FHIR type from ``tables`` (a ViewDefinition's
    name to the relation holding its table), the model's ``resource`` struct for each, and the check of each fact and
    assertion against ``fhir``. A false one refuses, naming it."""
    by_type: dict[str, ViewDefinition] = {}
    for v in view_definitions:
        if v.resource in by_type:
            raise RebuildError(v.name, f"{by_type[v.resource].name!r} also rebuilds {v.resource}",
                               "Give each FHIR type one ViewDefinition")
        by_type[v.resource] = v
    model = model_client(spark, client)
    rebuilds: dict[str, Rebuild] = {}
    structs: dict[str, object] = {}
    for t, v in sorted(by_type.items()):
        if v.name not in tables:
            raise ValueError(f"no table is given for ViewDefinition {v.name!r}")
        table = tables[v.name]
        struct = model.resource_schema(t).struct
        types = {f.name: f.dataType.simpleString() for f in spark.table(table).schema.fields}
        rebuilds[t] = rebuild(v, table=table, table_types=types, struct=struct,
                              assertions=assertions_for(v.name, declarations))
        structs[t] = struct
    checks: list[FactCheck] = []
    if fhir is not None:
        for d in declarations:
            if d.kind not in (FACT, ASSERTION) or d.fhir_type not in by_type or d.fhir_type not in fhir:
                continue
            v, rb = by_type[d.fhir_type], rebuilds[d.fhir_type]
            key = next((c.name for c in v.columns() if _is_key(c.expr)), None)
            sql = violations_sql(d, view=v, loss=_loss_for(rb, d), relation=quote_name(table_name(fhir[d.fhir_type])),
                                 struct=structs[d.fhir_type], table=quote_name(tables[v.name]), key_column=key)
            n = int(run(sql)[0]["violations"])
            checks.append(FactCheck(d, n))
        false = [c for c in checks if not c.holds]
        if false:
            raise DeclarationError("These declarations are false on this data:\n" + "\n".join(
                f"  - {c.declaration.describe()} {c.violations} resources break it" for c in false))
    return rebuilds, structs, checks


def _is_key(expr) -> bool:
    """Whether a column holds the resource key: ``getResourceKey()`` or the path ``id``."""
    return isinstance(expr, fp.Path) and (
        expr.steps == (fp.Call("getResourceKey"),) or expr.steps == (fp.Member("id"),))
