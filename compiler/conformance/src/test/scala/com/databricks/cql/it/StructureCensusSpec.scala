package com.databricks.cql.it

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.passes.Optimize
import com.databricks.cql.transpiler.emit.{SqlRender, SqlStmt}
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlFrameLowering}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-GATE-STRUCTURE: the shape of every corpus fixture's and measure's emitted SQL, lowered and not run: stored
  * statements, views, bytes, the largest statement, lambdas, higher-order function calls and `cql_` UDF calls. One line
  * per entry goes to `build/structure-census.txt`.
  *
  * The census reports and does not assert, because the array lowering is built on lambdas and UDFs. The relational
  * lowering's gate asserts no lambda, no higher-order function and no UDF call; `-Dcqldatabricks.structureGate=true`
  * turns that assertion on. */
@RunWith(classOf[JUnitRunner])
final class StructureCensusSpec extends AnyFunSuite {

  private val gate = sys.props.get("cqldatabricks.structureGate").contains("true")
  new java.io.File("build", "structure-census.txt").delete() // each run writes its own census

  Corpus.all.foreach { e =>
    test(s"census: ${e.label.takeWhile(_ != ':')} (CONF-GATE-STRUCTURE)") {
      val c = e.mk()
      val line = try {
        val config = Differential.evalConfig(c.library)
        val optimized = Optimize.run(Differential.buildLibrary(c), config)
        val env = SqlDifferential.providerEnv(SparkConnect.session(), c, optimized, SqlEvalEnv(c.context, config))
        val lowered = RunTimeLimit.withinJvm(s"lowering ${c.library}")(SqlFrameLowering.lower(optimized, env))
        val census = StructureCensus.of(lowered.script.statements)
        if (gate) assert(census.lambdas == 0 && census.higherOrder == 0 && census.udfCalls == 0,
          s"[${c.library}] emitted $census")
        census.line(c.library)
      } catch {
        case u: UnsupportedNode => f"${c.library}%-40s not lowered: ${u.getMessage.take(160)}"
      }
      info(line)
      StructureCensus.append(line)
    }
  }
}

/** The counts the structure census reports for one script. */
final case class StructureCensus(stored: Int, views: Int, bytes: Long, maxStatementBytes: Long, lambdas: Int,
                                 higherOrder: Int, udfCalls: Int) {
  def line(library: String): String =
    f"$library%-40s stored=$stored%-4d views=$views%-4d bytes=$bytes%-9d max=$maxStatementBytes%-8d " +
      f"lambdas=$lambdas%-5d hof=$higherOrder%-5d udf=$udfCalls"
}

object StructureCensus {

  /** Spark SQL's functions that take a lambda. `array_sort` counts only with a comparator. */
  private val HigherOrder = Seq("transform", "filter", "aggregate", "exists", "forall", "zip_with", "map_filter",
    "map_zip_with", "transform_keys", "transform_values", "reduce")

  def of(statements: Seq[SqlStmt]): StructureCensus = {
    val kept = statements.filterNot(_.isInstanceOf[SqlStmt.DropTable])
    val rendered = kept.map(SqlRender.render)
    val sql = rendered.mkString(";\n\n")
    def count(re: String): Int = re.r.findAllMatchIn(sql).size
    StructureCensus(
      stored = kept.count { case _: SqlStmt.CreateView => false; case _ => true },
      views = kept.count(_.isInstanceOf[SqlStmt.CreateView]),
      bytes = rendered.map(_.length.toLong).sum,
      maxStatementBytes = if (rendered.isEmpty) 0 else rendered.map(_.length.toLong).max,
      lambdas = count("->"),
      higherOrder = HigherOrder.map(fn => count(s"""\\b$fn\\(""")).sum + sortsWithComparator(sql),
      udfCalls = count("""\bcql_[a-z_]+\s*\("""))
  }

  /** The `array_sort` calls whose arguments hold a lambda: `array_sort(x)` sorts natively and is allowed. */
  private def sortsWithComparator(sql: String): Int =
    """\barray_sort\(""".r.findAllMatchIn(sql).count { m =>
      var depth = 1; var i = m.end
      while (i < sql.length && depth > 0) { sql(i) match { case '(' => depth += 1; case ')' => depth -= 1; case _ => () }; i += 1 }
      sql.substring(m.end, i).contains("->")
    }

  def append(line: String): Unit = synchronized {
    val out = new java.io.File("build", "structure-census.txt")
    Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, true)
    try w.write(line + "\n") finally w.close()
  }
}
