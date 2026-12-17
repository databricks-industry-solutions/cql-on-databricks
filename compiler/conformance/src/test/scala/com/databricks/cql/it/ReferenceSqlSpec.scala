package com.databricks.cql.it

import com.databricks.cql.env.Context
import com.databricks.cql.harness.GroundTruthRunner
import com.databricks.cql.passes.Pipeline
import org.apache.spark.sql.SparkSession
import org.junit.runner.RunWith
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

import java.io.{File, PrintWriter}
import scala.collection.mutable

/** CONF-REFERENCE-SQL: the hand-written reference SQL for four defines of the stress measure `StressPatterns`
  * (`data/measures/StressPatterns/`). Each file under `src/test/resources/reference-sql/` is the yardstick the
  * compiler is measured against: the compiler's statements and bytes for the same define may be at most twice the
  * file's. This spec records the file's statements and bytes. It does not assert that bound.
  *
  * CLEAN ROOM. Each file is written by hand from the CQL of `cql/measures/StressPatterns.cql`, the FHIR R4 data
  * model and the SQL standard. No SQL the compiler emits for these defines is copied or adapted, and no other source
  * is used.
  *
  * INPUTS. A file reads the patient's FHIR resources through global temporary views, named as the harness names
  * the views of a FHIR type: `global_temp.<lower-case type>`. Each view has one column, `resource`, the struct
  * `SparkFhirData.fhirColumns` returns for the type (BIND-CONTRACT). This spec mounts the views for `Patient`,
  * `Encounter`, `Condition` and `Observation` over the measure's NDJSON files. A file takes the patient from
  * `resource.id` (for `Patient`) and the subject from `resource.subject.reference` (for the other types). The
  * `resource` struct has the FHIR R4 field names. A dateTime is a string, so a file casts it to a timestamp.
  *
  * OUTPUT. One row per patient: `subject_id`, and `value`, a string of JSON. A list is a sorted JSON array, a boolean
  * is `true` or `false`, and a tuple is a JSON object.
  *
  * CHECK. The value for each patient must equal the Java CQF reference's value for that define, after both sides
  * are put in the same order. Lists are compared sorted, and the tuple's rows are sorted by visit with each markers
  * list sorted. The reference is [[GroundTruthRunner]], the same reference the measure's gates use.
  *
  * STATEMENTS AND BYTES. Each file's statement count and byte size are written to `build/reference-sql.txt` as the
  * tests run. A file holds no lambda, no higher-order function and no UDF call (checked without Spark).
  *
  * The Spark tests skip without a Connect server, as the other `it` specs do (`requireConnect`). The offline checks
  * run on every build. */
@RunWith(classOf[JUnitRunner])
final class ReferenceSqlSpec extends AnyFunSuite with BeforeAndAfterAll {
  import ReferenceSqlSpec._

  /** The measure whose data and CQL the files read. */
  private lazy val md: Corpus.MeasureDef =
    Corpus.measureDefs.find(_.library == Library).getOrElse(fail(s"no measure $Library"))

  /** The CQF reference's values for the four defines, per patient: `patientId -> (define -> value)`. */
  private lazy val reference: Map[String, Map[String, ujson.Value]] = {
    def lines(file: String): Seq[String] =
      Paths.read(new File(md.dataDir, file)).linesIterator.filter(_.trim.nonEmpty).toSeq
    val rootLib = Pipeline().load(Paths.read(Paths.elm(md.library)))
    val depLibs = md.deps.map(d => Pipeline().load(Paths.read(Paths.elm(d))))
    val expansions = (rootLib.valueSets ++ depLibs.flatMap(_.valueSets))
      .map(vs => vs.id -> Corpus.measureExpansion(vs.id)).toMap
    GroundTruthRunner.evaluate(
      Paths.read(Paths.cql(md.library)),
      md.library,
      Defines.map(_._1),
      GroundTruthRunner.RefEnv(
        contextName = Context.Patient.name,
        resourcesByType = md.resourceTypes.map(t => t -> lines(s"$t.ndjson")).toMap,
        expansions = expansions,
        subjectIds = lines("Patient.ndjson").map(l => ujson.read(l)("id").str),
        extraLibrarySources = md.deps.map(d => Paths.read(Paths.cql(d))),
        parameters = Map("Measurement Period" -> md.measurementPeriod)))
  }

  /** One line per file, written to `build/reference-sql.txt` after the run. */
  private val recorded = mutable.ArrayBuffer.empty[String]

  override def afterAll(): Unit = {
    if (recorded.nonEmpty) {
      val out = new File("build", "reference-sql.txt")
      out.getParentFile.mkdirs()
      val w = new PrintWriter(out, "UTF-8")
      try {
        w.println("# CONF-REFERENCE-SQL: statements and bytes of each hand-written reference file")
        recorded.foreach(w.println)
      } finally w.close()
    }
    super.afterAll()
  }

