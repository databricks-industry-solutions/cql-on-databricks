package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ChoiceArgumentCast (LANG-CHOICE): `Is(As(x, choice), T)` and `As(As(x, choice), T)` lose the choice cast when `T` is
  * a member of the choice; any other choice cast is left as it is. */
@RunWith(classOf[JUnitRunner])
class ChoiceArgumentCastSpec extends AnyFunSuite {

  private val dt = "{urn:hl7-org:elm-types:r1}DateTime"
  private val ivDt = s"Interval<$dt>"
  private val members = Seq(dt, ivDt)
  private val performed: Expr = FunctionRef("ToValue", Some("FHIRHelpers"), Seq(Property(None, Some("P"), "performed")))
  private val asChoice: Expr = As(performed, "", strict = false, choiceTypes = members)

  private def out(e: Expr): Expr =
    ChoiceArgumentCast.normalize(lib(edef("D", e))).statements.collectFirst { case d: ExpressionDef => d.expression }.get

  test("an is-test of a member type drops the choice cast") {
    assert(out(Is(asChoice, dt)) == Is(performed, dt))
  }

  test("a cast to a member type drops the choice cast") {
    assert(out(As(asChoice, ivDt, strict = false)) == As(performed, ivDt, strict = false))
  }

  test("a test of a type outside the choice keeps it") {
    val quantity = "{urn:hl7-org:elm-types:r1}Quantity"
    assert(out(Is(asChoice, quantity)) == Is(asChoice, quantity))
  }

  test("the choice value itself keeps its cast") {
    assert(out(asChoice) == asChoice)
  }
}
