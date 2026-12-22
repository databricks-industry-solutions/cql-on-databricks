package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** FunctionInliner (LANG-FUNCTION, ARCH-TYPE-DIRECTED-LOWER): a body's translator type that holds a choice derived
  * from a choice-typed operand is not kept once an argument of one member replaces that operand. */
@RunWith(classOf[JUnitRunner])
class FunctionInlinerSpec extends AnyFunSuite {

  private val dateTime = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}DateTime")
  private val quantity = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Quantity")
  private val choiceOfIntervals = TypeSpecifier.ChoiceOf(Seq(TypeSpecifier.IntervalOf(dateTime), TypeSpecifier.IntervalOf(quantity)))

  /** `define function Low(value Choice<Interval<DateTime>, Interval<Quantity>>): value.low`, typed as the translator
    * types it, and a define calling it with `arg`. */
  private def library(arg: Expr): Library = {
    val operand = OperandRef("value"); operand.elmResultType = Some(choiceOfIntervals)
    val low = Property(Some(operand), None, "low"); low.elmResultType = Some(TypeSpecifier.ChoiceOf(Seq(dateTime, quantity)))
    val fn = FunctionDef("Low", Some("Patient"), Seq(OperandDef("value", Some(choiceOfIntervals))), low, fluent = false,
      external = false)
    lib(fn, edef("D", FunctionRef("Low", None, Seq(arg))))
  }

  private def inlined(l: Library): Expr = FunctionInliner.normalize(l).statements.collect { case e: ExpressionDef => e.expression }.head

  test("a bound read of a choice operand bound to one member keeps no choice translator type") {
    val arg = IntervalExpr(Some(Literal("{urn:hl7-org:elm-types:r1}DateTime", Some("2026-01-01T00:00:00"))), None, true, true)
    arg.elmResultType = Some(TypeSpecifier.IntervalOf(dateTime))
    val out = inlined(library(arg))
    assert(out == Property(Some(arg), None, "low"))
    assert(out.elmResultType.isEmpty, out.elmResultType)
  }

  test("a bound read of a choice operand bound to a value of the choice's type keeps its translator type") {
    val arg = AliasRef("V"); arg.elmResultType = Some(choiceOfIntervals)
    val out = inlined(library(arg))
    assert(out.elmResultType.contains(TypeSpecifier.ChoiceOf(Seq(dateTime, quantity))), out.elmResultType)
  }
}