  // Offline: every file, on every build, with no Spark.
  Defines.foreach { case (define, file) =>
    test(s"CONF-REFERENCE-SQL: $file.sql holds no lambda, higher-order function or UDF call") {
      val sql = Paths.read(referenceFile(file))
      val found = Forbidden.findAllMatchIn(sql).map(_.matched).toSeq.distinct
      assert(!sql.contains("->"), s"$file.sql has a lambda")
      assert(found.isEmpty, s"$file.sql calls ${found.mkString(", ")}")
      assert(!sql.toLowerCase.contains("cql_"), s"$file.sql calls a cql_ UDF")
      assert(statementCount(sql) >= 1, s"$file.sql is empty")
    }
  }

  // Spark: each file runs over the measure's mounted data and is checked against CQF for its define.
  Defines.foreach { case (define, file) =>
    test(s"CONF-REFERENCE-SQL: $file.sql matches the CQF value of '$define' per patient") {
      val spark = SparkConnect.session()
      val sqlFile = referenceFile(file)
      val sql = Paths.read(sqlFile)
      recorded += f"$file%s\tstatements=${statementCount(sql)}\tbytes=${sqlFile.length()}"

      val ours = RunTimeLimit.run(spark, s"reference SQL $file") {
        mount(spark)
        spark.sql(sql).collect().map(r => r.getString(0) -> ujson.read(r.getString(1))).toMap
      }
      val patients = Paths.read(new File(md.dataDir, "Patient.ndjson"))
        .linesIterator.filter(_.trim.nonEmpty).map(l => ujson.read(l)("id").str).toSeq.sorted
      val expected = patients.map(id => id -> canonical(reference(id)(define))).toMap

      assert(ours.keySet == expected.keySet,
        s"$file: rows for ${ours.keySet.size} patients, expected ${expected.keySet.size}")
      val mismatches = patients.filter(id => ours(id) != expected(id))
      assert(mismatches.isEmpty,
        s"$file: ${mismatches.size} of ${patients.size} patients differ from CQF '$define': " +
          mismatches.take(10).map(id => s"$id sql=${ours(id)} cqf=${expected(id)}").mkString("; "))
    }
  }

  /** The views the files read: the four FHIR types of the measure, each as the harness mounts a type's frame. */
  private def mount(spark: SparkSession): Unit = {
    val source = new SparkFhirData(spark, md.dataDir.getAbsolutePath)
    Seq("Patient", "Encounter", "Condition", "Observation").foreach { fhirType =>
      source.fhirColumns(fhirType).createOrReplaceGlobalTempView(fhirType.toLowerCase)
    }
  }

  private def referenceFile(name: String): File =
    new File(new File(Paths.dataDir.getParentFile.getParentFile, "reference-sql"), s"$name.sql")

  /** Put a CQF value in the order a file returns: a list sorted, a tuple's rows sorted with their markers sorted. */
  private def canonical(v: ujson.Value): ujson.Value = v match {
    case a: ujson.Arr if a.arr.forall(_.isInstanceOf[ujson.Str]) =>
      ujson.Arr.from(a.arr.map(_.str).sorted.map(ujson.Str(_)))
    case o: ujson.Obj if o.obj.contains("rows") =>
      val rows = o("rows").arr.map { r =>
        ujson.Obj("visit" -> r("visit"),
          "markers" -> ujson.Arr.from(r("markers").arr.map(_.str).sorted.map(ujson.Str(_))))
      }.sortBy(_("visit").str)
      ujson.Obj("rows" -> ujson.Arr.from(rows), "codeGroups" -> o("codeGroups"))
    case other => other
  }
}

object ReferenceSqlSpec {
  private val Library = "StressPatterns"

  /** The four defines, each with its file under `reference-sql/`. */
  val Defines: Seq[(String, String)] = Seq(
    "Problem Marker Follow Up" -> "problem-marker-follow-up",
    "Fourteen Step Chain" -> "fourteen-step-chain",
    "Marker Status List Matches" -> "marker-status-list-matches",
    "Nested Tuple Lists" -> "nested-tuple-lists")

  /** Constructs a reference file must not use: a lambda, a higher-order function or a UDF call. */
  private val Forbidden =
    ("""\b(transform|filter|exists|forall|aggregate|reduce|zip_with|map_filter|map_zip_with|transform_keys|""" +
      """transform_values|array_sort|cql_\w*)\s*\(""").r

  /** The statements of a file: the parts split at a semicolon, once the comment lines are removed. */
  def statementCount(sql: String): Int = {
    val code = sql.linesIterator.filterNot(_.trim.startsWith("--")).mkString("\n")
    code.split(';').count(_.trim.nonEmpty)
  }
}
