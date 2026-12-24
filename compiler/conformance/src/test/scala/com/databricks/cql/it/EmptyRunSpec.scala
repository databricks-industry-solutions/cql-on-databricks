package com.databricks.cql.it

import com.databricks.cql.env.Context
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import java.nio.file.Files

/** LANG-RUNTIME-COND: a run over no patients completes, with no rows. Each fixture here holds an interval define
  * built through a long chain of lets and interval conversions, the form a quality measure's assessment window takes,
  * read by a timing phrase. Each type is read from an empty file, as a bound table with no rows is, so Spark learns
  * the input is empty only as it runs. There is no CQF side: CQF evaluates subjects, and there are none.
  *
  * This spec runs with adaptive query execution off, in its session only, and puts the setting back after. With it on,
  * open-source Spark 4.1.2 plans such a statement again once it finds the input empty, writes each level of the chain
  * into the level above it, and fails ("Overflow: String length out of range"). A Databricks SQL warehouse and
  * serverless compute do not fail, but plan the same SQL for minutes when a define's table is empty. Every other spec
  * keeps the setting on, as Databricks does: off, local statements run 4 to 7 times slower. */
@RunWith(classOf[JUnitRunner])
final class EmptyRunSpec extends AnyFunSuite {

  private val Adaptive = "spark.sql.adaptive.enabled"

  for (library <- Seq("FhirStoredWindowBounds", "FhirPrevalenceWindowChain"))
    test(s"$library runs over no patients and returns no rows (LANG-RUNTIME-COND)") {
      val spark = SparkConnect.session()
      val dir = Files.createTempDirectory("cql-empty-run").toFile
      val types = Option(Corpus.qicoreMeasureFormsDataDir.listFiles((_, n) => n.endsWith(".ndjson")))
        .getOrElse(Array.empty[java.io.File]).map(_.getName)
      types.foreach(n => new java.io.File(dir, n).createNewFile())
      val adaptive = spark.conf.get(Adaptive)
      spark.conf.set(Adaptive, "false")
      try {
        val c = Differential.Case(library, Context.Patient, data = Some(new SparkFhirData(spark, dir.getAbsolutePath)),
          terminology = Some(new SparkTerminology(spark, Corpus.valueSetDir.getAbsolutePath)))
        assert(SqlDifferential.engineResults(spark, c).isEmpty)
      } finally {
        spark.conf.set(Adaptive, adaptive)
        types.foreach(n => new java.io.File(dir, n).delete())
        dir.delete()
      }
    }
}
