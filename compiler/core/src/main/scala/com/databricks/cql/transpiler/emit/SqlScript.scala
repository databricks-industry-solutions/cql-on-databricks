package com.databricks.cql.transpiler.emit

/** A compiled measure/library as an ORDERED Spark SQL script (EMIT-SQL-EXECUTE) — the whole artifact
  * the transpiler produces and the client executes via `spark.sql()`. This is the auditable,
  * measurable replacement for the opaque ~685 MB Connect proto: one statement per define, in dependency
  * order, readable and runnable standalone in any SQL surface.
  *
  * Statement KIND is chosen by the SAME pure `MaterializationPolicy` the proto path uses (unchanged
  * cost model) — only the realization differs (view vs cached/materialized table). */
final case class SqlScript(statements: Seq[SqlStmt], target: String)

/** One statement of a [[SqlScript]]. */
sealed trait SqlStmt {
  /** The object name this statement defines (for ordering / dependency wiring / teardown). */
  def name: String
}

object SqlStmt {

  /** `CREATE OR REPLACE TEMP VIEW <name> AS <rel>` — a NON-materialized define, a retrieve mount
    * (DATA-RETRIEVE-NO-BARRIER), or any logical CTE-def. The default statement kind. */
  final case class CreateView(name: String, rel: SqlRel) extends SqlStmt

  /** `CREATE OR REPLACE TEMPORARY TABLE <name> AS <rel>`: a materialization barrier stored as a session temporary
    * table (DATA-MATERIALIZE-STORAGE, `materialize.as = temp_table`). Databricks only. A reader scans its rows and never
    * re-analyzes `rel`. */
  final case class TempTable(name: String, rel: SqlRel) extends SqlStmt

  /** `DROP TABLE IF EXISTS <name>`: clears a [[Table]] barrier's name before it is created, as OSS Spark cannot replace
    * a table from a query (DATA-MATERIALIZE-STORAGE). `name` is the table it drops. */
  final case class DropTable(name: String) extends SqlStmt

  /** `CREATE TABLE <name> AS <rel>`: a materialization barrier stored as a table in `materialize.schema`
    * (DATA-MATERIALIZE-STORAGE, `materialize.as = table`), `name` qualified by that schema. Any Spark. */
  final case class Table(name: String, rel: SqlRel) extends SqlStmt

  /** A materialization barrier of either storage: its name and its query. The pipeline cut and the size and
    * dependency walks read a barrier the same way whatever stores it. */
  object Barrier {
    def unapply(s: SqlStmt): Option[(String, SqlRel)] = s match {
      case TempTable(n, r) => Some((n, r))
      case Table(n, r)     => Some((n, r))
      case _               => None
    }
  }

}
