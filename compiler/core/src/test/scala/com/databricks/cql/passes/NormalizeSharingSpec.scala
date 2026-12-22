package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-IR: a node read in several places stays one node through the normalize passes. LetQueryInliner reads the source
  * of a query over one value twice, in its null test and in its return (LANG-QUERY), so a chain of such queries N deep
  * is a graph of about 5N nodes whose tree has about 2^N. A pass that rewrote each path apart would copy it into the
  * tree. */
@RunWith(classOf[JUnitRunner])
class NormalizeSharingSpec extends AnyFunSuite {

  private val depth = 16

  /** `[Condition] C return ((...((C.abatement as dateTime) A1 return A1)...) A16 return A16)`. */
  private val chain: Library = {
    val conditions = Retrieve("Condition", None, None, None, None, None)
    val source: Expr = As(Property(Some(AliasRef("C")), None, "abatement"), "{http://hl7.org/fhir}dateTime", strict = false)
    val nested = (1 to depth).foldLeft(source)((s, k) =>
      Query(Seq(QuerySource(s"A$k", s)), where = None, returnExpr = Some(AliasRef(s"A$k"))))
    lib(edef("D", Query(Seq(QuerySource("C", conditions)), where = None, returnExpr = Some(nested))))
  }

  /** The distinct nodes of `l`'s defines and the nodes of their trees. */
  private def sizes(l: Library): (Long, Long) = {
    val seen = new java.util.IdentityHashMap[Expr, java.lang.Long]()
    def tree(x: Expr): Long = Option(seen.get(x)).map(_.longValue).getOrElse {
      val n = 1L + x.children.collect { case c: Expr => tree(c) }.sum
      seen.put(x, n); n
    }
    val t = l.statements.collect { case e: ExpressionDef => tree(e.expression) }.sum
    (seen.size.toLong, t)
  }

  test("the passes after LetQueryInliner keep a twice-read source one node (ARCH-IR, LANG-QUERY)") {
    val inlined = LetQueryInliner.normalize(chain)
    val (distinct, tree) = sizes(inlined)
    assert(tree > (1L << depth), s"the chain is not read twice at each level: $tree tree nodes")
    assert(distinct <= 5L * depth + 10, s"LetQueryInliner copied the source: $distinct distinct nodes")
    val passes: Seq[(String, Library => Library)] = Seq("IdentifierRefResolver" -> IdentifierRefResolver.normalize,
      "CorrelatedSourceFusion" -> CorrelatedSourceFusion.normalize, "ChoiceArgumentCast" -> ChoiceArgumentCast.normalize)
    passes.foldLeft(inlined) { case (l, (name, pass)) =>
      val out = pass(l)
      val (d, _) = sizes(out)
      assert(d <= distinct, s"$name copied a node read in several places: $distinct distinct nodes became $d")
      out
    }
  }
}
