package com.databricks.cql.service

import com.databricks.cql.meta.LibraryGraph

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
                               ujson.Obj("id" -> id, "version" -> v.map(ujson.Str(_)).getOrElse(ujson.Null)) }))
}
