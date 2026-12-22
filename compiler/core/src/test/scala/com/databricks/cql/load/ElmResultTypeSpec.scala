package com.databricks.cql.load

import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.translate.CqlToElmCli
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-TYPE-DIRECTED-LOWER: Load keeps the translator's result type on each expression, a rebuild with new children
  * keeps it, a node a pass builds has none, and the type takes no part in equality. */
@RunWith(classOf[JUnitRunner])
final class ElmResultTypeSpec extends AnyFunSuite {

  private def define(cql: String, name: String): Expr = {
    val elm = CqlToElmCli.translateText(s"library T version '1.0.0'\n\n$cql\n").elmJson.getOrElse(fail("no ELM"))
    ElmCodec.loadString(elm).statements.collectFirst { case d: ExpressionDef if d.name == name => d.expression }
      .getOrElse(fail(s"no define $name"))
  }

  test("Load keeps the translator's result type of each expression (ARCH-TYPE-DIRECTED-LOWER)") {
    val add = define("define X: 1 + 2.5", "X")
    assert(add.elmResultType.map(CqlType.of).contains(DecimalType), s"got ${add.elmResultType}")
    val list = define("define L: { Interval[1, 2] }", "L")
    assert(list.elmResultType.map(CqlType.of).contains(ListType(IntervalType(IntegerType))), s"got ${list.elmResultType}")
  }

  test("a rebuild with new children keeps the type, a new node has none, and equality ignores it (ARCH-TYPE-DIRECTED-LOWER)") {
    val add = define("define X: 1 + 2.5", "X")
    val rebuilt = add.transformUp { case Literal(t, Some("1")) => Literal(t, Some("7")) }.asInstanceOf[Expr]
    assert(!(rebuilt eq add), "the rewrite should rebuild the node")
    assert(rebuilt.elmResultType == add.elmResultType)
    val built = add.transformDown { case a: Add => Subtract(a.left, a.right) }.asInstanceOf[Expr]
    assert(built.elmResultType.isEmpty, "a node a pass builds has no translator type")
    val twin = define("define X: 1 + 2.5", "X")
    twin.elmResultType = None
    assert(twin == add, "the type takes no part in equality")
  }

  test("Load keeps an interval or list parameter's declared type, which has no name of its own (LANG-PARAMETER)") {
    val elm = CqlToElmCli.translateText("library T version '1.0.0'\n\nparameter P Interval<DateTime>\nparameter Q List<Integer>\n")
      .elmJson.getOrElse(fail("no ELM"))
    val types = ElmCodec.loadString(elm).parameters.map(p => p.name -> p.parameterTypeName.map(CqlType.parse)).toMap
    assert(types == Map("P" -> Some(IntervalType(DateTimeType(None))), "Q" -> Some(ListType(IntegerType))), types)
  }
}
