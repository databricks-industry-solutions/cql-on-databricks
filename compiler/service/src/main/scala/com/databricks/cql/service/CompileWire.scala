package com.databricks.cql.service

import com.databricks.cql.meta.LibraryGraph
import com.databricks.cql.passes.{DataRequirements, RetrieveCatalog}

/** The compile wire's JSON, written once for every host of a [[CompileService]]: the local [[OssCompileHost]] and
  * the Databricks compiler App. A host adds only what is its own, such as its compiler identity
  * (`SVC-COMPILER-IDENTITY`), so a client reads the same fields from either (`BUILD-CLIENT-COMPAT`). */
object CompileWire {

  /** One compiled statement: `{name, kind, sql}` (`EMIT-SQL-EXECUTE`). */
  def statementJson(s: SqlStatementOut): ujson.Obj =
    ujson.Obj("name" -> s.name, "kind" -> s.kind, "sql" -> s.sql)

  /** One define's read contract (`EMIT-SQL-VALUE-COLUMN`, `EMIT-SQL-OBJECT-PREFIX`): its object, row kind, value
    * column, and `valueRead`, the SQL read of that column with the evaluation offset (`LANG-DATETIME-OFFSET`). */
  def shapeJson(s: DefineShape): ujson.Obj =
    ujson.Obj("define" -> s.define, "object" -> s.obj, "kind" -> s.kind, "valueColumn" -> s.valueColumn,
              "valueRead" -> s.valueRead)

  /** DATA-RETRIEVE-BARRIER-OPT: a materialized read's coordinates on the wire — the provenance vehicle for
    * a dataset with no define to name it. Optionals render as `null` rather than being omitted, so the key
    * set is stable across recipes and a consumer can read a field without a presence test. */
  def readJson(s: ReadCoordinates): ujson.Obj = ujson.Obj(
    "resourceType"        -> s.resourceType,
    "profile"             -> s.profile.map(ujson.Str(_)).getOrElse(ujson.Null),
    "codeProperty"        -> s.codeProperty.map(ujson.Str(_)).getOrElse(ujson.Null),
    "codeFilterKind"      -> s.codeFilterKind,
    "valueSetId"          -> s.valueSetId.map(ujson.Str(_)).getOrElse(ujson.Null),
    "codes"               -> ujson.Arr.from(s.codes.map { case (sys, c) =>
                               ujson.Obj("system" -> sys, "code" -> c) }),
    "dateProperty"        -> s.dateProperty.map(ujson.Str(_)).getOrElse(ujson.Null),
    "dateFiltered"        -> s.dateFiltered,
    "periodProperty"      -> s.periodProperty.map(ujson.Str(_)).getOrElse(ujson.Null),
    "periodLowInclusive"  -> s.periodLowInclusive.map(ujson.Str(_)).getOrElse(ujson.Null),
    "periodHighExclusive" -> s.periodHighExclusive.map(ujson.Str(_)).getOrElse(ujson.Null),
    "consumedBy"          -> ujson.Arr.from(s.consumedBy),
    "callSites"           -> s.callSites)

  /** One dataset recipe of the compile-once pipeline plan (`PIPE-SQL-DAG-REUSE`). `durable` is present only on an
    * opt-in durable compile (`RUN-CLIENT-RESULT-IDENTITY`). */
  def recipeJson(d: DatasetRecipe): ujson.Obj = {
    val recipe = ujson.Obj(
      "name"           -> d.name,
      "target"         -> d.target,
      "reads"          -> ujson.Arr.from(d.reads),
      "query"          -> d.query,
      "library"        -> d.library,
      "libraryVersion" -> d.libraryVersion,
      "define"         -> d.define,
      "sqlFile"        -> d.sqlFile,
      "kind"           -> d.kind,
      "valueColumn"    -> d.valueColumn,
      // DATA-RETRIEVE-BARRIER-OPT: present only on a materialized READ recipe (absent → `null`), so
      // an existing consumer that ignores the key is unaffected.
      "retrieveRead"   -> d.retrieveRead.map(readJson).getOrElse(ujson.Null),
      "statements"     -> ujson.Arr.from(d.statements.map(statementJson)))
    d.durable.foreach(identity => recipe("durable") = identity.toJson)
    recipe
  }

