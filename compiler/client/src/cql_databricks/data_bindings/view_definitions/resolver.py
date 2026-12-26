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
from collections.abc import Collection, Mapping, Sequence

from cql_databricks.compiler.reshape import PATIENT_ID, RESOURCE, _ident, _literal, model_client, quote_name, \
    table_name
from cql_databricks.data_bindings.runner import spark_runner
from cql_databricks.resolvers.interfaces import CallSite, DataFrameRelation, DataResolver, Relation, TableRelation, \
    TerminologyResolver, layers

from . import fhirpath as fp
from . import labels as lb
from .check import CheckReport, ValueSetCodes, ViewDefinitionRefused, check
from .declarations import (ALL_MATCH, APPROXIMATION, ASSERTION, FACT, ONLY_FORM, SAME_ANSWER, Declaration,
                           DeclarationError, FactCheck, assertions_for, digest, violations_sql)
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
                             fhir: Mapping[str, str] | None = None, runner=None,
                             surrogate_keys: Mapping[str, Collection[str]] | None = None) -> ViewDefinitionDataResolver:
    """BIND-VIEWDEF: rebuild each FHIR type from the table its ViewDefinition made, write the rebuilds as views in
    ``schema`` (``catalog.schema``), and return the resolver that binds them. ``tables`` maps a ViewDefinition's name to
    its table, ``catalog.schema.table``. ``fhir`` maps a FHIR type to a table on the data contract holding FHIR for the
    same tables; with it, every fact and assertion is checked first, and a same-answer fact runs each measure it names
    over ``fhir`` and over the rebuilds through ``runner`` (by default the zero-config client), comparing every
    subject. Several ViewDefinitions over one type are joined (`BIND-VIEWDEF-UNION`). ``surrogate_keys`` names, by
    ViewDefinition, the columns whose table holds its own number for a row in place of a key (`BIND-VIEWDEF-OMOP`).
    Runs as the caller, who needs ``CREATE TABLE`` on ``schema`` and ``SELECT`` on the tables."""
    if not _SCHEMA_NAME.match(schema or ""):
        raise ValueError(f"a schema is named catalog.schema, not {schema!r}")
    run = spark_runner(spark)
    rebuilds, structs, checks = _rebuild_all(spark, view_definitions, {n: table_name(t) for n, t in tables.items()},
                                             client=client, declarations=declarations, fhir=fhir, run=run,
                                             surrogate_keys=surrogate_keys)
    views = {t: f"{schema}.{t.lower()}" for t in rebuilds}
    for t in sorted(rebuilds):
        run(f"CREATE OR REPLACE VIEW {quote_name(views[t])} AS {rebuilds[t].sql}")
    from cql_databricks.resolvers import TableDataResolver

    same = _same_answer(spark, declarations, TableDataResolver(views), fhir, runner)
    _refuse_false(same)
    return ViewDefinitionDataResolver(views=views, rebuilds=rebuilds, structs=structs, declarations=declarations,
                                      checks=checks + same)


def bind_view_definitions(spark, *, view_definitions: Sequence[ViewDefinition], frames: Mapping[str, object],
                          client=None, declarations: Sequence[Declaration] = (),
                          fhir: Mapping[str, str] | None = None, runner=None,
                          surrogate_keys: Mapping[str, Collection[str]] | None = None) -> ViewDefinitionDataResolver:
    """BIND-VIEWDEF: the rebuilds :func:`publish_view_definitions` makes, for this Spark session only. ``frames`` maps a
    ViewDefinition's name to a DataFrame of its table. Each frame is registered as a temporary view the client owns,
    and each rebuild is a DataFrame over it, so nothing is written to a catalog. ``reset(spark)`` drops the views
    (`CLIENT-SESSION-RESET`). ``fhir``, ``runner`` and ``surrogate_keys`` are as :func:`publish_view_definitions` takes
    them."""
    from cql_databricks.compiler.relations import VIEW_PREFIX

    sources: dict[str, str] = {}
    for name, frame in sorted(frames.items()):
        source = VIEW_PREFIX + hashlib.sha256(f"viewdef\x1f{name}\x1f{id(frame)}".encode()).hexdigest()[:16]
        frame.createOrReplaceTempView(source)
        sources[name] = source
    rebuilds, structs, checks = _rebuild_all(spark, view_definitions, sources, client=client,
                                             declarations=declarations, fhir=fhir, run=spark_runner(spark),
                                             surrogate_keys=surrogate_keys)
    from cql_databricks.resolvers import DataFrameDataResolver

    rebuilt = {t: spark.sql(rb.sql) for t, rb in sorted(rebuilds.items())}
    same = _same_answer(spark, declarations, DataFrameDataResolver(rebuilt, name="viewdef-check"), fhir, runner)
    _refuse_false(same)
    return ViewDefinitionDataResolver(frames=rebuilt, rebuilds=rebuilds, structs=structs, declarations=declarations,
                                      checks=checks + same)


