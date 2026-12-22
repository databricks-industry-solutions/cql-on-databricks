package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CorrelatedSourceFusion (LANG-QUERY): `(Q A where p) L where r` over a CORRELATED filter query fuses to
  * `Q L where p[A := L] and r`; an uncorrelated or non-filter inner query is left untouched. */
@RunWith(classOf[JUnitRunner])
class CorrelatedSourceFusionSpec extends AnyFunSuite {

  private val conditions = Retrieve("Condition", None, None, None, None, None)
  private val encounters = Retrieve("Encounter", None, None, None, None, None)
  private def prop(alias: String, path: String): Expr = Property(None, Some(alias), path)

  /** `[Encounter] Visit where exists (<source> Linked where Linked.clinicalStatus is not null)`. */
  private def outer(source: Expr): Query =
    Query(Seq(QuerySource("Visit", encounters)),
      where = Some(Exists(Query(Seq(QuerySource("Linked", source)),
        where = Some(Not(IsNull(prop("Linked", "clinicalStatus")))), returnExpr = None))),
      returnExpr = None)

  private def innerOf(out: Library): Query =
    out.collect { case e: Exists => e.operand }.head.asInstanceOf[Query]

  test("a correlated filter source fuses into one query, its alias renamed to the outer one") {
    val correlated = Query(Seq(QuerySource("C", conditions)),
      where = Some(EndsWith(prop("C", "encounter"), prop("Visit", "id"))), returnExpr = None)
    val fused = innerOf(CorrelatedSourceFusion.normalize(lib(edef("D", outer(correlated)))))

    assert(fused.sources == Seq(QuerySource("Linked", conditions)))
    assert(fused.where.contains(And(
      EndsWith(prop("Linked", "encounter"), prop("Visit", "id")),
      Not(IsNull(prop("Linked", "clinicalStatus"))))))
  }

  test("a rebuilt query and a renamed alias read keep the translator's result type (ARCH-TYPE-DIRECTED-LOWER)") {
    val read = prop("C", "encounter")
    read.elmResultType = Some(TypeSpecifier.Named("{http://hl7.org/fhir}Reference"))
    val correlated = Query(Seq(QuerySource("C", conditions)), where = Some(EndsWith(read, prop("Visit", "id"))), returnExpr = None)
    val top = outer(correlated)
    top.elmResultType = Some(TypeSpecifier.ListOf(TypeSpecifier.Named("{http://hl7.org/fhir}Encounter")))
    val out = CorrelatedSourceFusion.normalize(lib(edef("D", top)))
    val rebuilt = out.statements.collect { case e: ExpressionDef => e.expression }.head
    assert(rebuilt.elmResultType == top.elmResultType)
    val renamed = innerOf(out).collect { case p @ Property(None, Some("Linked"), "encounter") => p }.head
    assert(renamed.elmResultType == read.elmResultType)
  }

  test("a correlated filter source whose alias is the outer alias fuses, the rename a no-op") {
    val sameAlias = Query(Seq(QuerySource("Linked", conditions)),
      where = Some(EndsWith(prop("Linked", "encounter"), prop("Visit", "id"))), returnExpr = None)
    val fused = innerOf(CorrelatedSourceFusion.normalize(lib(edef("D", outer(sameAlias)))))

    assert(fused.sources == Seq(QuerySource("Linked", conditions)))
    assert(fused.where.contains(And(
      EndsWith(prop("Linked", "encounter"), prop("Visit", "id")),
      Not(IsNull(prop("Linked", "clinicalStatus"))))))
  }

  test("an uncorrelated filter source is left untouched") {
    val uncorrelated = Query(Seq(QuerySource("C", conditions)),
      where = Some(Not(IsNull(prop("C", "onset")))), returnExpr = None)
    val input = lib(edef("D", outer(uncorrelated)))
    assert(CorrelatedSourceFusion.normalize(input) == input)
  }

  test("a correlated source with a return is not a filter and is left untouched") {
    val returning = Query(Seq(QuerySource("C", conditions)),
      where = Some(EndsWith(prop("C", "encounter"), prop("Visit", "id"))), returnExpr = Some(prop("C", "code")))
    val input = lib(edef("D", outer(returning)))
    assert(CorrelatedSourceFusion.normalize(input) == input)
  }
}
