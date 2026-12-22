package com.databricks.cql.it

import org.apache.spark.sql.SparkSession
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.collection.mutable

/** OPT-IN measurement of what SQL shapes cost Spark's analyzer and optimizer per level, on the conformance server, so
  * the analyzer bound (CONF-GATE-STRUCTURE) and the growth families (CONF-GATE-GROWTH) rest on this repository's own
  * numbers. Each shape is synthetic SQL of N levels over a small `range()` view. For each N it records:
  *   - the analysis time, and the least `spark.sql.analyzer.maxIterations` that still analyses it, found by search;
  *   - the optimized plan's length and the time `EXPLAIN EXTENDED` takes.
  * A shape stops at the first N that reaches the run limit (CONF-RUN-TIME-LIMIT), whose N is its result. It also
  * times three ways to reduce a list a row holds, over 2,000,000 rows, and checks whether `date_trunc` on a
  * `TIMESTAMP_NTZ` reads the session time zone. Everything goes to `build/spark-shapes.txt`. Skips unless
  * `-Dcqldatabricks.sparkShapes=true`. */
@RunWith(classOf[JUnitRunner])
final class SparkShapesSpec extends AnyFunSuite {

  private val enabled = sys.props.get("cqldatabricks.sparkShapes").contains("true")
  private val out = new java.io.File("build", "spark-shapes.txt")
  private val Key = "spark.sql.analyzer.maxIterations"
  private val Ns = Seq(1, 2, 4, 8, 16, 32, 64, 128, 200)

  /** Each step's limit. A shape stops at its first N that reaches it, or whose plan grows more than tenfold over the
    * N before, so an exploding shape costs seconds, not the run limit. */
  private val StepMs = 20000L

  /** `-Dcqldatabricks.sparkShapesOnly=a,b` measures only the named shapes. */
  private val only = sys.props.get("cqldatabricks.sparkShapesOnly").map(_.split(",").map(_.trim).toSet)