  /** The neutral [[LibraryGraph]] (`/describe`): the graph an external pipeline reads to build its own dataset DAG.
    * `compilerVersion` is the engine's; a host with its own identity replaces it. */
  def graphJson(g: LibraryGraph): ujson.Obj = ujson.Obj(
    "defines"             -> ujson.Arr.from(g.defines),
    "dependencies"        -> ujson.Obj.from(g.dependencies.view.mapValues(ujson.Arr.from(_)).toSeq),
    "boundaries"          -> ujson.Arr.from(g.boundaries.toSeq.sorted),
    "materializedDefines" -> ujson.Arr.from(g.materializedDefines.toSeq.sorted),
    "compilerVersion"     -> g.compilerVersion,
    "terminologyVersion"  -> g.terminologyVersion.map(ujson.Str(_)).getOrElse(ujson.Null),
    // EMIT-DESCRIBE-ENCODING: the carrier encoding + the per-resource demand contract (sorted for
    // determinism) a downstream pipeline validates its typed-subset coverage against.
    "encoding"            -> g.encoding,
    "retrieveDemand"      -> ujson.Obj.from(g.retrieveDemand.toSeq.sortBy(_._1).map { case (k, v) => k -> ujson.Arr.from(v) }),
    // EMIT-SQL-VALUE-COLUMN: the per-define ROW shape + the one payload column, so `describe` alone
    // tells a consumer how to READ each define (no second compile call, no schema probe).
    "defineKinds"         -> ujson.Obj.from(g.defineKinds.toSeq.sortBy(_._1).map { case (k, v) => k -> ujson.Str(v) }),
    "valueColumn"         -> g.valueColumn,
    // EMIT-DESCRIBE-RETRIEVE-TYPES: every retrieved type, so a caller binds exactly the data a run needs.
    "retrieveTypes"       -> ujson.Arr.from(g.retrieveTypes),
    // BIND-CALL-SITE: every call site with its id and context.
    "sites"               -> ujson.Arr.from(g.sites.map(_.describeJson)),
    "valueSets"           -> ujson.Arr.from(g.valueSets.map { case (id, v) =>
                               ujson.Obj("id" -> id, "version" -> v.map(ujson.Str(_)).getOrElse(ujson.Null)) }),
    // EMIT-DESCRIBE-DATA-REQUIREMENTS: the data the library reads, per type.
    "dataRequirements"    -> ujson.Obj.from(g.dataRequirements.toSeq.sortBy(_._1).map { case (t, n) =>
                               t -> dataRequirementsJson(n) }))

  /** EMIT-DESCRIBE-DATA-REQUIREMENTS: one type's data requirements on the wire. */
  def dataRequirementsJson(n: DataRequirements.TypeNeeds): ujson.Obj = {
    def opt(v: Option[String]): ujson.Value = v.map(ujson.Str(_)).getOrElse(ujson.Null)
    def filter(f: RetrieveCatalog.CodeFilter): ujson.Obj = f match {
      case RetrieveCatalog.ValueSet(id, _) => ujson.Obj("valueSet" -> id)
      case RetrieveCatalog.Codes(codes, _) =>
        ujson.Obj("codes" -> ujson.Arr.from(codes.map { case (system, code) => ujson.Obj("system" -> system, "code" -> code) }))
      case RetrieveCatalog.Other(elmType) => ujson.Obj("other" -> elmType)
    }
    ujson.Obj(
      "whole" -> n.whole,
      "paths" -> ujson.Arr.from(n.paths.map(p => ujson.Obj(
        "path" -> p.path, "defines" -> ujson.Arr.from(p.defines), "positional" -> p.positional,
        "precision" -> opt(p.precision), "whole" -> p.whole, "tests" -> ujson.Arr.from(p.tests.map(filter)),
        "other" -> p.other))),
      "retrieves" -> ujson.Arr.from(n.retrieves.map(r => ujson.Obj(
        "define" -> r.define, "codePath" -> opt(r.codePath),
        "codeFilter" -> r.codeFilter.map(filter).getOrElse(ujson.Null), "dateProperty" -> opt(r.dateProperty)))))
  }
}
