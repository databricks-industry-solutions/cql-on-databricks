package com.databricks.cql.it

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-GATE-NO-OPTIMIZATIONS: the differential with the optimization list empty (ARCH-OPTIMIZATION-OPTIONAL). Every
  * fixture gives the reference's answers and stays within every limit, as [[SqlDifferentialSpec]] checks them, so each
  * optimization only changes how fast or how large the plan is. It is a second full differential, so it runs only with
  * `-Dcqldatabricks.noOptimizationsGate=true`, in a CI job of its own. */
@RunWith(classOf[JUnitRunner])
final class NoOptimizationsDifferentialSpec extends AnyFunSuite {
  private val gate = sys.props.get("cqldatabricks.noOptimizationsGate").contains("true")

  Corpus.all.foreach { e =>
    test("SQL, no optimizations: " + e.label) {
      if (!gate) cancel("a second full differential: run with -Dcqldatabricks.noOptimizationsGate=true")
      SqlDifferential.run(SparkConnect.session(), e.mk(), optimizations = Set.empty)
    }
  }
}
