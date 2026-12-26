package com.databricks.cql.it

import com.databricks.cql.env.Context
import com.databricks.cql.meta.{LibraryDescribe, LibraryGraph}
import com.databricks.cql.passes.{DataRequirements, RetrieveCatalog}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** EMIT-DESCRIBE-DATA-REQUIREMENTS: `describe` publishes the data a library reads, per type, at full depth: every path
  * with the defines that read it, positional reads, the precision a date is compared at, and each retrieve's
  * filters. SPARK-FREE: `describe` runs the pure SQL lowering, so this spec is always on. Each fixture is the
  * smallest CQL that shows one field. */
@RunWith(classOf[JUnitRunner])
final class DataRequirementsSpec extends AnyFunSuite {

  private def needs(fixture: String): Map[String, DataRequirements.TypeNeeds] = {
    val g: LibraryGraph = LibraryDescribe.describe(Paths.read(Paths.elm(fixture)), context = Context.Patient)
    g.dataRequirements
  }

  private def paths(n: DataRequirements.TypeNeeds): Map[String, DataRequirements.PathRead] =
    n.paths.map(p => p.path -> p).toMap

  test("a path read through nested list aliases is reported at full depth") {
    val condition = paths(needs("FhirDataRequirementsNested")("Condition"))
    assert(condition.contains("category.coding.code"), s"paths: ${condition.keys}")
    assert(condition("category.coding.code").defines == Seq("Problem List Conditions"))
    assert(condition.contains("code.text"), s"paths: ${condition.keys}")
    assert(!condition.contains("category") && !condition.contains("code"),
      s"a path read only through its children is not listed: ${condition.keys}")
    assert(!needs("FhirDataRequirementsNested")("Condition").whole,
      "a query returning whole resources needs only their ids: every later read is a traced navigation")
  }

  test("a terminology test reads the codings' system and code, and a retrieve reports its filter") {
    val n = needs("FhirDataRequirementsTerminology")
    val condition = paths(n("Condition"))
    assert(condition.keySet == Set("code.coding.system", "code.coding.code"), s"paths: ${condition.keys}")
    val retrieve = n("Condition").retrieves.find(_.define == "Diabetes Conditions").get
    assert(retrieve.codePath.contains("code"))
    assert(retrieve.codeFilter.contains(RetrieveCatalog.ValueSet("http://example.org/fhir/ValueSet/diabetes", "Diabetes")))
    val encounter = paths(n("Encounter"))
    assert(Set("type.coding.system", "type.coding.code").subsetOf(encounter.keySet), s"paths: ${encounter.keys}")
    assert(!encounter.contains("type"), s"a terminology test does not read the concept whole: ${encounter.keys}")
    // Each code leaf records what it is compared with, and is read only through the test.
    assert(condition("code.coding.code").tests ==
      Seq(RetrieveCatalog.ValueSet("http://example.org/fhir/ValueSet/diabetes", "Diabetes")))
    assert(!condition("code.coding.code").other)
    assert(encounter("type.coding.code").tests ==
      Seq(RetrieveCatalog.ValueSet("http://example.org/fhir/ValueSet/hospice", "Hospice")))
    assert(!encounter("type.coding.code").other)
  }

  test("a query over a list of elements reads the list, unless it only tests for an element") {
    val condition = paths(needs("FhirDataRequirementsNested")("Condition"))
    assert(!condition.contains("category") && !condition.contains("category.coding"),
      s"exists over a list of elements reads no list: ${condition.keys}")
    val patient = paths(needs("FhirDataRequirementsPositional")("Patient"))
    assert(patient.get("name").exists(_.other), s"a sorted query of names reads the names: ${patient.keys}")
  }

  test("a cast reads one choice slot, and a choice with no cast reads every slot") {
    val observation = paths(needs("FhirDataRequirementsChoice")("Observation"))
    assert(observation.contains("valueQuantity.value"), s"paths: ${observation.keys}")
    assert(!observation.keys.exists(p => p.startsWith("value") && !p.startsWith("valueQuantity")),
      s"a cast reads no other slot: ${observation.keys}")
    assert(Set("effectiveDateTime", "effectivePeriod", "effectiveInstant").subsetOf(observation.keySet),
      s"paths: ${observation.keys}")
  }

  test("a quantity passed as a System.Quantity is read whole, though only its unit and value are used") {
    val request = paths(needs("FhirDataRequirementsQuantity")("MedicationRequest"))
    assert(request.get("dispenseRequest.expectedSupplyDuration").exists(_.whole), s"paths: ${request.values}")
  }

  test("First of an unsorted list is positional, and of a sorted query is not") {
    val n = needs("FhirDataRequirementsPositional")
    assert(paths(n("Condition"))("code.coding").positional, s"paths: ${n("Condition").paths}")
    val name = paths(n("Patient"))
    assert(!name("name").positional, s"paths: ${n("Patient").paths}")
    assert(name.contains("name.use"), s"paths: ${name.keys}")
  }

  test("a date is compared at the finest precision its comparisons name, else at full precision") {
    val n = needs("FhirDataRequirementsPrecision")
    assert(paths(n("Condition"))("recordedDate").precision.contains("Day"), s"paths: ${n("Condition").paths}")
    assert(paths(n("Observation"))("issued").precision.contains("full"), s"paths: ${n("Observation").paths}")
    assert(paths(n("Condition"))("recordedDate").defines ==
      Seq("Recorded In The Year", "Recorded On The First Day"))
  }

  /** Every measure describes its data requirements, and the analysis traces every field the projection demands:
    * each, or another slot of its choice, starts a path some define reads, so none is left to the strictest-need
    * fallback. */
  Corpus.linkMeasures.foreach { m =>
    test(s"${m.library}: the data requirements cover the field demand") {
      val g = LibraryDescribe.describe(Differential.buildLibrary(Corpus.offlineCase(m)), Context.Patient,
        overrides = Map.empty, grainFirst = false, terminologyVersion = None)
      assert(g.dataRequirements.nonEmpty, "a measure reads data")
      g.retrieveDemand.foreach { case (t, fields) =>
        assert(g.dataRequirements.contains(t), s"$t is demanded and has no data requirements")
        val n = g.dataRequirements(t)
        if (!n.whole && fields != Seq("*")) {
          val heads = n.paths.map(_.path.takeWhile(_ != '.')).toSet
          // `id` is the identity, which the demand keeps for every type and a path need not read.
          val uncovered = fields.filterNot(f => DataRequirements.covers(heads, f) || f == "id")
          assert(uncovered.isEmpty, s"$t demands ${uncovered.mkString(", ")} that no requirement path reads")
          val untraced = n.paths.filter(_.defines.isEmpty).map(_.path)
          assert(untraced.isEmpty, s"$t: no traced read covers ${untraced.mkString(", ")}")
        }
      }
    }
  }

  test("describe's wire JSON carries the data requirements") {
    val g = LibraryDescribe.describe(Paths.read(Paths.elm("FhirDataRequirementsTerminology")), context = Context.Patient)
    val json = com.databricks.cql.service.CompileWire.graphJson(g)
    val condition = json("dataRequirements")("Condition")
    assert(condition("retrieves")(0)("codeFilter")("valueSet").str == "http://example.org/fhir/ValueSet/diabetes")
    assert(condition("paths").arr.map(_("path").str).toSet == Set("code.coding.system", "code.coding.code"))
  }
}