def run_forward(spark, view: ViewDefinition, *, fhir: str):
    """BIND-VIEWDEF-FORWARD: the table ``view`` makes from ``fhir``, a table on the data contract (``catalog.schema.table``)
    holding ``view.resource``, as a DataFrame. Its ``resource`` column's own type types every path."""
    from .forward import forward_sql

    table = table_name(fhir)
    struct = spark.table(table).schema[RESOURCE].dataType
    return spark.sql(forward_sql(view, relation=quote_name(table), struct=struct))


def _rebuild_all(spark, view_definitions: Sequence[ViewDefinition], tables: Mapping[str, str], *, client,
                 declarations: Sequence[Declaration], fhir: Mapping[str, str] | None, run,
                 surrogate_keys: Mapping[str, Collection[str]] | None = None):
    """BIND-VIEWDEF-REBUILD, BIND-VIEWDEF-DECLARE: the rebuild of each FHIR type from ``tables`` (a ViewDefinition's
    name to the relation holding its table), the model's ``resource`` struct for each, and the check of each fact and
    assertion against ``fhir``. A false one refuses, naming it.

    Several ViewDefinitions over one type each rebuild their own resources, and the type is their union
    (`BIND-VIEWDEF-UNION`): a path one of them leaves out is a ``subset`` for the union, and a resource two of them
    keep refuses the rebuild, naming both. A path an approximation accepts as ``absent`` is held as null."""
    by_type: dict[str, list[ViewDefinition]] = {}
    for v in view_definitions:
        by_type.setdefault(v.resource, []).append(v)
    model = model_client(spark, client)
    rebuilds: dict[str, Rebuild] = {}
    structs: dict[str, object] = {}
    for t, views in sorted(by_type.items()):
        struct = model.resource_schema(t).struct
        parts = []
        for v in views:
            if v.name not in tables:
                raise ValueError(f"no table is given for ViewDefinition {v.name!r}")
            table = tables[v.name]
            types = {f.name: f.dataType.simpleString() for f in spark.table(table).schema.fields}
            parts.append(rebuild(v, table=table, table_types=types, struct=struct,
                                 assertions=assertions_for(v.name, declarations),
                                 surrogate_keys=frozenset((surrogate_keys or {}).get(v.name, ()))))
        nulls = sorted({d.relative_path for d in declarations
                        if d.kind == APPROXIMATION and d.accepts == lb.ABSENT and d.fhir_type == t})
        rebuilds[t] = _combine(spark, t, parts, struct, nulls, run)
        structs[t] = struct
    checks: list[FactCheck] = []
    if fhir is not None:
        for d in declarations:
            if d.kind not in (FACT, ASSERTION) or d.fact == SAME_ANSWER or d.fhir_type not in by_type \
                    or d.fhir_type not in fhir:
                continue
            v, rb = by_type[d.fhir_type][0], rebuilds[d.fhir_type]
            if d.kind == ASSERTION:
                v = next(x for x in by_type[d.fhir_type] if x.name == d.view)
            key = next((c.name for c in v.columns() if _is_key(c.expr)), None)
            sql = violations_sql(d, view=v, loss=_loss_for(rb, d), relation=quote_name(table_name(fhir[d.fhir_type])),
                                 struct=structs[d.fhir_type], table=quote_name(tables[v.name]), key_column=key)
            n = int(run(sql)[0]["violations"])
            checks.append(FactCheck(d, n))
        _refuse_false(checks)
    return rebuilds, structs, checks


def _refuse_false(checks: Sequence[FactCheck]) -> None:
    false = [c for c in checks if not c.holds]
    if false:
        raise DeclarationError("These declarations are false on this data:\n" + "\n".join(
            f"  - {c.declaration.describe()} {c.detail or f'{c.violations} resources break it'}" for c in false))


def _combine(spark, fhir_type: str, parts: Sequence[Rebuild], struct, nulls: Sequence[str], run) -> Rebuild:
    """BIND-VIEWDEF-UNION, BIND-VIEWDEF-DECLARE: one rebuild of ``fhir_type`` from its ViewDefinitions' ``parts``, with
    the ``nulls`` paths held as null. Parts of different shapes, and null paths, are conformed to one struct through
    JSON, which keeps every value as it is."""
    if len(parts) == 1 and not nulls:
        return parts[0]
    shapes = [spark.sql(p.sql).schema[RESOURCE].dataType for p in parts]
    target = shapes[0]
    for shape in shapes[1:]:
        target = _merge_struct(target, shape, struct)
    for path in nulls:
        target = _merge_struct(target, _path_struct(struct, path, fhir_type), struct)
    patient = all(p.has_patient_id for p in parts)
    schema = _literal(target.json())
    selects = [f"SELECT {_ident(PATIENT_ID) + ', ' if patient else ''}from_json(to_json({_ident(RESOURCE)}), {schema}) "
               f"AS {_ident(RESOURCE)} FROM ({p.sql}) AS `__part`" for p in parts]
    sql = " UNION ALL ".join(selects)
    if len(parts) > 1:
        dup = run(f"SELECT {_ident(RESOURCE)}.`id` AS id, count(*) AS n FROM ({sql}) AS `__u` "
                  f"GROUP BY {_ident(RESOURCE)}.`id` HAVING count(*) > 1 LIMIT 1")
        if dup:
            raise RebuildError(" and ".join(p.view for p in parts),
                               f"more than one of them keeps {fhir_type} {dup[0]['id']}",
                               "Give each ViewDefinition over one type a where that the others' fail")
    return Rebuild(fhir_type=fhir_type, view=" + ".join(p.view for p in parts),
                   table=", ".join(p.table for p in parts), sql=sql,
                   labels=lb.union(fhir_type, [(p.view, p.labels) for p in parts]),
                   opaque=tuple(c for p in parts for c in p.opaque), has_patient_id=patient)


