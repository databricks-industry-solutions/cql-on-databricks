package com.databricks.cql.it

import com.databricks.cql.ir.{ExpressionDef, Library, UnknownExpr}
import com.databricks.cql.load.ElmCodec
import com.databricks.cql.passes.{LibraryLinker, Pipeline}
import com.databricks.cql.service.CompileService
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Hermetic (no Spark) gate for the multi-library link + prune step every multi-library measure needs
  * (CONF-GATE-MEASURE): for EVERY corpus measure ([[Corpus.linkMeasures]]), load its translated ELM
  * closure, flatten it to one self-contained library, prune to its population-root slice, bind the
  * measurement period, and normalize. A node the engine does not model would trip the Normalize kernel-node verifier here
  * (loud, never a silent mislowering, CORE-NO-SILENT-MISLOWER) — so this is the per-node backstop
  * for the slice, and it runs offline in CI. */
@RunWith(classOf[JUnitRunner])
final class MeasureLinkSpec extends AnyFunSuite {

  private def load(name: String): Library = ElmCodec.loadString(Paths.read(Paths.elm(name)))

  Corpus.linkMeasures.foreach { md =>
    val measure = md.library
    val roots = md.roots

    test(s"$measure links + prunes to its population-root slice") {
      val root = load(measure)
      val deps = md.deps.map(d => load(d)).map(l => l.id -> l).toMap
      val pruned = LibraryLinker.prune(LibraryLinker.link(root, deps), roots)

      // The slice must be self-contained: every population root and its transitive defines present.
      roots.foreach { r =>
        assert(pruned.statements.exists { case e: ExpressionDef => e.name == r; case _ => false },
          s"[$measure] pruned library is missing population define '$r'")
      }
    }

    test(s"$measure population-root slice normalizes to fully-modeled kernel IR") {
      val root = load(measure)
      val deps = md.deps.map(d => load(d)).map(l => l.id -> l).toMap
      val pruned = LibraryLinker.prune(LibraryLinker.link(root, deps), roots)

      val normalized = Pipeline().normalize(CompileService.applyParameterOverrides(pruned,
        Map("Measurement Period" -> md.measurementPeriod)))
      val unknowns = normalized.collect { case u: UnknownExpr => u.elmType }.distinct
      assert(unknowns.isEmpty, s"unmodeled nodes in $measure population slice: ${unknowns.mkString(", ")}")
    }
  }

  test("pruning keeps every overload a kept define calls, and the function only one overload calls (BUILD-COMPILE-LINK)") {
    // fhir/FhirOverloadPruneLib.cql: `began(Encounter)` calls `startOf`; `began(ConditionProblemsHealthConcerns)` is
    // declared after it and calls nothing. The root calls both overloads.
    val root = load("FhirOverloadPrune")
    val pruned = LibraryLinker.prune(LibraryLinker.link(root, Map("FhirOverloadPruneLib" -> load("FhirOverloadPruneLib"))),
      Set("Visits Begun In Period", "Problems Begun In Period"))
    val functions = pruned.statements.collect { case f: com.databricks.cql.ir.FunctionDef => f.name }
    assert(functions.count(_ == "FhirOverloadPruneLib.began") == 2, functions)
    assert(functions.contains("FhirOverloadPruneLib.startOf"), functions)
    Pipeline().normalize(pruned) // inlines every call: none is unresolved
  }

  test("pruning to one define keeps only the overload it calls (BUILD-COMPILE-LINK)") {
    val root = load("FhirOverloadPrune")
    val pruned = LibraryLinker.prune(LibraryLinker.link(root, Map("FhirOverloadPruneLib" -> load("FhirOverloadPruneLib"))),
      Set("Problems Begun In Period"))
    val functions = pruned.statements.collect { case f: com.databricks.cql.ir.FunctionDef => f.name }
    assert(functions == Seq("FhirOverloadPruneLib.began"), functions)
  }
}
