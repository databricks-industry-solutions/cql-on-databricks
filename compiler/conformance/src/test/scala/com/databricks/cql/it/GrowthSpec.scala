package com.databricks.cql.it

import com.databricks.cql.env.{Config, Context}
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.passes.{Optimize, Pipeline}
import com.databricks.cql.transpiler.emit.{SqlRender, SqlStmt}
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, Lowering}
import com.databricks.cql.translate.CqlToElmCli
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.collection.mutable

/** CONF-GATE-GROWTH: generated CQL families whose size grows with N, each lowered and run on Spark for N = 1, 2, 4, 8,
  * 16 and 32. A family stops at the first N that reaches a limit: the analyzer bound (the session's
  * `spark.sql.analyzer.maxIterations` set to [[GrowthSpec.AnalyzerBound]] for the run), a statement over the
  * statement limit (CONF-PERF-STATEMENT-LIMIT), or the run limit (CONF-RUN-TIME-LIMIT). That N, and the statements,
  * bytes and times of each N before it, are the family's result, written to `build/growth-report.txt`.
  *
  * The families report and do not assert: the array lowering stops early on several by design. The relational
  * lowering's gate asserts that every family reaches N = 32; `-Dcqldatabricks.growthGate=true` turns that assertion on.
  * Statements or bytes that grow more than 2.5 times when N doubles are a report line, not a failure. */
@RunWith(classOf[JUnitRunner])
final class GrowthSpec extends AnyFunSuite {
  import GrowthSpec._

  private val gate = sys.props.get("cqldatabricks.growthGate").contains("true")
  new java.io.File("build", "growth-report.txt").delete() // each run writes its own report

  GrowthFamilies.all.foreach { family =>
    test(s"growth: ${family.name}, ${family.what} (CONF-GATE-GROWTH)") {
      val spark = SparkConnect.session()
      val rows = mutable.ArrayBuffer.empty[Row]
      var stop: Option[(Int, String)] = None
      Ns.foreach { n =>
        if (stop.isEmpty) measure(spark, family, n) match {
          case Right(row)   => rows += row
          case Left(reason) => stop = Some(n -> reason)
        }
      }
      val lines: Seq[String] = rows.toSeq.map(_.line(family.name)) ++
        Seq(stop.fold(s"${family.name} reached N=${Ns.last}") { case (n, why) => s"${family.name} stopped at N=$n: $why" })
      val faster = rows.toSeq.sliding(2).collect {
        case Seq(a: Row, b: Row) if b.statements > 2.5 * a.statements || b.bytes > 2.5 * a.bytes =>
          s"${family.name} grew more than 2.5 times from N=${a.n} to N=${b.n}"
      }.toSeq
      (lines ++ faster).foreach(info(_))
      report(lines ++ faster)
      // The message reads the stop only when there is one: an assert's message is built even when it holds.
      if (gate) stop.foreach { case (n, why) => fail(s"${family.name} stopped at N=$n: $why") }
    }
  }

  /** Lower and run family `f` at size `n`: its row, or the limit it reached. A generator that writes CQL the translator
    * refuses is a bug in the generator and fails the test. */
  private def measure(spark: org.apache.spark.sql.SparkSession, f: GrowthFamily, n: Int): Either[String, Row] = {
    val cql = f.cql(n)
    val translated = CqlToElmCli.translateText(cql)
    val elm = translated.elmJson.getOrElse(
      fail(s"[${f.name} N=$n] generated CQL failed to translate: ${translated.errors.mkString("; ")}\n$cql"))
    val lib = Pipeline().normalize(elm)
    val config = Differential.harnessDefaults.copy(materializeAs = Config.MaterializeAs.Table,
      materializeSchema = Some(SparkConnect.barrierSchema))
    try {
      val t0 = System.nanoTime()
      val lowered = RunTimeLimit.withinJvm(s"lowering ${f.name} N=$n") {
        Lowering.lower(Optimize.run(lib, config), SqlEvalEnv(Context.Unfiltered, config))
      }
      val lowerMs = (System.nanoTime() - t0) / 1000000L
      val rendered = lowered.script.statements.filterNot(_.isInstanceOf[SqlStmt.DropTable]).map(SqlRender.render)
      val t1 = System.nanoTime()
      val bounded = try { spark.conf.set(AnalyzerKey, AnalyzerBound.toString); true }
                    catch { case _: Throwable => false }
      try SqlDifferential.runGenerated(spark, lib, Context.Unfiltered)
      finally if (bounded) spark.conf.unset(AnalyzerKey)
      val runMs = (System.nanoTime() - t1) / 1000000L
      Right(Row(n, rendered.size, rendered.map(_.length).sum, rendered.map(_.length).max, lowerMs, runMs, bounded))
    } catch {
      case e: RunTimeLimit.Exceeded => Left(s"time limit: ${e.what} ran ${e.elapsedMs} ms")
      case e: UnsupportedNode       => Left(s"not lowered: ${e.getMessage.take(300)}")
      case e: Throwable =>
        val text = Iterator.iterate(e)(_.getCause).takeWhile(_ != null).map(x => String.valueOf(x.getMessage)).mkString(" | ")
        if (text.contains("Max iterations")) Left(s"analyzer bound $AnalyzerBound: ${text.take(300)}")
        else if (text.contains("CONF-PERF-STATEMENT-LIMIT")) Left(s"statement limit: ${text.take(300)}")
        else Left(s"error: ${text.take(400)}")
    }
  }

  private def report(lines: Seq[String]): Unit = synchronized {
    val out = new java.io.File("build", "growth-report.txt")
    Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, true)
    try lines.foreach(l => w.write(l + "\n")) finally w.close()
  }
}

