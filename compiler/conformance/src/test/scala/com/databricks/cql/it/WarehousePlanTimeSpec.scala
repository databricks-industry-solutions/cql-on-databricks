package com.databricks.cql.it

import com.databricks.cql.env.Config
import com.databricks.cql.passes.Optimize
import com.databricks.cql.transpiler.emit.{SqlRender, SqlStmt}
import com.databricks.cql.plan.RelationalLowering
import com.databricks.cql.transpiler.lower.{SqlEvalEnv}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import scala.sys.process._

/** CONF-GATE-WAREHOUSE-PLAN: each statement the relational lowering emits for the fixtures below plans on a Databricks
  * SQL warehouse within [[PlanLimitMs]], and the run stops any statement at the five-minute limit
  * (CONF-RUN-TIME-LIMIT). A Databricks optimizer can take a time to plan that grows with the depth of a shape that OSS
  * Spark plans in a fraction of a second, so the local gates do not show it.
  *
  * The warehouse, its catalog and the CLI profile are the ones `databricks.local.yml` names, resolved as
  * `scripts/test.sh integration` resolves them. The fixture's data is the conformance harness's, loaded into a
  * scratch schema of that catalog, which the run drops. The Databricks CLI runs each statement, so the run handles
  * no credential. The task `warehousePlanGate` runs this spec; the default test task leaves it out. */
@RunWith(classOf[JUnitRunner])
final class WarehousePlanTimeSpec extends AnyFunSuite {
  private val PlanLimitMs = 60000L
  private val RunLimitMs = 300000L
  private val Fixtures = Seq("LetChainDepth")
  private val PlainDepths = Seq(8, 10, 12)

  private lazy val root = Paths.rootDir
  private lazy val profile: String =
    Process(Seq("python3", "common/src/cql_databricks_common/databricks_profile.py", "-t", "default"), root).!!.trim
  /** The bundle's resolved configuration. Validation also checks the paths of built artifacts (the App's source), which
    * a tree that has not built them lacks, so the run reads the variables whatever validation's exit code is. */
  private lazy val bundle: (String, String) = {
    val (out, err) = (new StringBuilder, new StringBuilder)
    Process(Seq("databricks", "bundle", "validate", "-t", "default", "-p", profile, "-o", "json"), root)
      .!(ProcessLogger(l => out.append(l).append('\n'), l => err.append(l).append('\n')))
    (out.toString, err.toString)
  }
  private def variable(name: String): String =
    scala.util.Try(ujson.read(bundle._1)("variables")(name)("value").str).getOrElse(
      fail(s"the bundle names no $name: ${bundle._2.take(300)}"))
  private lazy val warehouse = variable("warehouse_id")
  private lazy val catalog = variable("uc_catalog")
  private lazy val schema = s"cql_plan_gate_${java.util.UUID.randomUUID().toString.take(8)}"

  private def api(method: String, path: String, body: Option[ujson.Value]): ujson.Value = {
    val cmd = Seq("databricks", "api", method, path, "--profile", profile) ++ body.toSeq.flatMap(b => Seq("--json", ujson.write(b)))
    val out = Process(cmd).!!
    if (out.trim.isEmpty) ujson.Obj() else ujson.read(out)
  }

  /** The statement's outcome on the warehouse: its state, its wall time in ms and its result rows. */
  private def run(sql: String): (String, Long, Seq[String]) = {
    val t0 = System.currentTimeMillis()
    var r = api("post", "/api/2.0/sql/statements", Some(ujson.Obj("warehouse_id" -> warehouse, "statement" -> sql,
      "catalog" -> catalog, "schema" -> schema, "wait_timeout" -> "30s", "on_wait_timeout" -> "CONTINUE")))
    val id = r("statement_id").str
    while (Set("PENDING", "RUNNING").contains(r("status")("state").str)) {
      if (System.currentTimeMillis() - t0 > RunLimitMs) {
        api("post", s"/api/2.0/sql/statements/$id/cancel", None)
        return ("LIMIT", System.currentTimeMillis() - t0, Nil)
      }
      Thread.sleep(1000)
      r = api("get", s"/api/2.0/sql/statements/$id", None)
    }
    val state = r("status")("state").str
    val rows = r.obj.get("result").flatMap(_.obj.get("data_array")).map(_.arr.toSeq.map(_.arr.map(_.strOpt.getOrElse("")).mkString(" "))).getOrElse(Nil)
    val error = r("status").obj.get("error").map(e => e("message").str).toSeq
    (state, System.currentTimeMillis() - t0, if (state == "SUCCEEDED") rows else error)
  }

  private def ok(sql: String, what: String): Unit = {
    val (state, ms, out) = run(sql)
    assert(state == "SUCCEEDED", s"$what: $state after $ms ms: ${out.mkString(" ").take(300)}")
  }

  /** The time to plan `query`, which fails the test past [[PlanLimitMs]] or when the plan is an error. */
  private def planMs(query: String, what: String): Long = {
    val (state, ms, rows) = run("EXPLAIN EXTENDED " + query)
    val text = rows.mkString("\n")
    assert(state == "SUCCEEDED" && !text.contains("Error occurred during query planning"),
      s"$what does not plan: $state after $ms ms: ${text.take(300)}")
    assert(ms <= PlanLimitMs, s"$what takes $ms ms to plan on the warehouse, over $PlanLimitMs ms")
    ms
  }

