package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.Config
import com.databricks.cql.transpiler.emit.{SqlRel, SqlStmt}

/** Maps a materialize decision to SQL STATEMENTS (EMIT-SQL-EXECUTE, DATA-MATERIALIZE-STORAGE): a non-materialized define
  * is a logical `CREATE OR REPLACE TEMP VIEW` (Catalyst re-derives / shares it); a materialized one is a barrier whose
  * rows are STORED, so a reader scans them and never re-analyzes its query. `materialize.as` picks the storage: a session
  * temporary table (`temp_table`, Databricks), or a table in `materialize.schema` (`table`, any Spark), dropped first as
  * OSS Spark cannot replace a table from a query.
  *
  * The DECISION itself (materialize or not) is a simple SEMANTIC classification of the define, made in
  * [[SqlFrameLowering]] — NOT the proto path's structural cost × reuse model. Each decision carries a
  * single [[Decision.reason]] term (`population` | `valueset` | `date` | `filter` | `pushdown` |
  * `passthru` | `scalar` | `base`) so the diagnostics report reads at a glance. */
object SqlMaterialization {

  /** One materialization decision for the diagnostics report: the object, its statement KIND
    * (`view` | `temp_table` | `table`), and the single-term REASON. */
  final case class Decision(name: String, kind: String, reason: String)

  /** The statements for object `name` and their kind: a logical view when `materialize` is false, else a barrier
    * stored as `env.config.materializeAs` says. A `table` barrier off the pipeline cut is named `<schema>.<name>`,
    * the name every reference to it reads ([[SqlEvalEnv.storedName]]). */
  def statements(name: String, rel0: SqlRel, materialize: Boolean, env: SqlEvalEnv): (Seq[SqlStmt], String) =
    // ARCH-SQL-CSE: the statement computes each repeated row value once.
    stored(name, SqlCse(rel0), materialize, env)

  /** The statements for object `name` as [[statements]] writes them, for a relation that needs no sharing pass. */
  def stored(name: String, rel: SqlRel, materialize: Boolean, env: SqlEvalEnv): (Seq[SqlStmt], String) = {
    if (!materialize) (Seq(SqlStmt.CreateView(name, rel)), "view")
    else env.config.materializeAs match {
      case Config.MaterializeAs.TempTable => (Seq(SqlStmt.TempTable(name, rel)), "temp_table")
      case Config.MaterializeAs.Table =>
        val stored = if (env.qualifiesTables) env.storedName(name) else name
        (Seq(SqlStmt.DropTable(stored), SqlStmt.Table(stored, rel)), "table")
    }
  }

  /** DATA-MATERIALIZE-POLICY: whether define `name` (body `expr`) is stored, and why. `materialize.mode` `all` stores
    * every define and `none` none; `costly` stores a measure population and a define that filters
    * (EXEC-MATERIALIZE-FILTER). `relDefs` are the defines held as rows. */
  def decide(name: String, expr: com.databricks.cql.ir.Expr, relDefs: Set[String], env: SqlEvalEnv): (Boolean, String) = {
    val c = SqlFrameLowering.classify(name, expr, relDefs)
    env.config.materializeMode.key match {
      case "all"  => if (c._1) c else (true, "mode-all")
      case "none" => (false, "mode-none")
      case _      => c
    }
  }
}
