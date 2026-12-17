package com.databricks.cql.transpiler.lower

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.{Config, Context}
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.transpiler.emit.SqlRender
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** EMIT-SQL-LOWERING-KEY: `lowering` picks the lowering, and the relational one fails loud on what it does not lower. */
@RunWith(classOf[JUnitRunner])
class LoweringSpec extends AnyFunSuite {

  private val library = lib(edef("One", int("1")))

  test("the default lowering is the array lowering (EMIT-SQL-LOWERING-KEY)") {
    val env = SqlEvalEnv(Context.Unfiltered)
    assert(SqlRender.render(Lowering.lower(library, env).script) ==
      SqlRender.render(SqlFrameLowering.lower(library, env).script))
  }

  test("the relational lowering names the construct it does not lower, and never falls back (EMIT-SQL-LOWERING-KEY)") {
    val env = SqlEvalEnv(Context.Unfiltered, Config.defaults.copy(lowering = Config.Lowering.Relational))
    val e = intercept[UnsupportedNode](Lowering.lower(library, env))
    assert(e.elmType == "Literal")
    assert(e.getMessage.contains("define 'One'"))
  }
}
