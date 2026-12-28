package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.{Config, Context, DataBinding, RetrieveRelation, TerminologyBinding}
import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.plan.RelationalLowering
import com.databricks.cql.sema.ResourceShape
import com.databricks.cql.transpiler.emit.SqlRender
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** BIND-CALL-SITE, BIND-CONTRACT: how a lowered library reads the relations a request binds, keys their rows on the
  * subject, stores its barriers, and refuses a binding it cannot read. Server-free, no Spark. */
@RunWith(classOf[JUnitRunner])
class SqlBindingSpec extends AnyFunSuite {

  private val Encounter = "{http://hl7.org/fhir}Encounter"
  private val Observation = "{http://hl7.org/fhir}Observation"
  private def retrieve(dataType: String): Retrieve = Retrieve(dataType, None, None, None, None, None)
  private def lit(t: String, v: String): Literal = Literal(s"{urn:hl7-org:elm-types:r1}$t", Some(v))
  private def define(name: String, e: Expr): ExpressionDef = ExpressionDef(name, Some("Patient"), e)

  private def library(defs: ExpressionDef*): Library =
    Library("Test", None,
      usings = Seq(UsingDef(Some("FHIR"), "http://hl7.org/fhir", Some("4.0.1"))),
      includes = Nil, parameters = Nil, codeSystems = Nil, valueSets = Nil, codes = Nil, concepts = Nil,
      contexts = Seq(ContextDef("Patient")), statements = defs)

  /** BIND-CONTRACT: a view's row type, its `resource` struct and any root columns beside it. */
  private def row(resource: String, roots: String = ""): String =
    s"struct<resource:$resource${if (roots.isEmpty) "" else "," + roots}>"

  /** DATA-MODEL-SUBSET: a binding by rule, with each type's shape (its view's row type). */
  private def bound(shapes: (String, String)*): SqlEvalEnv =
    SqlEvalEnv(Context.Patient, Config.defaults, data = Some(DataBinding(Some(DataBinding.Rule("env.data")), Map.empty,
      shapes.map { case (t, ddl) => t -> ResourceShape.parse(t, ddl) }.toMap)))

  /** BIND-CALL-SITE: every retrieve reads its placeholder relation, `__describe.<type>`. */
  private def described(config: Config = Config.defaults): SqlEvalEnv = SqlEvalEnv(Context.Patient, config).describing

  /** BIND-CALL-SITE: every retrieve bound by rule to `acme.data.<type>` with the stock shapes, every value set to one
    * relation. */
  private def stock(): SqlEvalEnv =
    SqlEvalEnv(context = Context.Patient, config = Config.defaults,
      data = Some(DataBinding(Some(DataBinding.Rule("acme.data")), Map.empty, com.databricks.cql.TestFixtures.stockShapes)),
      terminologyBinding = Some(TerminologyBinding(Some(Seq(RetrieveRelation("acme.terminology.valueset"))), Map.empty)))

  private def sql(lib: Library, env: SqlEvalEnv): String = SqlRender.render(RelationalLowering.lower(lib, env).script)

  private val finished = Query(
    sources = Seq(QuerySource("E", retrieve(Encounter))),
    where = Some(Equal(Property(None, Some("E"), "status"), lit("String", "finished"))),
    returnExpr = None)
  private val readsBarrier = library(
    define("Finished", finished),
    define("HasFinished", Exists(ExpressionRef("Finished", None))))

  test("EXEC-MATERIALIZE-FILTER: a filtered query is stored as a barrier, and a bare retrieve stays a view") {
    val out = sql(library(define("AllEncounters", retrieve(Encounter)), define("Finished", finished)), described())
    assert(out.contains("CREATE OR REPLACE TEMPORARY TABLE Finished AS"), out)
    assert(out.contains("CREATE OR REPLACE TEMP VIEW AllEncounters AS"), out)
    assert(!out.contains("TABLE AllEncounters"), out)
  }

  test("EXEC-MATERIALIZE-FILTER: a measure population is always stored, even a scalar boolean define") {
    val out = sql(library(define("AllEncounters", retrieve(Encounter)),
      define("Numerator", Exists(ExpressionRef("AllEncounters", None)))), described())
    assert(out.contains("CREATE OR REPLACE TEMPORARY TABLE Numerator AS"), out)
  }