  private def line(s: String): Unit = {
    info(s); Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, true); try w.write(s + "\n") finally w.close()
  }

  private def messages(e: Throwable): String =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).map(x => String.valueOf(x.getMessage)).mkString(" | ")

  /** Whether `sql` analyses within `bound` iterations, and how long it took. */
  private def analyses(spark: SparkSession, sql: String, bound: Int): (Boolean, Long) = {
    spark.conf.set(Key, bound.toString)
    val t0 = System.nanoTime()
    val ok = try { RunTimeLimit.bounded(spark, s"analysis at bound $bound", StepMs)(spark.sql(sql).schema); true }
             catch { case e: RunTimeLimit.Exceeded => throw e
                     case e: Throwable if messages(e).contains("Max iterations") => false }
             finally spark.conf.unset(Key)
    (ok, (System.nanoTime() - t0) / 1000000L)
  }

  /** The least analyzer bound under which `sql` analyses, or none above `cap`. */
  private def leastBound(spark: SparkSession, sql: String, cap: Int): Option[Int] =
    if (!analyses(spark, sql, cap)._1) None
    else {
      var (lo, hi) = (1, cap) // hi analyses, lo - 1 does not
      while (lo < hi) { val mid = (lo + hi) / 2; if (analyses(spark, sql, mid)._1) hi = mid else lo = mid + 1 }
      Some(hi)
    }

  /** The optimized plan's length and the time to plan it. */
  private def planned(spark: SparkSession, sql: String): (Int, Long) = {
    val t0 = System.nanoTime()
    val text = RunTimeLimit.bounded(spark, "EXPLAIN EXTENDED", StepMs)(
      spark.sql(s"EXPLAIN EXTENDED $sql").collect().map(_.getString(0)).mkString("\n"))
    val opt = text.split("== Optimized Logical Plan ==").lift(1).map(_.split("== Physical Plan ==").head).getOrElse(text)
    (opt.length, (System.nanoTime() - t0) / 1000000L)
  }

  private val shapes: Seq[(String, Int => String)] = {
    val base = "shape_base"
    def nested(n: Int, inner: String, level: String => String): String =
      (1 to n).foldLeft(inner)((acc, _) => level(acc))
    // A value read three times by the next level, the shape that copies through a pushed predicate.
    def shared(n: Int): String = nested(n, s"SELECT id, a AS v FROM $base",
      s => s"SELECT id, CASE WHEN v > 500 THEN v - 500 ELSE v + 1 END AS v FROM ($s)")
    Seq(
      "nested-projection" -> (n => nested(n, s"SELECT a AS c FROM $base", s => s"SELECT c + 1 AS c FROM ($s)")),
      "transform-chain" -> (n => s"SELECT ${nested(n, "array(a)", s => s"transform($s, x -> x + 1)")} AS c FROM $base"),
      "nested-lambda" -> (n => {
        def body(k: Int): String = if (k > n) (0 until n).map(i => s"x$i").mkString(" + ")
                                   else s"transform(array(a, b), x$k -> ${body(k + 1)})"
        s"SELECT transform(array(a), x0 -> ${body(1)}) AS c FROM $base"
      }),
      "shared-select" -> (n => s"SELECT * FROM (${shared(n)})"),
      "shared-where" -> (n => s"SELECT * FROM (${shared(n)}) WHERE v > 3"),
      "shared-inner-on" -> (n => s"SELECT t.id FROM (${shared(n)}) t JOIN $base b ON t.v = b.a"),
      "shared-semi-on" -> (n => s"SELECT t.id FROM (${shared(n)}) t LEFT SEMI JOIN $base b ON t.v = b.a"),
      "shared-having" -> (n => s"SELECT v, count(*) AS n FROM (${shared(n)}) GROUP BY v HAVING v > 3"),
      "shared-group-key" -> (n => s"SELECT v, count(*) AS n FROM (${shared(n)}) GROUP BY v"),
      "shared-window-key" -> (n => s"SELECT id, row_number() OVER (PARTITION BY v ORDER BY v) AS r FROM (${shared(n)})"),
      "generator-bound" -> (n => s"SELECT v$n FROM $base " + (1 to n).map { k =>
        s"LATERAL VIEW inline(array(named_struct('v$k', ${if (k == 1) "a" else s"v${k - 1}"} + 1))) g$k"
      }.mkString(" ")),
      "left-join-chain" -> (n => s"SELECT b0.id, ${(1 to n).map(k => s"b$k.a AS a$k").mkString(", ")} FROM $base b0 " +
        (1 to n).map(k => s"LEFT JOIN $base b$k ON b$k.id = b0.id").mkString(" ")),
      "lateral-posexplode-chain" -> (n => s"SELECT id FROM (SELECT id, array(a) AS arr FROM $base) s " +
        (1 to n).map(k => s"LATERAL VIEW posexplode(arr) p$k AS pos$k, el$k").mkString(" ")),
      "window-chain" -> (n => nested(n, s"SELECT id, a, 0 AS w FROM $base",
        s => s"SELECT id, a, w + row_number() OVER (PARTITION BY a ORDER BY id) AS w FROM ($s)")),
      "using-star-chain" -> (n => (1 to n).foldLeft(s"SELECT id FROM $base")((acc, k) =>
        s"SELECT * FROM ($acc) JOIN (SELECT id, a AS x$k FROM $base) USING (id)")),
      "nested-subquery-filter" -> (n => nested(n, s"SELECT * FROM $base", s => s"SELECT * FROM ($s) WHERE id > 1"))
    )
  }

  test("SQL shapes: analyzer iterations and plan size per level (CONF-GATE-STRUCTURE)") {
    assume(enabled, "opt-in measurement: set -Dcqldatabricks.sparkShapes=true")
    if (only.isEmpty) out.delete() // a filtered run adds to the report
    val spark = SparkConnect.session()
    spark.sql("CREATE OR REPLACE TEMP VIEW shape_base AS SELECT id, id % 1000 AS a, id % 11 AS b FROM range(1000)")
    line(f"${"shape"}%-26s ${"N"}%4s ${"analyse ms"}%10s ${"least bound"}%11s ${"plan chars"}%10s ${"plan ms"}%8s")
    shapes.filter { case (name, _) => only.forall(_.contains(name)) }.foreach { case (name, sqlOf) =>
      var stopped = false
      var lastChars = 0
      Ns.foreach { n =>
        if (!stopped) try {
          val sql = sqlOf(n)
          val (_, ms) = analyses(spark, sql, 100000)
          // A search re-analyses about 10 times: skip it where one analysis is already slow.
          val bound = if (ms > 2000) "skipped" else leastBound(spark, sql, 2000).map(_.toString).getOrElse(">2000")
          val (chars, pms) = planned(spark, sql)
          line(f"$name%-26s $n%4d $ms%10d $bound%11s $chars%10d $pms%8d")
          if (lastChars > 0 && chars > 10 * lastChars) {
            line(s"$name stopped at N=$n: the optimized plan grew from $lastChars to $chars characters"); stopped = true
          }
          lastChars = chars
        } catch {
          case e: RunTimeLimit.Exceeded => line(s"$name stopped at N=$n: ${e.getMessage.take(160)}"); stopped = true
          case e: Throwable => line(s"$name failed at N=$n: ${messages(e).take(200)}"); stopped = true
        }
      }
    }
  }

  test("reducing a list a row holds: native array functions, posexplode and GROUP BY, a correlated subquery") {
    assume(enabled, "opt-in measurement: set -Dcqldatabricks.sparkShapes=true")
    assume(only.forall(_.contains("list-reduce")), "not selected by -Dcqldatabricks.sparkShapesOnly")
    val spark = SparkConnect.session()
    spark.sql("CREATE OR REPLACE TEMP VIEW shape_items AS SELECT id, " +
      "transform(sequence(1, CAST(id % 8 + 1 AS INT)), i -> named_struct('w', i * 3 % 7)) AS items FROM range(2000000)")
    val forms = Seq(
      "native" -> "SELECT sum(size(items)), sum(array_max(items.w)) FROM shape_items",
      "posexplode-group-by" -> ("SELECT sum(n), sum(m) FROM (SELECT id, count(*) AS n, max(it.w) AS m FROM shape_items " +
        "LATERAL VIEW OUTER posexplode(items) p AS pos, it GROUP BY id)"),
      "correlated-lateral" -> ("SELECT sum(n), sum(m) FROM shape_items s, LATERAL (SELECT count(*) AS n, max(it.w) AS m " +
        "FROM (SELECT explode(s.items) AS it))"))
    forms.foreach { case (name, sql) =>
      try {
        val t0 = System.nanoTime()
        val r = RunTimeLimit.bounded(spark, name, 60000L)(spark.sql(sql).collect().head)
        line(f"list-reduce $name%-22s ${(System.nanoTime() - t0) / 1000000L}%8d ms  result=${r.mkString(",")}")
      } catch {
        case e: RunTimeLimit.Exceeded => line(s"list-reduce $name stopped: ${e.getMessage.take(160)}")
        case e: Throwable => line(s"list-reduce $name failed: ${messages(e).take(200)}")
      }
    }
  }

  test("date_trunc on a TIMESTAMP_NTZ and the session time zone") {
    assume(enabled, "opt-in measurement: set -Dcqldatabricks.sparkShapes=true")
    assume(only.forall(_.contains("date_trunc")), "not selected by -Dcqldatabricks.sparkShapesOnly")
    val spark = SparkConnect.session()
    val sql = "SELECT typeof(date_trunc('DAY', TIMESTAMP_NTZ'2024-03-10 01:30:00')) AS t, " +
      "CAST(date_trunc('DAY', TIMESTAMP_NTZ'2024-03-10 01:30:00') AS STRING) AS v, " +
      "CAST(make_timestamp_ntz(2024, 3, 10, 0, 0, 0) AS STRING) AS ntz"
    val zones = Seq("UTC", "America/New_York", "Asia/Kolkata")
    val seen = mutable.ArrayBuffer.empty[String]
    zones.foreach { z =>
      spark.conf.set("spark.sql.session.timeZone", z)
      try {
        val r = spark.sql(sql).collect().head
        seen += s"$z: type=${r.getString(0)} date_trunc=${r.getString(1)} make_timestamp_ntz=${r.getString(2)}"
      } finally spark.conf.set("spark.sql.session.timeZone", "UTC")
    }
    seen.foreach(s => line(s"date_trunc $s"))
  }
}
