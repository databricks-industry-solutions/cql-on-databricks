package com.databricks.cql.plan

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.{Config, Context, DataBinding}
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{ListExpr, Property, Query, QuerySource, Retrieve}
import com.databricks.cql.sema.ResourceShape
import com.databricks.cql.transpiler.emit.SqlRender
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-PLAN-DAG: the lowering plans the library and writes the plan's SQL, and fails loud on what it does not plan. */
@RunWith(classOf[JUnitRunner])
class RelationalLoweringSpec extends AnyFunSuite {

  private val env = SqlEvalEnv(Context.Unfiltered)

  test("the lowering lowers through the plan (ARCH-PLAN-DAG)") {
    val out = SqlRender.render(RelationalLowering.lower(lib(edef("One", int("1"))), env).script)
    assert(out.contains("1 AS __val"), out)
  }

  test("the lowering names the construct it does not plan (ARCH-PLAN-DAG, CORE-NO-SILENT-MISLOWER)") {
    val e = intercept[UnsupportedNode](RelationalLowering.lower(lib(edef("L", ListExpr(Seq(ListExpr(Seq(ListExpr(Seq(int("1"))))))))), env))
    assert(e.elmType == "List")
    assert(e.getMessage.contains("define 'L'"))
  }

  test("DATA-PATH-IN-SCHEMA: the lowering fails a path the bound shape lacks, naming it") {
    val status = Query(Seq(QuerySource("O", Retrieve("{http://hl7.org/fhir}Observation", None, None, None, None, None))),
      None, Some(Property(None, Some("O"), "status")))
    val bound = SqlEvalEnv(Context.Unfiltered, Config.defaults,
      data = Some(DataBinding(Some(DataBinding.Rule("env.data")), Map.empty, Map("Observation" ->
        ResourceShape.parse("Observation", "struct<resource:struct<id:string,valueQuantity:struct<value:double>>,patient_id:string>")))))
    val e = intercept[UnsupportedNode](RelationalLowering.lower(lib(edef("S", status)), bound))
    assert(e.getMessage.contains("Observation.status"), e.getMessage)
  }
}