  test("the target defaults to the last scheduled define") {
    val lib = library(define("AllEncounters", retrieve(Encounter)),
      define("HasEncounter", Exists(ExpressionRef("AllEncounters", None))))
    assert(RelationalLowering.lower(lib, described()).script.target == "HasEncounter")
  }

  test("table storage: a barrier is dropped then created in materialize.schema, and its readers read that table (DATA-MATERIALIZE-STORAGE)") {
    val cfg = Config.defaults.copy(materializeAs = Config.MaterializeAs.Table, materializeSchema = Some("runs"))
    val lowered = RelationalLowering.lower(readsBarrier, described(cfg))
    val out = SqlRender.render(lowered.script)
    assert(out.contains("DROP TABLE IF EXISTS runs.Finished;"), out)
    assert(out.indexOf("DROP TABLE IF EXISTS runs.Finished") < out.indexOf("CREATE TABLE runs.Finished AS"), out)
    assert(!out.contains("TEMPORARY TABLE"), out)
    assert(out.contains("FROM runs.Finished"), out)
    assert(lowered.located("Finished") == "runs.Finished")
    assert(lowered.located("AllEncounters") == "AllEncounters")
  }

  test("table storage without materialize.schema fails, naming the setting (DATA-MATERIALIZE-STORAGE)") {
    val cfg = Config.defaults.copy(materializeAs = Config.MaterializeAs.Table)
    val e = intercept[com.databricks.cql.error.ConfigError](RelationalLowering.lower(readsBarrier, described(cfg)))
    assert(e.key == "materialize.schema")
  }

  test("DATA-MODEL-SUBSET: choice dispatch reads only the slots the bound shapes hold") {
    // `[Observation] O where O.value is null`: CQL's `is null` on a choice is "no slot is set" over the slots the bound
    // data holds; a slot the shape leaves out holds nothing, so it is not read.
    val noValue = Query(
      sources = Seq(QuerySource("O", retrieve(Observation))),
      where = Some(IsNull(FunctionRef("ToValue", Some("FHIRHelpers"), Seq(Property(None, Some("O"), "value"))))),
      returnExpr = None)
    val lib = library(define("NoValue", noValue))
    val narrow = sql(lib, bound(
      "Patient" -> row("struct<id:string>"),
      "Observation" -> row("struct<id:string,subject:struct<reference:string>,valueQuantity:struct<value:double>," +
        "valueString:string>")))
    assert(narrow.contains("valueQuantity") && narrow.contains("valueString"), narrow)
    assert(!narrow.contains("valueSampledData") && !narrow.contains("valueRatio"), narrow)
    // With no data bound (describe), every slot FHIR declares is read.
    assert(sql(lib, described()).contains("valueSampledData"))
  }

  test("BIND-CONTRACT: the engine reads a view's resource struct as its own, untouched, and derives the subject key") {
    val out = sql(library(define("AllEncounters", retrieve(Encounter))), bound(
      "Patient" -> row("struct<id:string,gender:string>"),
      "Encounter" -> row("struct<id:string,status:string,subject:struct<reference:string>>")))
    // The subject key is the id after the reference's last `/`; the resource passes through, never rebuilt.
    assert(out.contains("substring_index(resource.subject.reference, '/', -1) AS __subject_id"), out)
    assert(out.contains("resource AS __resource"), out)
    assert(!out.contains("named_struct('id'"), s"the mount rebuilds no struct: $out")
    assert(!out.contains("__resource_type") && !out.contains("__resource_id"), s"a resource carries no lineage: $out")
    assert(out.contains("FROM env.data.encounter"), out)
  }

  /** The relation the retrieve `r` of type `rt` reads, as the mount renders it (BIND-CONTRACT). */
  private def mount(r: Retrieve, rt: String, env: SqlEvalEnv): String =
    SqlRender.renderRel(SqlSites.retrieveMount(Some(r), rt, library(), env), 0)

