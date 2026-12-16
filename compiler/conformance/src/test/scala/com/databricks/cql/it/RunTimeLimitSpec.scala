package com.databricks.cql.it

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-RUN-TIME-LIMIT: a statement over the limit is cancelled, the cancellation is confirmed, it fails as a limit
  * hit, and the server still answers afterwards. Runs on the local Connect server, with the limit lowered for the
  * test only: the limit may be lowered, never raised. */
@RunWith(classOf[JUnitRunner])
final class RunTimeLimitSpec extends AnyFunSuite {

  /** A statement that runs for hours on a laptop: Spark checks for a kill between batches of a range scan. */
  private val Slow = "SELECT sum(id % 7) FROM range(0, 100000000000000, 1, 4)"

  test("a statement over the limit is cancelled, confirmed and reported, and the server still answers (CONF-RUN-TIME-LIMIT)") {
    val spark = SparkConnect.session()
    val t0 = System.nanoTime()
    val e = intercept[RunTimeLimit.Exceeded] {
      RunTimeLimit.bounded(spark, "the slow statement", limit = 5000L)(spark.sql(Slow).collect())
    }
    val ms = (System.nanoTime() - t0) / 1000000L
    assert(e.what == "the slow statement")
    assert(e.limit == 5000L && e.elapsedMs >= 5000L)
    assert(ms < 65000L, s"the cancellation took $ms ms to return")
    assert(e.confirmed.contains("operations "), s"no Spark operation was interrupted: ${e.confirmed}")
    assert(e.getMessage.contains("CONF-RUN-TIME-LIMIT") && e.getMessage.contains("Do not raise the limit"))
    assert(!Thread.currentThread().isInterrupted, "the interrupt flag leaked to the next statement")
    assert(spark.range(0, 3).count() == 3L, "the server did not answer after the cancellation")
  }

  test("a block within the limit returns its value (CONF-RUN-TIME-LIMIT)") {
    val spark = SparkConnect.session()
    assert(RunTimeLimit.run(spark, "a short run")(spark.range(0, 10).count()) == 10L)
  }

  test("a block that returns after the limit still fails as a limit hit (CONF-RUN-TIME-LIMIT)") {
    val spark = SparkConnect.session()
    val e = intercept[RunTimeLimit.Exceeded] {
      RunTimeLimit.bounded(spark, "a block that ignores the interrupt", limit = 200L) {
        val until = System.nanoTime() + 1000L * 1000000L
        while (System.nanoTime() < until) () // busy, not interruptible
        42
      }
    }
    assert(e.confirmed.contains("returned after the limit"))
  }

  test("a step with no Spark returns its value within the limit and fails as a limit hit past it (CONF-RUN-TIME-LIMIT)") {
    assert(RunTimeLimit.withinJvm("a quick step", limit = 5000L)(21 * 2) == 42)
    val e = intercept[RunTimeLimit.Exceeded] {
      RunTimeLimit.withinJvm("a slow step", limit = 200L) { Thread.sleep(10000L); 0 }
    }
    assert(e.what == "a slow step" && e.elapsedMs < 5000L, s"returned after ${e.elapsedMs} ms")
    assert(intercept[IllegalStateException](RunTimeLimit.withinJvm("a failing step")(throw new IllegalStateException("x")))
      .getMessage == "x")
  }

  test("the limit can be lowered but never raised (CONF-RUN-TIME-LIMIT)") {
    def withProp[T](v: String)(f: => T): T = {
      val old = sys.props.get("cqldatabricks.runTimeLimitMs")
      sys.props("cqldatabricks.runTimeLimitMs") = v
      try f finally old match {
        case Some(o) => sys.props("cqldatabricks.runTimeLimitMs") = o
        case None    => sys.props.remove("cqldatabricks.runTimeLimitMs"); ()
      }
    }
    assert(RunTimeLimit.MaxMs == 300000L)
    assert(withProp("1000")(RunTimeLimit.limitMs) == 1000L)
    assert(withProp("3600000")(RunTimeLimit.limitMs) == RunTimeLimit.MaxMs)
    assert(withProp("nonsense")(RunTimeLimit.limitMs) == RunTimeLimit.MaxMs)
  }
}
