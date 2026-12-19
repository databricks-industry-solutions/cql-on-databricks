package com.databricks.cql.plan

import com.databricks.cql.ir._
import com.databricks.cql.sema.ViewSlots
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary

/** EMIT-SQL-LOWERING-KEY, ARCH-PLAN-DAG: the relational lowering, chosen by `lowering = relational`. It plans the
  * library ([[Planner]]) and writes the SQL of the finished plan ([[PlanEmit]]). A construct the planner does not plan
  * yet fails the compile, naming it. It never falls back to the array lowering.
  *
  * DATA-MODEL-SUBSET: the planner reads a choice's slots the bound data holds ([[ViewSlots]]), as the array lowering
  * does, so the SQL names no field a view leaves out. */
object RelationalLowering {
  def lower(lib: Library, env: SqlEvalEnv, target: Option[String] = None): SqlLoweredLibrary =
    ViewSlots.withShapes(env.shapes.map(_.values))(PlanEmit.emit(Planner.plan(lib), lib, env, target))
}
