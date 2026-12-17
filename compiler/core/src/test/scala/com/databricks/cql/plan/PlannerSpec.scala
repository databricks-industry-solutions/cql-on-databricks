package com.databricks.cql.plan

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.Context
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRender}
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-PLAN-DAG: the planner is pure and memoized, plans each IR node once and refuses what it does not plan;
  * PlanEmit writes one view per define. */
@RunWith(classOf[JUnitRunner])
class PlannerSpec extends AnyFunSuite {

  test("an IR node read twice is planned once and is one plan node (ARCH-PLAN-DAG)") {
    val shared = Add(int("1"), int("2"))
    val planner = new Planner(lib(edef("Twice", Multiply(shared, shared))))
    val plan = planner.library
    val Seq(DefinePlan("Twice", Scalar.Op(ScalarOp.Multiply, Seq(a, b), IntegerType))) = plan.defines
    assert(a eq b)
    assert(planner.timesPlanned.values().stream().allMatch(_.intValue == 1))
    assert(planner.timesPlanned.size == 4) // the multiply, the shared add and its two literals
  }

  test("a define read is a define value, and the reader's view joins it flat (ARCH-PLAN-DAG)") {
    val library = lib(edef("A", int("1")), edef("B", Add(ref("A"), int("1"))))
    val plan = Planner.plan(library)
    assert(plan.defines.map(_.name) == Seq("A", "B"))
    assert(plan.defines(1).value == Scalar.Op(ScalarOp.Add,
      Seq(Scalar.DefineValue("A", IntegerType), Scalar.Const(SqlExpr.Lit("1"), IntegerType)), IntegerType))
    val sql = SqlRender.render(PlanEmit.emit(plan, library, SqlEvalEnv(Context.Unfiltered), None).script)
    assert(sql.contains("LEFT OUTER JOIN A AS __d_A USING (__subject_id)"), sql)
  }

  test("a null branch takes the conditional's type (ARCH-TYPE-DIRECTED-LOWER)") {
    val plan = Planner.plan(lib(edef("C", If(bool(true), NullExpr(), int("1")))))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(_, nullBranch, _), IntegerType) = plan.defines.head.value
    assert(nullBranch == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "INT"), IntegerType))
  }

  test("a define of a type it does not lower yet fails, naming the define (EMIT-SQL-LOWERING-KEY)") {
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("L", ListExpr(Seq(int("1")))))))
    assert(e.elmType == "List")
    assert(e.getMessage.contains("define 'L'"))
  }
}