object GrowthSpec {
  val Ns: Seq[Int] = Seq(1, 2, 4, 8, 16, 32)

  /** The analyzer iterations a statement may take (CONF-GATE-STRUCTURE). */
  val AnalyzerBound = 25
  val AnalyzerKey = "spark.sql.analyzer.maxIterations"

  final case class Row(n: Int, statements: Int, bytes: Long, maxStatementBytes: Long, lowerMs: Long, runMs: Long,
                       bounded: Boolean) {
    def line(family: String): String =
      f"$family%-22s N=$n%-3d statements=$statements%-4d bytes=$bytes%-9d max=$maxStatementBytes%-9d " +
        f"lower=${lowerMs}ms run=${runMs}ms${if (bounded) "" else " (analyzer bound not settable)"}"
  }
}

/** One family of generated CQL: `cql(n)` is a library of size `n` whose target define is `Result`. */
final case class GrowthFamily(name: String, what: String, cql: Int => String)

/** CONF-GATE-GROWTH: the shapes that grew in the array lowering, each as CQL of size N with no data (the
  * Unfiltered context, a list of tuples as its input). */
object GrowthFamilies {

  private val header = "library Growth version '1.0.0'\n\ncontext Unfiltered\n\n"

  /** Eight tuples: ids 1 to 8, a value and a code from 1 to 4. */
  private val items = "define \"Items\": {\n" + (1 to 8).map(i =>
    s"  Tuple { id: $i, v: ${(i * 7) % 11}, code: ${(i % 4) + 1} }").mkString(",\n") + "\n}\n\n"

  /** `L1` to `Ln`, each from the one before. `twice` reads it three times, so each is a value read more than once. */
  private def lets(n: Int, first: String, twice: Boolean): String = (1 to n).map { k =>
    val prev = if (k == 1) first else s"L${k - 1}"
    val body = if (twice) s"if $prev > 100 then $prev - 100 else $prev + 1" else s"$prev + 1"
    s"L$k: $body"
  }.mkString(",\n    ")

  val letChain = GrowthFamily("let-chain", "a let chain of length N", n =>
    header + items + s"define \"Result\":\n  \"Items\" X\n    let ${lets(n, "X.v", twice = false)}\n    return L$n\n")

  val sharedWhere = GrowthFamily("shared-where", "N lets each read several times, filtered by a where", n =>
    header + items + s"define \"Result\":\n  \"Items\" X\n    let ${lets(n, "X.v", twice = true)}\n" +
      s"    where L$n > 3\n    return X.id\n")

  val sharedWith = GrowthFamily("shared-with", "N lets each read several times, in a with's such that", n =>
    header + items + s"define \"Result\":\n  \"Items\" X\n    let ${lets(n, "X.v", twice = true)}\n" +
      s"    with \"Items\" Y such that Y.v < L$n\n    return X.id\n")

  val nestedFirst = GrowthFamily("nested-first", "N nested correlated First", n => {
    def level(k: Int): String =
      if (k > n) s"X${k - 1}.v"
      else s"First(\"Items\" X$k where X$k.id > X${k - 1}.id return ${level(k + 1)})"
    header + items + s"define \"Result\":\n  \"Items\" X0\n    return ${level(1)}\n"
  })

  val functionCalls = GrowthFamily("function-calls", "one list function called N times with different codes", n =>
    header + items +
      "define function \"CountCode\"(L List<Tuple { id Integer, v Integer, code Integer }>, c Integer):\n" +
      "  Count(L X where X.code = c)\n\n" +
      s"define \"Result\":\n  ${(1 to n).map(k => s"\"CountCode\"(\"Items\", $k)").mkString(" + ")}\n")

  val choiceReads = GrowthFamily("choice-reads", "one choice read N times", n =>
    header + "define \"Mixed\": { 1, 'a', 2, 'b' }\n\n" +
      s"define \"Result\":\n  \"Mixed\" M\n    return ${(1 to n).map(k =>
        s"(if M is Integer then (M as Integer) + $k else $k)").mkString(" + ")}\n")

  /** The tuple is written inside the define that reads it. A define's result is read back over Spark Connect, and a
    * value whose type is 2N levels deep fails the transport's protobuf nesting limit from N = 24 on, whatever SQL
    * computes it. A view of the value and a read of its path down to `v` pass at N = 32. */
  val nestedLists = GrowthFamily("nested-lists", "tuples holding lists, N deep", n => {
    val value = (1 to n).foldLeft("Tuple { v: 1 }")((inner, _) => s"Tuple { l: { $inner } }")
    val read = (1 to n).foldLeft(s"($value)")((e, _) => s"(singleton from ($e).l)")
    header + s"define \"Result\": $read.v\n"
  })

  /** LANG-QUERY: a query over one value, N deep, inside a query over a list. The first level reads the row through a
    * fluent function, so after inlining each level's source reads the enclosing alias, as a function body does. Each
    * level's source is the level before, and its return reads its alias once, so the text grows only where a level's
    * source is written more than once. */
  val nestedSingleValue = GrowthFamily("nested-single-value", "queries over one value nested N deep", n => {
    val chain = (1 to n).foldLeft("X.value()")((source, k) => s"($source) A$k return A$k + 1")
    header + items +
      "define fluent function value(T Tuple { id Integer, v Integer, code Integer }):\n  T.v\n\n" +
      s"define \"Result\":\n  \"Items\" X\n    return ($chain)\n"
  })

  val all: Seq[GrowthFamily] =
    Seq(letChain, sharedWhere, sharedWith, nestedFirst, functionCalls, choiceReads, nestedLists, nestedSingleValue)
}
