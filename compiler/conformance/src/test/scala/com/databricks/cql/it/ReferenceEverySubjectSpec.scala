package com.databricks.cql.it

import com.databricks.cql.harness.GroundTruthRunner
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** CONF-REF-EVERY-SUBJECT: the reference evaluates every subject it is given, or the run fails, naming each subject it
  * could not evaluate. Spark-free. The CQL raises an error `Message` for the patients whose id starts with `bad`. */
@RunWith(classOf[JUnitRunner])
final class ReferenceEverySubjectSpec extends AnyFunSuite {

  private val cql =
    """library ReferenceEverySubject version '1.0.0'
      |
      |using FHIR version '4.0.1'
      |
      |context Patient
      |
      |define "Value": Message(1, StartsWith(Patient.id.value, 'bad'), 'E1', 'Error', 'this patient cannot be evaluated')
      |""".stripMargin

  private def run(ids: Seq[String]): Map[String, Map[String, ujson.Value]] =
    GroundTruthRunner.evaluate(cql, "ReferenceEverySubject", Seq("Value"),
      GroundTruthRunner.RefEnv(contextName = "Patient",
        resourcesByType = Map("Patient" -> ids.map(id => s"""{"resourceType":"Patient","id":"$id"}""")),
        subjectIds = ids))

  test("every subject evaluates, so the reference returns every subject (CONF-REF-EVERY-SUBJECT)") {
    val reference = run(Seq("p1", "p2"))
    assert(reference.keySet == Set("p1", "p2"))
    assert(reference("p1")("Value") == ujson.Num(1))
  }

  test("a subject the reference cannot evaluate fails the run, naming it (CONF-REF-EVERY-SUBJECT)") {
    val e = intercept[GroundTruthRunner.ReferenceSubjectsFailed](run(Seq("p1", "bad1", "p2")))
    assert(e.failed.map(_._1) == Seq("bad1"))
    assert(e.getMessage.contains("1 of 3 subject(s)"), e.getMessage)
    assert(e.getMessage.contains("- bad1:"), e.getMessage)
  }

  test("every failing subject is named, not only the first (CONF-REF-EVERY-SUBJECT)") {
    val e = intercept[GroundTruthRunner.ReferenceSubjectsFailed](run(Seq("bad1", "p1", "bad2")))
    assert(e.failed.map(_._1) == Seq("bad1", "bad2"))
    assert(e.getMessage.contains("2 of 3 subject(s)"), e.getMessage)
  }
}
