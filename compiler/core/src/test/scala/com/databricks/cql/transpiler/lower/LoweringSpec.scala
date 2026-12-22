package com.databricks.cql.transpiler.lower

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.{Config, Context, DataBinding}
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{ListExpr, Property, Query, QuerySource, Retrieve}
import com.databricks.cql.sema.ResourceShape
import com.databricks.cql.transpiler.emit.SqlRender
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** EMIT-SQL-LOWERING-KEY: `lowering` picks the lowering, and the relational one fails loud on what it does not lower. */
@RunWith(classOf[JUnitRunner])
class LoweringSpec extends AnyFunSuite {

  private val library = lib(edef("One", int("1")))

  test("the default lowering is the relational lowering (EMIT-SQL-LOWERING-KEY)") {
    val env = SqlEvalEnv(Context.Unfiltered)
    assert(SqlRender.render(Lowering.lower(library, env).script) ==
      SqlRender.render(com.databricks.cql.plan.RelationalLowering.lower(library, env).script))
  }

  test("the relational lowering refuses retrieve barriers, which it does not store (DATA-RETRIEVE-BARRIER-OPT)") {
    val env = SqlEvalEnv(Context.Unfiltered, Config.defaults.copy(materializeRetrieves = Config.RetrieveMode.All))
    val e = intercept[com.databricks.cql.error.ConfigError](Lowering.lower(library, env))
    assert(e.getMessage.contains("materialize.retrieves"), e.getMessage)
  }

  private val relational = SqlEvalEnv(Context.Unfiltered, Config.defaults.copy(lowering = Config.Lowering.Relational))

  test("the relational lowering lowers through the plan (EMIT-SQL-LOWERING-KEY, ARCH-PLAN-DAG)") {
    val out = SqlRender.render(Lowering.lower(library, relational).script)
    assert(out.contains("1 AS __val"), out)
  }

  test("the relational lowering names the construct it does not lower, and never falls back (EMIT-SQL-LOWERING-KEY)") {
    val e = intercept[UnsupportedNode](Lowering.lower(lib(edef("L", ListExpr(Seq(ListExpr(Seq(ListExpr(Seq(int("1"))))))))), relational))
    assert(e.elmType == "List")
    assert(e.getMessage.contains("define 'L'"))
  }

  test("DATA-PATH-IN-SCHEMA: the relational lowering fails a path the bound shape lacks, naming it, as the array lowering does") {
    val status = Query(Seq(QuerySource("O", Retrieve("{http://hl7.org/fhir}Observation", None, None, None, None, None))),
      None, Some(Property(None, Some("O"), "status")))
    val bound = SqlEvalEnv(Context.Unfiltered, Config.defaults.copy(lowering = Config.Lowering.Relational),
      data = Some(DataBinding(Some(DataBinding.Rule("env.data")), Map.empty, Map("Observation" ->
        ResourceShape.parse("Observation", "struct<resource:struct<id:string,valueQuantity:struct<value:double>>,patient_id:string>")))))
    val e = intercept[UnsupportedNode](Lowering.lower(lib(edef("S", status)), bound))
    assert(e.getMessage.contains("Observation.status"), e.getMessage)
  }
}