  test("DATA-SUBJECT-KEY, BIND-PREFILTER: a root patient_id is the subject key, and the root dates coarse-filter a dated retrieve") {
    def at(parts: Int*) = DateTimeExpr(parts.map(p => lit("Integer", p.toString)))
    val dated = Retrieve(Encounter, None, None, None, Some("period"),
      Some(IntervalExpr(Some(at(2026, 1, 1)), Some(at(2026, 12, 31, 23, 59)), true, true)))
    val out = mount(dated, "Encounter", bound(
      "Patient" -> row("struct<id:string>"),
      "Encounter" -> row("struct<id:string,period:struct<start:string,end:string>,subject:struct<reference:string>>",
        "patient_id:bigint,min_date:date,max_date:date")))
    assert(out.contains("CAST(patient_id AS STRING) AS __subject_id"), out)
    // Coarse: one day wider than the range on each side. The refine step, the period test, stays above it.
    assert(out.contains("max_date >= DATE'2025-12-31'") && out.contains("min_date <= DATE'2027-01-01'"), out)
    assert(!out.contains("'patient_id'") && !out.contains("'min_date'"), s"the access columns are not part of the resource: $out")
  }

  /** `[Observation] O where O.issued in Interval[2026-01-01, 2026-12-31 23:59]`, as the date pushdown folds it
    * (ARCH-PUSHDOWN): the retrieve carries the range, the point property and its conversion. */
  private val issuedIn2026: Library = {
    def at(parts: Int*) = DateTimeExpr(parts.map(p => lit("Integer", p.toString)))
    library(define("Issued", Retrieve(Observation, None, None, None, Some("issued"),
      Some(IntervalExpr(Some(at(2026, 1, 1)), Some(at(2026, 12, 31, 23, 59)), true, true)),
      datePointConverter = Some("ToDateTime"))))
  }
  private val datedObservations = bound(
    "Patient" -> row("struct<id:string>"),
    "Observation" -> row("struct<id:string,issued:string,subject:struct<reference:string>>",
      "patient_id:string,min_date:date,max_date:date"))

  test("BIND-PREFILTER: a folded date range coarse-filters its relation by the root dates, and the exact test stays above") {
    val out = sql(issuedIn2026, datedObservations)
    // One day wider than the range on each side, so no row the exact `in` keeps is dropped.
    assert(out.contains("max_date >= DATE'2025-12-31'") && out.contains("min_date <= DATE'2027-01-01'"), out)
    // The exact `in` is still applied above the relation, over the issued instant.
    val observations = out.substring(out.indexOf("CREATE OR REPLACE TEMPORARY TABLE Issued"))
    assert(observations.contains(".issued"), out)
  }

  test("BIND-RETRIEVE-REQUEST: a folded date range is the request's date window") {
    val env = datedObservations
    RelationalLowering.lower(issuedIn2026, env)
    val request = env.callSites.values.map(_.request)
      .find(r => r.obj.get("fhirType").exists(_.str == "Observation"))
      .getOrElse(fail(env.callSites.values.map(_.request).mkString(", ")))
    assert(request("dateProperty").str == "issued", request)
    assert(request("dateLow").str == "2026-01-01" && request("dateHigh").str == "2026-12-31T23:59", request)
  }

  test("DATA-SUBJECT-KEY: a Patient view that returns patient_id is keyed on it, not on id") {
    val lib = library(define("Everyone", retrieve("{http://hl7.org/fhir}Patient")))
    val keyed = sql(lib, bound("Patient" -> row("struct<id:string>", "patient_id:string")))
    assert(keyed.contains("CAST(patient_id AS STRING) AS __subject_id"), keyed)
    val plain = sql(lib, bound("Patient" -> row("struct<id:string>")))
    assert(plain.contains("CAST(resource.id AS STRING) AS __subject_id"), plain)
  }

  test("DATA-SUBJECT-KEY: a type with no patient context has a null key, whatever patient_id its view returns") {
    val out = mount(retrieve("{http://hl7.org/fhir}Medication"), "Medication", bound(
      "Patient" -> row("struct<id:string>"), "Medication" -> row("struct<id:string>", "patient_id:string")))
    assert(out.contains("CAST(NULL AS STRING) AS __subject_id"), out)
    assert(!out.contains("CAST(patient_id AS STRING)"), out)
  }

  test("BIND-CONTRACT: a Patient-compartment view with no patient key fails the compile, naming the fix") {
    val ex = intercept[UnsupportedNode](RelationalLowering.lower(library(define("AllEncounters", retrieve(Encounter))),
      bound("Patient" -> row("struct<id:string>"), "Encounter" -> row("struct<id:string,status:string>"))))
    assert(ex.getMessage.contains("has no patient key") && ex.getMessage.contains("`patient_id` column"), ex.getMessage)
  }

