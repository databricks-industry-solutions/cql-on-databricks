package com.databricks.cql.passes

import com.databricks.cql.TestFixtures._
import com.databricks.cql.env.Config
import com.databricks.cql.ir._
import com.databricks.cql.translate.CqlToElmCli
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-IR: a node read in several places stays one node through the normalize passes. LetQueryInliner reads the source
  * of a query over one value twice, in its null test and in its return (LANG-QUERY), so a chain of such queries N deep
  * is a graph of about 5N nodes whose tree has about 2^N. FunctionInliner binds each read of an operand to the one
  * argument node (LANG-FUNCTION), so a call chain N deep of a function that reads its operand three times is a graph
  * whose tree has about 3^N. A pass that rewrote each path apart would copy it into the tree. */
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
    val passes: Seq[(String, Library => Library)] = Seq("ConceptResolver" -> ConceptResolver.normalize,
      "PrecisionInResolver" -> PrecisionInResolver.normalize, "ExtensionValueResolver" -> ExtensionValueResolver.normalize,
      "UncertaintyResolver" -> UncertaintyResolver.normalize, "LetQueryInliner" -> LetQueryInliner.normalize,
      "IdentifierRefResolver" -> IdentifierRefResolver.normalize, "CorrelatedSourceFusion" -> CorrelatedSourceFusion.normalize,
      "ChoiceArgumentCast" -> ChoiceArgumentCast.normalize)
    passes.foldLeft(inlined) { case (l, (name, pass)) =>
      val out = pass(l)
      val (d, _) = sizes(out)
      assert(d <= distinct, s"$name copied a node read in several places: $distinct distinct nodes became $d")
      out
    }
  }

  private val callDepth = 6

  /** A fluent function that reads its operand three times, and a parameter and a code, called `callDepth` deep. At 6
    * calls a pass that copied each path fails on the count; much deeper, it would run out of memory first. Every
    * pass after FunctionInliner rewrites this define: ParameterResolver binds the parameter, ConceptResolver the code,
    * PrecisionInResolver the `during day of`, and the others walk every node. */
  private val calls: String = {
    val chain = (1 to callDepth).foldLeft("(C.onset as dateTime)")((s, _) => s"$s.later()")
    s"""library Calls version '1.0.0'
       |using FHIR version '4.0.1'
       |include FHIRHelpers version '4.0.1' called FHIRHelpers
       |codesystem "SNOMED": 'http://snomed.info/sct'
       |code "Active": '55561003' from "SNOMED"
       |parameter "Measurement Period" Interval<DateTime>
       |  default Interval[@2026-01-01T00:00:00.0, @2027-01-01T00:00:00.0)
       |context Patient
       |define fluent function later(d DateTime): if d during day of "Measurement Period" then d + 1 day else d - 1 day
       |define "Deep": [Condition: "Active"] C where C.clinicalStatus ~ "Active" return $chain
       |""".stripMargin
  }

  /** The FHIRHelpers the conformance corpus ships (LANG-FHIRHELPERS-FROM-CONTENT). */
  private lazy val fhirHelpers: String = {
    var dir = java.nio.file.Paths.get("").toAbsolutePath
    while (dir != null && !java.nio.file.Files.isRegularFile(dir.resolve("settings.gradle"))) dir = dir.getParent
    new String(java.nio.file.Files.readAllBytes(dir.resolve("compiler/conformance/src/test/resources/cql/fhir/FHIRHelpers.cql")),
      "UTF-8")
  }

  test("normalize keeps an inlined function's operand one node through every pass (ARCH-IR, LANG-FUNCTION)") {
    val elm = CqlToElmCli.translateText(calls, Seq(fhirHelpers)).elmJson.getOrElse(fail("no ELM"))
    val normalized = Pipeline(Config.resolve(Map("lowering" -> "relational"))).normalize(elm)
    val deep = normalized.copy(statements = normalized.statements.filter {
      case d: ExpressionDef => d.name == "Deep"
      case _                => false
    })
    val (distinct, tree) = sizes(deep)
    var threeToTheDepth = 1L
    (1 to callDepth).foreach(_ => threeToTheDepth *= 3)
    assert(tree > threeToTheDepth, s"the operand is not read three times at each call: $tree tree nodes")
    // Each call adds 8 nodes to a base of 30, so the graph grows linearly with the depth: 78 nodes at 6 calls. A pass
    // that copied each path would build the tree, 152,345 nodes at 6 calls.
    assert(distinct <= 10L * callDepth + 40,
      s"a normalize pass copied a node read in several places: $distinct distinct nodes, $tree tree nodes")
  }
}
