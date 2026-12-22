package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** LetQueryInliner (LANG-QUERY): a correlated query over one value, `(e) A return body` inside a query over `C`,
  * becomes `if e is null then null else body[A := e]`. CQL Developer's Guide, Non-Retrieve Queries: "If all the
  * sources of a query evaluate to null, the result is null". */
@RunWith(classOf[JUnitRunner])
class LetQueryInlinerSpec extends AnyFunSuite {

  private val conditions = Retrieve("Condition", None, None, None, None, None)

  /** `[Condition] C return ((C.abatement as dateTime) A return if A is null then 'none' else 'some')`, the source of
    * the inner query read through the outer alias as an alias read, as a fluent function's body is after inlining. */
  private val source: Expr = As(Property(Some(AliasRef("C")), None, "abatement"), "{http://hl7.org/fhir}dateTime", strict = false)
  private val body: Expr = If(IsNull(AliasRef("A")), Literal("{urn:hl7-org:elm-types:r1}String", Some("none")),
    Literal("{urn:hl7-org:elm-types:r1}String", Some("some")))
  private val outer: Query = Query(Seq(QuerySource("C", conditions)), where = None,
    returnExpr = Some(Query(Seq(QuerySource("A", source)), where = None, returnExpr = Some(body))))

  private def returned(out: Library): Expr =
    out.statements.collect { case e: ExpressionDef => e.expression }.head.asInstanceOf[Query].returnExpr.get

  test("a correlated query over one value is null when its source is null, its return clause not run") {
    val out = returned(LetQueryInliner.normalize(lib(edef("D", outer))))
    val substituted = If(IsNull(source), Literal("{urn:hl7-org:elm-types:r1}String", Some("none")),
      Literal("{urn:hl7-org:elm-types:r1}String", Some("some")))
    assert(out == If(IsNull(source), NullExpr(), substituted))
  }

  test("the guarded expression keeps the query's translator type") {
    val inner = outer.returnExpr.get
    inner.elmResultType = Some(TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String"))
    val out = returned(LetQueryInliner.normalize(lib(edef("D", outer))))
    assert(out.elmResultType == inner.elmResultType)
    assert(out.asInstanceOf[If].thenExpr.elmResultType == inner.elmResultType)
  }
}
