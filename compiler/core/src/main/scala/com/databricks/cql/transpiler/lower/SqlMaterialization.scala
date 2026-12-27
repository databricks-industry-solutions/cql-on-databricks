package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.Config
import com.databricks.cql.ir.{As, Expr, ExpressionRef, Query, Retrieve}
import com.databricks.cql.transpiler.emit.{SqlRel, SqlStmt}

/** Maps a materialize decision to SQL STATEMENTS (EMIT-SQL-EXECUTE, DATA-MATERIALIZE-STORAGE): a non-materialized define
  * is a logical `CREATE OR REPLACE TEMP VIEW` (Catalyst re-derives / shares it); a materialized one is a barrier whose
  * rows are STORED, so a reader scans them and never re-analyzes its query. `materialize.as` picks the storage: a session
  * temporary table (`temp_table`, Databricks), or a table in `materialize.schema` (`table`, any Spark), dropped first as
  * OSS Spark cannot replace a table from a query.
  *
  * The DECISION itself (materialize or not) is a simple SEMANTIC classification of the define ([[classify]]), not a
  * structural cost × reuse model. Each decision carries a single [[Decision.reason]] term (`population` | `valueset` | `date` | `filter` | `pushdown` |
  * `passthru` | `scalar` | `base`) so the diagnostics report reads at a glance. */
object SqlMaterialization {

  /** One materialization decision for the diagnostics report: the object, its statement KIND
    * (`view` | `temp_table` | `table`), and the single-term REASON. */
  final case class Decision(name: String, kind: String, reason: String)

  /** The statements for object `name` and their kind: a logical view when `materialize` is false, else a barrier
    * stored as `env.config.materializeAs` says. A `table` barrier off the pipeline cut is named `<schema>.<name>`,
    * the name every reference to it reads ([[SqlEvalEnv.storedName]]). */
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
  def decide(name: String, expr: Expr, relDefs: Set[String], env: SqlEvalEnv): (Boolean, String) = {
    val c = classify(name, expr, relDefs)
    env.config.materializeMode.key match {
      case "all"  => if (c._1) c else (true, "mode-all")
      case "none" => (false, "mode-none")
      case _      => c
    }
  }

  /** EXEC-MATERIALIZE-FILTER: `(materialize?, single-term reason)` for a define. If it filters, it materializes, and so
    * does a measure population, which is a requested output. The whole body is scanned, so a filter one level down
    * (`exists (<filtered query>)`, `A or B` over filtered `exists`) counts, and the decision follows what a define does,
    * not how big it renders.
    *
    * "Filters" means a construct that prunes rows ([[filterReason]]): a `Retrieve` carrying a scan filter (value set or
    * code, folded date range, period scan window, or a `LANG-RETRIEVE-PROFILE` constraint), or a `Query` with a
    * `where` / `with` / `without`. A reference to a sibling define is a leaf, so a define that only passes an
    * already-filtered upstream through stays a `pushdown` view (`DATA-SKIP-UNFILTERED`).
    *
    * Reason terms, in priority order: `population`, `valueset`, `date`, `profile`, `filter` (staged); `passthru`,
    * `pushdown`, `scalar` (view). The term is diagnostic only; the boolean is what emits. */
  private[cql] def classify(name: String, expr: Expr, relDefs: Set[String]): (Boolean, String) =
    if (isPopulation(name)) (true, "population")
    else filterReason(expr) match {
      case Some(term) => (true, term)
      case None       => (false, unfilteredTerm(expr, relDefs))
    }

  /** The strongest row-pruning construct anywhere in a define body, or `None` when the body prunes nothing. Priority
    * orders the reason only (any hit materializes), so the report names the most informative cause. */
  private def filterReason(expr: Expr): Option[String] = {
    var vs, date, profile, filter = false
    // Each node once: a `let` or an inlined argument is one node at every use, so a walk per path can be exponential.
    expr.collectOnce { case n @ (_: Retrieve | _: Query) => n }.foreach {
      case r: Retrieve =>
        if (r.codes.isDefined) vs = true
        if (r.dateRange.isDefined || r.periodScanFilter.isDefined) date = true
        if (r.profileConstraint.isDefined) profile = true
      case q: Query =>
        if (q.where.isDefined || q.relationships.nonEmpty) filter = true
      case _ => ()
    }
    if (vs) Some("valueset")
    else if (date) Some("date")
    else if (profile) Some("profile")
    else if (filter) Some("filter")
    else None
  }

  /** The diagnostic term for a define that prunes NOTHING: `passthru` (a bare unfiltered retrieve,
    * DATA-SKIP-UNFILTERED), `pushdown` (a query reading an already-staged sibling define), or `scalar`
    * (a subject-grained scalar/reduction). All three stay logical views. */
  private def unfilteredTerm(expr: Expr, relDefs: Set[String]): String =
    if (retrieveOf(expr).isDefined) "passthru"
    else expr match {
      case q: Query if q.sources.exists(s => s.expr match {
            case ExpressionRef(n, None) => relDefs.contains(n)
            case _                      => false
          }) => "pushdown"
      case _ => "scalar"
    }

  /** A measure population by name (the CQL population defines) — always materialized. */
  private def isPopulation(name: String): Boolean = {
    val n = name.toLowerCase
    Seq("initial population", "denominator", "numerator", "measure population", "eligible").exists(n.contains)
  }

  /** The retrieve a define body scans, seeing through a Choice-construct `As` wrapper; `None` if the body
    * is not a (possibly-wrapped) bare retrieve. */
  private def retrieveOf(e: Expr): Option[Retrieve] = e match {
    case r: Retrieve                          => Some(r)
    case As(inner, _, _, cts) if cts.nonEmpty => retrieveOf(inner)
    case _                                    => None
  }
}
