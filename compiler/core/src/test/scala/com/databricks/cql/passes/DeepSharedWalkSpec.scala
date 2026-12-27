package com.databricks.cql.passes

import com.databricks.cql.env.{Config, Context}
import com.databricks.cql.ir.{Expr, ExpressionDef}
import com.databricks.cql.meta.LibraryDescribe
import com.databricks.cql.plan.RelationalLowering
import com.databricks.cql.transpiler.lower.SqlEvalEnv
import com.databricks.cql.translate.CqlToElmCli
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.concurrent.{Await, Future, TimeoutException}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._

/** ARCH-IR: every walk the relational compile and describe run visits a node read in several places once. Once
  * LetQueryInliner inlines a query over one value it reads the source twice, in its null test and in its return
  * (LANG-QUERY). So a define whose queries nest 32 deep over a retrieve and a choice is a graph of a few hundred
  * nodes whose tree has about 2^32. A walk that visits each path apart would not end. */
@RunWith(classOf[JUnitRunner])
class DeepSharedWalkSpec extends AnyFunSuite {

  private val depth = 32

  private val cql: String = {
    val chain = (1 to depth).foldLeft("C.abated()")((s, k) => s"($s) A$k return A$k + 1 day")
    s"""library Deep version '1.0.0'
       |using FHIR version '4.0.1'
       |include FHIRHelpers version '4.0.1' called FHIRHelpers
       |context Patient
       |define fluent function abated(C Condition): C.abatement as dateTime
       |define "Deep": [Condition] C return ($chain)
       |""".stripMargin
  }

  /** The FHIRHelpers the conformance corpus ships (LANG-FHIRHELPERS-FROM-CONTENT). */
  private lazy val fhirHelpers: String = {
    var dir = java.nio.file.Paths.get("").toAbsolutePath
    while (dir != null && !java.nio.file.Files.isRegularFile(dir.resolve("settings.gradle"))) dir = dir.getParent
    new String(java.nio.file.Files.readAllBytes(dir.resolve("compiler/conformance/src/test/resources/cql/fhir/FHIRHelpers.cql")),
      "UTF-8")
  }

  /** `f`, which must end within 30 s. */
  private def within[A](what: String)(f: => A): A =
    try Await.result(Future(f), 30.seconds)
    catch { case _: TimeoutException => fail(s"$what did not end within 30 s: a walk visits a shared node once per path") }

  test("a define 32 queries deep over a retrieve and a choice compiles and describes (ARCH-IR)") {
    val elm = CqlToElmCli.translateText(cql, Seq(fhirHelpers)).elmJson.getOrElse(fail("no ELM"))
    val overrides = Map.empty[String, String]
    val config = Config.resolve(overrides)
    val lib = within("normalize")(Pipeline(config).normalize(elm))
    // The define is the shape the test is for: few nodes, and a tree of more than 2^32.
    val seen = new java.util.IdentityHashMap[Expr, java.lang.Long]()
    def tree(x: Expr): Long = Option(seen.get(x)).map(_.longValue).getOrElse {
      val n = 1L + x.children.collect { case c: Expr => tree(c) }.sum
      seen.put(x, n); n
    }
    val deep = lib.statements.collectFirst { case d: ExpressionDef if d.name == "Deep" => d.expression }.getOrElse(fail("no Deep"))
    assert(tree(deep) > (1L << depth) && seen.size < 50 * depth, s"${seen.size} distinct nodes, ${tree(deep)} tree nodes")
    val lowered = within("compile")(RelationalLowering.lower(Optimize.run(lib, config), SqlEvalEnv(Context.Patient, config).describing))
    assert(lowered.names.contains("Deep"), lowered.names)
    val graph = within("describe")(LibraryDescribe.describe(elm, Context.Patient, overrides))
    assert(graph.retrieveTypes.contains("Condition"), graph.retrieveTypes)
  }
}
