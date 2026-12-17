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

  /** The value of a define planned as one value per subject. */
  private implicit class ValueOf(d: DefinePlan) { def value: Scalar = d.asInstanceOf[ValueDefine].value }

  test("an IR node read twice is planned once and is one plan node (ARCH-PLAN-DAG)") {
    val shared = Add(int("1"), int("2"))
    val planner = new Planner(lib(edef("Twice", Multiply(shared, shared))))
    val plan = planner.library
    val Seq(ValueDefine("Twice", Scalar.Op(ScalarOp.Multiply, Seq(a, b), IntegerType))) = plan.defines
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
    assert(sql.replaceAll("\\s+", " ").contains(
      "LEFT OUTER JOIN ( SELECT __subject_id, __val AS __d_A FROM A ) AS __j_A USING (__subject_id)"), sql)
    assert(sql.contains("(__d_A + 1) AS __val"), sql)
  }

  test("a null branch takes the conditional's type (ARCH-TYPE-DIRECTED-LOWER)") {
    val plan = Planner.plan(lib(edef("C", If(bool(true), NullExpr(), int("1")))))
    val Scalar.Op(ScalarOp.CaseWhen, Seq(_, nullBranch, _), IntegerType) = plan.defines.head.value
    assert(nullBranch == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "INT"), IntegerType))
  }

  test("a define of a type it does not lower yet fails, naming the define (EMIT-SQL-LOWERING-KEY)") {
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("L", ListExpr(Seq(ListExpr(Seq(int("1")))))))))
    assert(e.elmType == "List")
    assert(e.getMessage.contains("define 'L'"))
  }

  private def text(v: String): Literal = Literal("{urn:hl7-org:elm-types:r1}String", Some(v))

  test("the string operators plan over String operands, and a null operand takes the type (LANG-STRING)") {
    val plan = Planner.plan(lib(
      edef("U", Upper(text("a"))),
      edef("N", Length(As(NullExpr(), "{urn:hl7-org:elm-types:r1}String", false, Nil))),
      edef("S", StartsWith(text("ab"), NullExpr()))))
    val byName = plan.defines.map(d => d.name -> d.value).toMap
    assert(Seq("U", "N", "S").map(byName(_).tpe) == Seq(StringType, IntegerType, BooleanType))
    val Scalar.Op(ScalarOp.StartsWith, Seq(_, nullPrefix), _) = byName("S")
    assert(nullPrefix == Scalar.Const(SqlExpr.Cast(SqlExpr.Null, "STRING"), StringType))
  }

  test("a value Substring reads several times is one column, one level below its reader (ARCH-PLAN-DAG)") {
    val library = lib(edef("S", Substring(text("id-123"), Add(PositionOf(text("-"), text("id-123")), int("1")), None)))
    val sql = SqlRender.render(PlanEmit.emit(Planner.plan(library), library, SqlEvalEnv(Context.Unfiltered), None).script)
    // Level 1 binds PositionOf's instr and Substring's bytes. Level 2 binds the count of the bytes and the start,
    // which reads the instr. A literal string is not bound.
    assert("encode\\('id-123'".r.findAllMatchIn(sql).size == 1, sql)
    assert(sql.contains("AS __l2"), sql)
    assert(!sql.contains("__l3"), sql)
  }

  test("Floor gives an Integer, and a Round precision that is not a literal fails, naming it (EMIT-SQL-LOWERING-KEY)") {
    val dec = Literal("{urn:hl7-org:elm-types:r1}Decimal", Some("1.5"))
    assert(Planner.plan(lib(edef("F", Floor(dec)))).defines.head.value.tpe == IntegerType)
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("R", Round(dec, Some(Add(int("1"), int("1"))))))))
    assert(e.getMessage.contains("Round precision"))
  }

  test("a query over a list is a relation, and a list define's value is its rows nested (ARCH-PLAN-DAG, LANG-QUERY)") {
    val q = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"), int("2"))))), where = Some(Greater(AliasRef("X"), int("1"))),
      returnExpr = Some(Add(AliasRef("X"), int("1"))), returnDistinct = true)
    val plan = Planner.plan(lib(edef("Q", q), edef("N", Count(ref("Q")))))
    val byName = plan.defines.map(d => d.name -> d.value).toMap
    val Scalar.Reduce(Reduction.Nest, Rel.Distinct(Rel.Map(Rel.Filter(Rel.Unnest(_: Scalar.MakeList, IntegerType), "X", _),
      "X", _, IntegerType)), Nil, ListType(IntegerType)) = byName("Q")
    val Scalar.Reduce(Reduction.Count, Rel.Unnest(Scalar.DefineValue("Q", _), _), Nil, IntegerType) = byName("N")
  }

  test("a list that reads an enclosing query's binder fails, naming it (EMIT-SQL-LOWERING-KEY)") {
    val inner = Query(Seq(QuerySource("Y", ListExpr(Seq(int("3"))))), where = Some(Equal(AliasRef("Y"), AliasRef("X"))),
      returnExpr = None)
    val outer = Query(Seq(QuerySource("X", ListExpr(Seq(int("1"))))), where = Some(Exists(inner)), returnExpr = None)
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("C", outer))))
    assert(e.getMessage.contains("enclosing query's X"), e.getMessage)
  }

  private def retrieve(t: String, dateRange: Option[Expr] = None): Retrieve =
    Retrieve(s"{http://hl7.org/fhir}$t", None, None, None, None, dateRange)

  test("a retrieve is a scan, and a list of resources is stored as its rows (DATA-RETRIEVER, ARCH-PLAN-DAG)") {
    val plan = Planner.plan(lib(edef("Encounters", retrieve("Encounter")), edef("Any", Exists(ref("Encounters")))))
    val byName = plan.defines.map(d => d.name -> d).toMap
    val RowsDefine("Encounters", Rel.Scan(_, _)) = byName("Encounters")
    val ValueDefine("Any", Scalar.Reduce(Reduction.Exists, Rel.Rows("Encounters", _), Nil, BooleanType)) = byName("Any")
  }

  test("a retrieve with a date filter fails, naming it (EMIT-SQL-LOWERING-KEY)") {
    val e = intercept[UnsupportedNode](Planner.plan(lib(edef("E", Exists(retrieve("Encounter", Some(NullExpr())))))))
    assert(e.getMessage.contains("a retrieve with a date filter"), e.getMessage)
  }
}
