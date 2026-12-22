package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.Config
import com.databricks.cql.ir.Library
import com.databricks.cql.plan.RelationalLowering
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary

/** EMIT-SQL-LOWERING-KEY: the one entry to SQL lowering. `lowering` in the config picks the array lowering
  * ([[SqlFrameLowering]]) or the relational one ([[RelationalLowering]]). */
object Lowering {
  def lower(lib: Library, env: SqlEvalEnv, target: Option[String] = None): SqlLoweredLibrary =
    env.config.lowering match {
      case Config.Lowering.Arrays     => SqlFrameLowering.lower(lib, env, target)
      case Config.Lowering.Relational => RelationalLowering.lower(lib, env, target)
    }
}
