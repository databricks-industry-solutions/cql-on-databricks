package com.databricks.cql.it

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-RUN-CLEANUP: a differential run removes every object it creates, whether it passes or fails. A table barrier
  * (DATA-MATERIALIZE-STORAGE) outlives its Connect session, so a leftover one keeps its rows on the server for every
  * later run. Skips cleanly when no server is reachable. */
@RunWith(classOf[JUnitRunner])
final class RunCleanupSpec extends AnyFunSuite {
  import SqlDifferential.Created

  /** A view and a table barrier over it, as a run with `materialize.as = table` creates them. */
  private def create(spark: org.apache.spark.sql.SparkSession, view: String, table: String): Unit = {
    spark.sql(s"CREATE OR REPLACE TEMP VIEW $view AS SELECT id FROM range(10)")
    spark.sql(s"DROP TABLE IF EXISTS $table")
    spark.sql(s"CREATE TABLE $table AS SELECT id * 2 AS x FROM $view")
  }

  private def objects(view: String, table: String): Seq[Created] =
    Seq(Created(view, "view"), Created(table, "drop_table"), Created(table, "table"))

  test("a run's views and tables are gone after it passes (CONF-RUN-CLEANUP)") {
    val spark = SparkConnect.session()
    val table = s"${SparkConnect.barrierSchema}.__cleanup_t1"
    val n = SqlDifferential.withCleanup(spark, objects("__cleanup_v1", table)) {
      create(spark, "__cleanup_v1", table)
      assert(spark.catalog.tableExists(table))
      spark.sql(s"SELECT count(*) FROM $table").collect().head.getLong(0)
    }
    assert(n == 10L)
    assert(!spark.catalog.tableExists("__cleanup_v1"))
    assert(!spark.catalog.tableExists(table))
  }

  test("a run that fails still removes its objects and keeps its own failure (CONF-RUN-CLEANUP)") {
    val spark = SparkConnect.session()
    val table = s"${SparkConnect.barrierSchema}.__cleanup_t2"
    val e = intercept[IllegalStateException] {
      SqlDifferential.withCleanup(spark, objects("__cleanup_v2", table)) {
        create(spark, "__cleanup_v2", table)
        throw new IllegalStateException("the run failed")
      }
    }
    assert(e.getMessage == "the run failed")
    assert(!spark.catalog.tableExists("__cleanup_v2"))
    assert(!spark.catalog.tableExists(table))
  }
}
