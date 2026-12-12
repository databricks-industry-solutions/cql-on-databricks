package com.databricks.cql.it

import org.junit.runner.RunWith
import org.scalatest.exceptions.TestFailedException
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-PERF-STATEMENT-LIMIT: a statement that runs longer than `-Dcqldatabricks.maxStatementMs` fails the run and
  * names itself; one within the limit runs. Skips cleanly when no server is reachable. */
@RunWith(classOf[JUnitRunner])
final class StatementLimitSpec extends AnyFunSuite {

  private def withLimit[T](ms: String)(body: => T): T = {
    val key = "cqldatabricks.maxStatementMs"; val prev = sys.props.get(key)
    sys.props(key) = ms
    try body finally prev match { case Some(v) => sys.props(key) = v; case None => sys.props.remove(key) }
  }

  test("a statement within the limit runs (CONF-PERF-STATEMENT-LIMIT)") {
    val spark = SparkConnect.session()
    withLimit("60000")(SqlDifferential.execWithinLimit(spark, "Lib", "__limit_ok", "SELECT 1"))
  }

  test("a statement over the limit fails, naming the statement (CONF-PERF-STATEMENT-LIMIT)") {
    val spark = SparkConnect.session()
    val e = intercept[TestFailedException] {
      withLimit("-1")(SqlDifferential.execWithinLimit(spark, "Lib", "__limit_slow", "SELECT 1"))
    }
    assert(e.getMessage.contains("statement '__limit_slow'") && e.getMessage.contains("CONF-PERF-STATEMENT-LIMIT"))
  }
}
