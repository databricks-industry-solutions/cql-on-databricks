package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary

/** EMIT-SQL-LOWERING-KEY: the relational lowering, chosen by `lowering = relational`. It lowers no construct yet, so
  * it fails the compile naming the first construct of the first define it would lower. It never falls back to the
  * array lowering. */
object RelationalLowering {
  def lower(lib: Library, env: SqlEvalEnv, target: Option[String] = None): SqlLoweredLibrary = {
    val contextNames = lib.contexts.map(_.name).toSet
    val first = lib.statements.collectFirst { case d: ExpressionDef if !contextNames.contains(d.name) => d }
    first match {
      case Some(d) =>
        throw UnsupportedNode(d.expression.elmType,
          s"the relational lowering does not lower ${d.expression.elmType} (define '${d.name}')")
      case None =>
        throw UnsupportedNode("Library", s"the relational lowering does not lower library '${lib.id}'")
    }
  }
}