  test("DATA-MODEL-SUBSET: a retrieved type with no shape in the request fails the compile") {
    val ex = intercept[UnsupportedNode](RelationalLowering.lower(library(define("AllEncounters", retrieve(Encounter))),
      bound("Patient" -> row("struct<id:string>"))))
    assert(ex.getMessage.contains("[Encounter] has no data shape"), ex.getMessage)
    assert(ex.getMessage.contains("cover Patient"), ex.getMessage)
  }

  test("a retrieve with no data binding fails, naming its site (BIND-CALL-SITE)") {
    val err = intercept[UnsupportedNode](
      RelationalLowering.lower(library(define("AllEncounters", retrieve(Encounter))), stock().copy(data = None)))
    assert(err.getMessage.contains("[Patient] needs data") || err.getMessage.contains("[Encounter] needs data"),
      err.getMessage)
  }

  /** A library whose one define retrieves the Encounters typed "RoutineEncounter", declared with `versions`. */
  private def routine(versions: Option[String]*): Library =
    library(define("Routine", Retrieve(Encounter, None, Some("type"), Some(ValueSetRef("RoutineEncounter", None)), None,
      None))).copy(valueSets = versions.map(v => ValueSetDef("RoutineEncounter", "urn:oid:2.999.1.102", v)))

  test("a code-filtered retrieve reads one keyed value-set relation, selected by canonical id (BIND-CALL-SITE)") {
    val out = sql(routine(None), stock())
    assert(out.contains("FROM acme.data.encounter"), out)
    assert(out.contains("FROM acme.terminology.valueset"), out)
    assert(out.contains("valueset_id = 'urn:oid:2.999.1.102'"), out)
  }

  test("a pinned value set reads only that version's codes, and fails when the relation lacks it (LANG-VALUESET-VERSION)") {
    val out = sql(routine(Some("2025")), stock())
    assert(out.contains("version = '2025'"), out)
    assert(out.contains("has no version \\'2025\\'"), out)
    assert(out.contains("raise_error("), out)
  }

  test("an unpinned value set reads every row but fails when they hold more than one version (LANG-VALUESET-VERSION)") {
    val out = sql(routine(None), stock())
    assert(!out.contains("version = "), out)
    assert(out.contains("size(collect_set(coalesce(version, '')))"), out)
    assert(out.contains("holds several versions"), out)
  }

  test("a value set no relation holds fails, naming the relations (LANG-VALUESET-VERSION)") {
    val out = sql(routine(None), stock())
    assert(out.contains("(count(*) = 0)"), out)
    assert(out.contains("is in no terminology relation the run binds (acme.terminology.valueset)"), out)
  }

  test("a value set declared with two versions fails at compile, naming both (LANG-VALUESET-VERSION)") {
    val err = intercept[UnsupportedNode](sql(routine(Some("2025"), Some("2026")), stock()))
    assert(err.getMessage.contains("declared with different versions (2025, 2026)"), err.getMessage)
    val mixed = intercept[UnsupportedNode](sql(routine(Some("2025"), None), stock()))
    assert(mixed.getMessage.contains("(2025, none)"), mixed.getMessage)
  }

  test("a membership with no terminology binding fails (BIND-CALL-SITE)") {
    val err = intercept[UnsupportedNode](sql(routine(None), stock().copy(terminologyBinding = None)))
    assert(err.getMessage.contains("needs terminology"), err.getMessage)
  }

  test("an ungrouped (Unfiltered) context seeds a single population-wide subject base, no data read") {
    val lib = Library("Test", None, Nil, Nil, Nil, Nil, Nil, Nil, Nil,
      contexts = Seq(ContextDef("Unfiltered")),
      statements = Seq(ExpressionDef("X", Some("Unfiltered"), lit("Integer", "1"))))
    val out = sql(lib, SqlEvalEnv(Context.Unfiltered))
    assert(out.contains("CREATE OR REPLACE TEMP VIEW __frame_base AS"), out)
    assert(out.contains("'*' AS __subject_id"), out)
    assert(out.contains("1 AS __val"), out)
  }
}
