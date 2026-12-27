package com.databricks.cql.it

import com.databricks.cql.sema.{FhirModel, FhirSchema}
import org.apache.spark.sql.types.{ArrayType, DataType, StructType}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Schema-size regression guard (`DATA-MODEL-SCHEMA`, `DATA-MODEL-CUTS`, `compiler/docs/data-contract.md`): the
  * loop cuts and the bounded extension keep every modeled resource's raw schema finite and small. A full
  * `Extension.value[x]`, or extensions on every element, would expand into thousands of leaf fields and
  * exhaust the Connect server; this fails here, loudly, before that reaches a run.
  *
  * Purely OFFLINE — no Spark session, just the static model. */
@RunWith(classOf[JUnitRunner])
final class SchemaSizeGuardSpec extends AnyFunSuite {

  /** Count the leaf (scalar) fields of a schema, descending through structs and arrays. */
  private def leafCount(dt: DataType): Int = dt match {
    case st: StructType   => st.fields.iterator.map(f => leafCount(f.dataType)).sum
    case ArrayType(el, _) => leafCount(el)
    case _                => 1
  }

  /** A sane upper bound. Every modeled resource but Task has under 1,000 leaves. A full `Extension.value[x]`
    * adds about 640 leaves per extension level, so it lifts even a bare DomainResource (205) past this. */
  private val Bound = 1500

  /** Task's own bound. `Task.input` and `Task.output` each hold FHIR's open `value[x]`, one slot per type
    * (`DATA-MODEL-SCHEMA`), at 665 leaves each, so the stock Task has 1,831. Raising [[Bound]] to fit it would
    * let a full `Extension.value[x]` past it on most resources, so Task alone gets this one. */
  private val Bounds: Map[String, Int] = Map("Task" -> 2000).withDefaultValue(Bound)

  for (rt <- FhirModel.resourceTypes.toSeq.sorted) {
    test(s"$rt raw schema stays bounded") {
      val n = leafCount(FhirSchema.rawResourceSchema(rt))
      val bound = Bounds(rt)
      info(s"$rt leaf fields: $n")
      assert(n > 5, s"$rt schema is implausibly small ($n leaves) — model regression?")
      assert(n < bound, s"$rt schema exploded to $n leaf fields (bound $bound) — schema-size regression")
    }
  }
}