  /** Each time the run measures goes to `build/warehouse-plan-report.txt` as well as the test report. */
  private lazy val report = {
    val w = new java.io.PrintWriter(new java.io.File(Paths.rootDir, "compiler/conformance/build/warehouse-plan-report.txt"))
    w.println(s"warehouse $warehouse, catalog $catalog, plan limit $PlanLimitMs ms"); w.flush(); w
  }
  private def say(line: String): Unit = { info(line); report.println(line); report.flush() }

  private def literal(s: String): String = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

  /** The statement text for the scratch schema: stored names unqualified, the harness's views as its tables. */
  private def local(sql: String): String = sql.replaceAll("""\bcql_test_[0-9a-f]+\.""", "")
    .replace("global_temp.", "gt__").replace("CREATE OR REPLACE TEMP VIEW", "CREATE OR REPLACE VIEW")

  /** The longest a `SELECT 1` may take before the run starts. A warehouse keeps planning a statement the run cancelled
    * at the limit, and a statement after it waits, so a time measured then is the wait, not the plan. */
  private val IdleLimitMs = 30000L

  private def withSchema(body: => Unit): Unit = {
    val (idle, idleMs, idleOut) = run("SELECT 1")
    assert(idle == "SUCCEEDED" && idleMs <= IdleLimitMs, s"the warehouse is busy: SELECT 1 is $idle after $idleMs ms " +
      s"(${idleOut.mkString(" ").take(200)}); a statement cancelled earlier may still be planning on it")
    ok(s"CREATE SCHEMA IF NOT EXISTS $catalog.$schema", "scratch schema")
    try body finally run(s"DROP SCHEMA IF EXISTS $catalog.$schema CASCADE")
  }

  Fixtures.foreach { name =>
    test(s"warehouse plan time: $name (CONF-GATE-WAREHOUSE-PLAN, ARCH-STMT-CUT)") {
      val spark = SparkConnect.session()
      val c = Corpus.all.find(_.label.takeWhile(_ != ':') == name).getOrElse(fail(s"no corpus entry $name")).mk()
      val config = Differential.evalConfig(c.library)
      val optimized = Optimize.run(Differential.buildLibrary(c), config)
      val env = SqlDifferential.providerEnv(spark, c, optimized, SqlEvalEnv(c.context, config))
      val lowered = RelationalLowering.lower(optimized, env)
      withSchema {
        // The harness's views, each a table of its rows. A view with no rows is an empty table of its schema.
        spark.sql("SHOW VIEWS IN global_temp").collect().foreach { r =>
          val view = if (r.getString(0) == "global_temp") s"global_temp.${r.getString(1)}" else r.getString(1)
          val df = spark.table(view)
          val ddl = literal(df.schema.sql)
          val rows = df.toJSON.collect().toSeq
          val src = if (rows.isEmpty) s"SELECT from_json(CAST(NULL AS STRING), $ddl) AS r WHERE false"
            else s"SELECT from_json(j, $ddl) AS r FROM VALUES ${rows.map(j => s"(${literal(j)})").mkString(", ")} AS t(j)"
          ok(s"CREATE OR REPLACE TABLE `${view.replace("global_temp.", "gt__")}` AS SELECT r.* FROM ($src)", s"table $view")
        }
        val times = lowered.script.statements.flatMap { s =>
          val sql = local(SqlRender.render(s))
          val query = s match {
            case SqlStmt.CreateView(_, r) => Some(r); case SqlStmt.TempTable(_, r) => Some(r)
            case SqlStmt.Table(_, r) => Some(r); case _ => None
          }
          val ms = query.map(q => s.name -> planMs(local(SqlRender.renderRel(q, 0)), s"[$name] ${s.name}"))
          ms.foreach { case (n, t) => say(f"[$name] $n%-60s ${sql.length}%7d B, plans in $t%6d ms") }
          ok(sql, s"[$name] ${s.name}")
          ms
        }
        assert(times.nonEmpty, s"$name emitted no statement")
      }
    }
  }

  test("warehouse plan time: an aggregate over a let chain read from the stored chain, 8, 10 and 12 deep (CONF-GATE-WAREHOUSE-PLAN, ARCH-STMT-CUT)") {
    def chain(depth: Int): String = (1 to depth).foldLeft(
      "SELECT id % 1000 AS k, CAST(id AS DECIMAL(28,8)) AS c FROM range(100000)") { (below, _) =>
      "SELECT k, CASE WHEN c IS NULL THEN NULL WHEN c > 0 THEN c * 2.5 WHEN c > 1 THEN c * 3.5 WHEN c > 2 THEN c * 4.5 " +
        s"ELSE c END AS c FROM ($below)"
    }
    withSchema {
      PlainDepths.foreach { d =>
        val chainMs = planMs(chain(d), s"the chain, $d deep")
        ok(s"CREATE OR REPLACE TABLE chain_$d AS ${chain(d)}", s"the stored chain, $d deep")
        val aggMs = planMs(s"SELECT k, c, count(*) AS n FROM chain_$d GROUP BY k, c", s"the aggregate over the stored chain, $d deep")
        say(f"plain SQL, depth $d%2d: the chain plans in $chainMs%6d ms, the aggregate over the stored chain in $aggMs%6d ms")
      }
    }
  }
}
