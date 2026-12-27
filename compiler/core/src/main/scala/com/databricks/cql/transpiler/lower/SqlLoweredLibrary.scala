package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.Config
import com.databricks.cql.ir.CqlType
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.emit.SqlExpr.Col
import com.databricks.cql.transpiler.emit.SqlScript

/** The whole lowered library: the ordered [[SqlScript]] plus the metadata the boundary/consumers need. `names` is every
  * lowered define in Schedule order (the `defines` metadata); `relationDefines`/`listDefines` name the grain-first
  * `Relation` defines; `decisions` is the per-statement materialization rationale (what was staged as a barrier vs
  * inlined, and why). */
final case class SqlLoweredLibrary(script: SqlScript,
                                   names: Seq[String] = Nil,
                                   relationDefines: Set[String] = Set.empty,
                                   listDefines: Map[String, Boolean] = Map.empty,
                                   nullDefines: Set[String] = Set.empty,
                                   decisions: Seq[SqlMaterialization.Decision] = Nil,
                                   /** The RAW define names staged as a barrier (`CACHE TABLE`), in
                                     * Schedule order — the boundary set `LibraryDescribe` reports so a
                                     * consumer knows which defines become their own datasets. */
                                   materializedDefines: Set[String] = Set.empty,
                                   /** EMIT-SQL-OBJECT-PREFIX: the session-object namespace this
                                     * lowering emitted under (empty = bare names, the default). Carried
                                     * on the RESULT because every consumer that names an object —
                                     * `shapesOf`, the pipeline recipe cut — must use the same namespace
                                     * the script actually used; re-deriving it from a config the
                                     * consumer may not hold is how the two drift apart. */
                                   objectPrefix: String = "",
                                   /** DATA-MATERIALIZE-STORAGE: each object stored as a `table` barrier in
                                     * `materialize.schema`, by its one-part object name, to the qualified name
                                     * it is stored under. Empty for `temp_table` storage and on the pipeline
                                     * cut. */
                                   storedObjects: Map[String, String] = Map.empty,
                                   /** LANG-DATETIME-OFFSET: each define's CQL value type, per row: a relation
                                     * define's element type, any other define's whole type. */
                                   valueTypes: Map[String, CqlType] = Map.empty,
                                   /** LANG-EVALUATION-OFFSET: the run's evaluation offset, `+hh:mm`, the read
                                     * appends to a date-time ([[readValue]]). */
                                   evaluationOffset: Config.EvaluationOffset,
                                   /** ARCH-STMT-CUT: the statements cut below a define, in dependency order. */
                                   cuts: Seq[Cut] = Nil) {
  /** DATA-MATERIALIZE-STORAGE: the relation a reader reads object `obj` from: its stored table, or `obj`. */
  def located(obj: String): String = storedObjects.getOrElse(obj, obj)

  /** LANG-DATETIME-OFFSET: how a reader of define `name`'s result reads its value column, with the evaluation
    * offset on each date-time ([[SqlValueRead]]). A define that reads another reads the plain column. */
  def readValue(name: String): SqlExpr =
    SqlValueRead.of(valueTypes.getOrElse(name, CqlType.AnyType), Col(SystemColumns.Val), evaluationOffset.text)
}

/** ARCH-STMT-CUT, EMIT-SQL-CUT-RECIPE: a statement cut below define `define`, stored as `obj`. On the pipeline cut
  * its readers read it by `published`, the name of its own recipe. */
final case class Cut(obj: String, published: Option[String], define: String)
