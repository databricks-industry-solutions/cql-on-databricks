package com.databricks.cql.it

import com.databricks.cql.env.Context
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import java.io.File

/** LANG-QUERY-SORT, LANG-RUNTIME-COND: a sort whose Quantity keys hold units that do not convert. CQF fails the
  * evaluation of such a subject (InvalidComparison), so the differential cannot hold it (CONF-REF-EVERY-SUBJECT). One
  * patient's data never fails a run, so the engine orders the keys by the base unit of their unit's kind, then each
  * kind by its value in that unit. This runs `FhirQuantitySortKey` on Spark over `data/quantity-sort-units/` and
  * asserts that order. The differential gate checks the same CQL against CQF over units that convert. */
@RunWith(classOf[JUnitRunner])
final class QuantitySortUnitsSpec extends AnyFunSuite {

  test("Quantity sort keys whose units do not convert order by unit kind, then value (LANG-QUERY-SORT, LANG-RUNTIME-COND)") {
    val spark = SparkConnect.session()
    val dir = new File(Paths.dataDir.getParentFile, "quantity-sort-units")
    val library = "FhirQuantitySortKey"
    val c = Differential.Case(library, Context.Patient, data = Some(new SparkFhirData(spark, dir.getAbsolutePath)),
      terminology = Some(new SparkTerminology(spark, Corpus.valueSetDir.getAbsolutePath)))
    val ours = SqlDifferential.engineResults(spark, c)
    def ids(subject: String, define: String): Seq[String] = ours(subject)(define).arr.map(_.str).toSeq
    // qs3: 90 mg/dL (a mass concentration, base g/L) and 5 mmol/L (a substance concentration, base mol/L).
    assert(ours("qs3")("Lowest Result") == ujson.Str("qs3-a"))
    assert(ours("qs3")("Highest Result") == ujson.Str("qs3-b"))
    assert(ids("qs3", "Ids By Value") == Seq("qs3-a", "qs3-b"))
    // qs8: 1 g and 500 mg (base g), 3 mmol/L (base mol/L), and 7 [iU]/L, a unit the table does not hold, its own base.
    assert(ids("qs8", "Ids By Value") == Seq("qs8-d", "qs8-c", "qs8-a", "qs8-b"))
    assert(ids("qs8", "Ids By Value Expression") == Seq("qs8-b", "qs8-a", "qs8-c", "qs8-d"))
    assert(ours("qs8")("Lowest Result") == ujson.Str("qs8-d"))
    assert(ours("qs8")("Highest Result") == ujson.Str("qs8-b"))
  }
}
