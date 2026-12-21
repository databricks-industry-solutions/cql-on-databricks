package com.databricks.cql.plan

import com.databricks.cql.env.Config
import com.databricks.cql.error.ConfigError
import com.databricks.cql.ir._
import com.databricks.cql.passes.SchemaPaths
import com.databricks.cql.sema.ViewSlots
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import com.databricks.cql.transpiler.lower.SqlFrameLowering
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary

/** EMIT-SQL-LOWERING-KEY, ARCH-PLAN-DAG: the relational lowering, chosen by `lowering = relational`. It plans the
  * library ([[Planner]]) and writes the SQL of the finished plan ([[PlanEmit]]). A construct the planner does not plan
  * yet fails the compile, naming it. It never falls back to the array lowering.
  *
  * DATA-MODEL-SUBSET: the planner reads a choice's slots the bound data holds ([[ViewSlots]]), as the array lowering
  * does, so the SQL names no field a view leaves out. */
object RelationalLowering {
  def lower(lib: Library, env: SqlEvalEnv, target: Option[String] = None): SqlLoweredLibrary = {
    // DATA-RETRIEVE-BARRIER-OPT: retrieve barriers are the array lowering's. A setting no lowering reads is refused,
    // not ignored.
    if (env.config.materializeRetrieves != Config.RetrieveMode.None)
      throw ConfigError("materialize.retrieves", env.config.materializeRetrieves.key,
        "none under the relational lowering, which stores no retrieve barrier")
    // DATA-PATH-IN-SCHEMA, DATA-MODEL-SUBSET: the check the array lowering runs, before any planning, so a path the
    // bound data's shape lacks fails here, naming it. The same check and the same typing, not a relational copy.
    SchemaPaths.check(lib, SqlFrameLowering.typeOfLib(lib), env.shapes)
    ViewSlots.withShapes(env.shapes.map(_.values))(PlanEmit.emit(Planner.plan(lib), lib, env, target))
  }
}