def _merge_struct(a, b, model):
    """The struct holding every field of ``a`` and of ``b``, in the model's order, merged inside lists and structs."""
    from pyspark.sql.types import ArrayType, StructField, StructType

    if isinstance(a, StructType) and isinstance(b, StructType):
        fa, fb = {f.name: f for f in a.fields}, {f.name: f for f in b.fields}
        mf = {f.name: f.dataType for f in model.fields} if isinstance(model, StructType) else {}
        order = [n for n in mf if n in fa or n in fb] + [n for n in list(fa) + list(fb) if n not in mf]
        out = []
        for n in dict.fromkeys(order):
            if n in fa and n in fb:
                out.append(StructField(n, _merge_struct(fa[n].dataType, fb[n].dataType, mf.get(n)), True))
            else:
                out.append(fa.get(n) or fb[n])
        return StructType(out)
    if isinstance(a, ArrayType) and isinstance(b, ArrayType):
        inner = model.elementType if isinstance(model, ArrayType) else None
        return ArrayType(_merge_struct(a.elementType, b.elementType, inner), True)
    if a.simpleString() != b.simpleString():
        raise RebuildError("", f"two ViewDefinitions hold one path as {a.simpleString()} and {b.simpleString()}")
    return a


def _path_struct(struct, path: str, fhir_type: str):
    """A struct holding only ``path`` of the model's ``struct``, at its model type."""
    from pyspark.sql.types import ArrayType, StructField, StructType

    def go(dtype, names):
        if not names:
            return dtype
        if isinstance(dtype, ArrayType):
            return ArrayType(go(dtype.elementType, names), True)
        fields = {f.name: f.dataType for f in getattr(dtype, "fields", ())}
        if names[0] not in fields:
            raise DeclarationError(f"{fhir_type}.{path} is not in the model")
        return StructType([StructField(names[0], go(fields[names[0]], names[1:]), True)])
    return go(struct, path.split("."))


def _same_answer(spark, declarations: Sequence[Declaration], data: DataResolver, fhir: Mapping[str, str] | None,
                 runner) -> list[FactCheck]:
    """BIND-VIEWDEF-DECLARE: check each same-answer fact. Each measure it names runs over ``fhir`` and over the
    rebuilds, bound directly as ``data``, and every subject must have the same value in every population. ``runner``
    runs one measure, ``runner(measure, data, period)``, giving ``{population: {subject: value}}``."""
    from cql_databricks.resolvers import TableDataResolver

    facts = [d for d in declarations if d.kind == FACT and d.fact == SAME_ANSWER]
    if not facts:
        return []
    if fhir is None:
        # It covers every loss, so it is only ever taken checked.
        raise DeclarationError(f"{facts[0].describe()} It is checked against the FHIR the tables came from, so the "
                               f"binding needs that FHIR (fhir=)")
    runner = runner or _connect_runner(spark)
    source = TableDataResolver({t: table_name(n) for t, n in fhir.items()})
    checks = []
    for d in facts:
        differ: list[str] = []
        for m in d.measures:
            try:
                want, got = runner(m, source, d.period), runner(m, data, d.period)
            except Exception as e:  # noqa: BLE001 - the check fails loud, naming why
                raise DeclarationError(f"{d.describe()} Its check could not run {m} both ways: {e}") from e
            for population, values in sorted(want.items()):
                other = got.get(population, {})
                differ += [f"{m} {population} {s}" for s in sorted(set(values) | set(other))
                           if values.get(s) != other.get(s)]
        n = len(differ)
        detail = f"{n} {'answer differs' if n == 1 else 'answers differ'}: {', '.join(differ[:3])}" \
            + (" and others" if n > 3 else "") if differ else ""
        checks.append(FactCheck(d, len(differ), detail))
    return checks


def _connect_runner(spark):
    """A same-answer check's runner: the measure's populations through the zero-config client."""
    from cql_databricks.compiler import connect

    def run_measure(measure: str, data: DataResolver, period):
        query = connect(spark, data=data).cql(library=measure).with_measurement_period(*period)
        populations = query.populations()
        frames = query.exec(*populations)
        if not isinstance(frames, dict):
            frames = {populations[0]: frames}
        return {p: {str(r["__subject_id"]): r["__val"] for r in f.collect()} for p, f in frames.items()}
    return run_measure


def _is_key(expr) -> bool:
    """Whether a column holds the resource key: ``getResourceKey()`` or the path ``id``."""
    return isinstance(expr, fp.Path) and (
        expr.steps == (fp.Call("getResourceKey"),) or expr.steps == (fp.Member("id"),))
