package com.databricks.cql.it

import com.databricks.cql.env.Config
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-GATE-NO-OPTIMIZATIONS: the differential under the relational lowering with the optimization list empty
  * (ARCH-OPTIMIZATION-OPTIONAL). Every fixture gives the reference's answers and stays within every limit, as
  * [[SqlDifferentialSpec]] checks them, so each optimization only changes how fast or how large the plan is. It is a
  * second full differential, so it runs only with `-Dcqldatabricks.noOptimizationsGate=true`, in a CI job of its own.
  * It cancels under the array lowering, which has no optimization list. */
@RunWith(classOf[JUnitRunner])
final class NoOptimizationsDifferentialSpec extends AnyFunSuite {
  private val gate = sys.props.get("cqldatabricks.noOptimizationsGate").contains("true")

  Corpus.all.foreach { e =>
    test("SQL, no optimizations: " + e.label) {
      if (!gate) cancel("a second full differential: run with -Dcqldatabricks.noOptimizationsGate=true")
      if (Differential.harnessDefaults.lowering != Config.Lowering.Relational)
        cancel("the optimization list is the relational lowering's")
      val c = e.mk()
      val run = () => SqlDifferential.run(SparkConnect.session(), c, optimizations = Set.empty)
      c.knownFailure.filter(_.lowering == Config.Lowering.Relational) match {
        case Some(k) => k.check(c.library)(run())
        case None    => Ratchet.check(s"no-optimizations:${c.library}")(run())
      }
    }
  }
}
