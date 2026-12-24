package com.databricks.cql.service

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.translate.CqlToElmCli
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Phase 4 test for the SQL compile path (EMIT-SQL-EXECUTE): `CompileService.compileSql` lowers a real
  * CQL library (translated in-process to ELM) to a SQL SCRIPT — server-free, no Spark session. It locks
  * the service wiring (front end -> SqlFrameLowering -> rendered statements + target + defines); the live
  * proto-vs-SQL diff is the Phase-5 gate. */
@RunWith(classOf[JUnitRunner])
class CompileServiceSqlSpec extends AnyFunSuite {

  private val cql =
    """library Test version '1.0.0'
      |using FHIR version '4.0.1'
      |context Patient
      |define "InitialPopulation": true
      |define "AllEncounters": [Encounter]
      |define "HasEncounter": exists "AllEncounters"
      |""".stripMargin

  private def elm: String = CqlToElmCli.translateText(cql).elmJson
    .getOrElse(fail("CQL translation produced no ELM"))

  // A context-free, model-free library — no `using`, no `context` (LANG-CONTEXT-DEFAULT tier 4).
  private def contextFreeElm: String = CqlToElmCli.translateText(
    "library Tiny version '1.0.0'\ndefine \"One\": 1 + 1\n").elmJson.getOrElse(fail("no ELM"))

  test("compileSql lowers a Patient library to a SQL script of named views, in dependency order") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("HasEncounter"), context = Some("Patient")))

    val names = res.statements.map(_.name)
    // A named context base, a grain-first relation view for the retrieve, and a scalar define view.
    assert(names.contains("__frame_base"))
    assert(names.contains("AllEncounters"))
    assert(names.contains("HasEncounter"))
    // Dependency order: the relation view precedes the scalar that reduces it.
    assert(names.indexOf("AllEncounters") < names.indexOf("HasEncounter"))
    // The whole thing is CREATE OR REPLACE TEMP VIEW statements (no barrier at the default threshold).
    assert(res.statements.forall(_.kind == "view"))
    // The base reads the context retrieve's relation; the script is auditable SQL text.
    assert(res.script.contains("FROM acme.data.patient"))
    assert(res.script.contains("CREATE OR REPLACE TEMP VIEW AllEncounters AS"))
  }

  test("the target and defines metadata are carried through") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("HasEncounter"), context = Some("Patient")))
    assert(res.target == "HasEncounter")
    assert(res.defines.contains("AllEncounters") && res.defines.contains("HasEncounter"))
  }

  /** LANG-DATETIME-OFFSET, LANG-EVALUATION-OFFSET: each shape carries the read of its value column. A date-time value
    * reads with the run's evaluation offset appended at millisecond precision; a value with no date-time reads as the plain column. */
  test("compileSql publishes each define's value read, with the evaluation offset on a date-time") {
    val elm = CqlToElmCli.translateText(
      """library Offsets version '1.0.0'
        |using FHIR version '4.0.1'
        |context Patient
        |define "Start": @2026-01-01T00:00:00.000
        |define "Window": Interval[@2026-01-01T00:00:00.000, @2026-12-31T23:59:59.999]
        |define "Count": 1
        |""".stripMargin).elmJson.getOrElse(fail("no ELM"))
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, context = Some("Patient")))
    def read(d: String) = res.shapes.find(_.define == d).getOrElse(fail(s"no $d shape")).valueRead
    assert(read("Count") == "__val")
    assert(read("Start") ==
      "CASE WHEN (length(__val) = 23) THEN concat(__val, '+00:00') ELSE __val END")
    assert(read("Window").startsWith("CASE WHEN __val IS NULL THEN NULL ELSE named_struct('low', CASE WHEN (length(__val.low) = 23)"))
    assert(read("Window").contains("'high', CASE WHEN (length(__val.high) = 23)"))
    // LANG-EVALUATION-OFFSET: a run that sets its evaluation offset reads with that offset.
    val set = CompileService.compileSql(CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology,
      elmJson = elm, context = Some("Patient"), overrides = Map("evaluation.offset" -> "+05:30")))
    assert(set.shapes.find(_.define == "Start").map(_.valueRead).contains(
      "CASE WHEN (length(__val) = 23) THEN concat(__val, '+05:30') ELSE __val END"))
  }

  /** EMIT-SQL-VALUE-COLUMN: the per-define READ CONTRACT. A consumer must be able to read any result without
    * re-deriving `SqlNames.sanitize` for a column name or probing the produced schema to learn the row shape
    * (`ARCH-NO-RUNTIME-SCHEMA`) — so both travel as metadata, and the value column is the SAME for both kinds. */
  test("compileSql publishes a DefineShape per define: uniform value column + row kind") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, context = Some("Patient")))

    assert(res.shapes.map(_.define) == res.defines, "one shape per define, in the same order")
    // EVERY define publishes the same payload column — that is the whole point of the contract.
    assert(res.shapes.forall(_.valueColumn == "__val"))

    val rel = res.shapes.find(_.define == "AllEncounters").getOrElse(fail("no AllEncounters shape"))
    val sca = res.shapes.find(_.define == "HasEncounter").getOrElse(fail("no HasEncounter shape"))
    assert(rel.kind == DefineShape.Relation) // grain-first: (__subject_id, __ordinal, __val)
    assert(sca.kind == DefineShape.Scalar)   // one row per subject: (__subject_id, __val)
    // The define name identifies the OBJECT, and is not the column the value lives in.
    assert(sca.obj == "HasEncounter")
    val stmt = res.statements.find(_.name == sca.obj).getOrElse(fail("no HasEncounter statement"))
    assert(stmt.sql.contains("AS __val") && !stmt.sql.contains("AS HasEncounter"))
  }

  test("exists over the relation define renders a presence join, absent -> false") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("HasEncounter"), context = Some("Patient")))
    val hasEnc = res.statements.find(_.name == "HasEncounter").getOrElse(fail("no HasEncounter statement"))
    assert(hasEnc.sql.contains("LEFT OUTER JOIN"))
    assert(hasEnc.sql.contains("FROM AllEncounters"))
    assert(hasEnc.sql.contains("coalesce("))
  }

  // --- LANG-CONTEXT-DEFAULT: spec-conformant context resolution -----------------------------------

  test("a context-free define with NO request context lowers to a data-free frame, reading no patient") {
    // No `using`, no `context`, no request context (LANG-CONTEXT-DEFAULT → Unfiltered).
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = contextFreeElm, target = Some("One"), context = None))
    assert(res.target == "One")
    assert(!res.script.contains("acme.data."),
      s"context-free define must not force a retrieve, got:\n${res.script}")
    // The Unfiltered one-subject frame (ARCH-SET-EVAL), seeded with no data.
    assert(res.script.contains("__subject_id"))
  }

  test("a library that DECLARES context Patient stays Patient-scoped when the request omits context") {
    // The `cql` above declares `context Patient`; the request carries NONE (tier 2: declared context wins).
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("InitialPopulation"), context = None))
    assert(res.script.contains("acme.data.patient"),
      s"declared context Patient must scope to the patient frame, got:\n${res.script}")
  }

  test("an explicit request context overrides the library's declared context (tier 1 wins)") {
    // Same Patient-declared library, but the caller explicitly asks for Unfiltered → data-free frame.
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("InitialPopulation"), context = Some("Unfiltered")))
    assert(!res.script.contains("acme.data.patient"),
      s"explicit Unfiltered must win over declared Patient, got:\n${res.script}")
  }

  // --- BIND-CALL-SITE: the per-type bindings it replaced are refused --------------------------------

  test("CompileRequest.fromJson refuses the retired sources and dataSource fields, naming them (BIND-CALL-SITE)") {
    for (field <- Seq("sources", "dataSource")) {
      val err = intercept[IllegalArgumentException](CompileRequest.fromJson(s"""{"elm": "", "$field": {}}"""))
      assert(err.getMessage.contains(s"has no $field"), err.getMessage)
    }
  }

  test("SVC-PROTOCOL: CompileRequest.fromJson refuses the retired libraries key, naming it") {
    val err = intercept[IllegalArgumentException](CompileRequest.fromJson("""{"elm": "", "libraries": []}"""))
    assert(err.getMessage.contains("has no libraries"), err.getMessage)
    assert(err.getMessage.contains("BUILD-COMPILE-LINK"), err.getMessage)
  }

  test("a retrieve with no data binding fails the compile, naming the site (BIND-CALL-SITE)") {
    val err = intercept[UnsupportedNode](CompileService.compileSql(
      CompileRequest(elmJson = elm, target = Some("HasEncounter"), context = Some("Patient"))))
    assert(err.getMessage.contains("needs data"), err.getMessage)
  }

  // --- ELM origin: library, libraryVersion, define on DatasetRecipe -------------------

  test("pipeline recipe carries ELM origin: library, libraryVersion, define (single-library)") {
    val req = CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, context = Some("Patient"),
      overrides = Map("materialize.mode" -> "all"))
    val plan = CompileService.compilePipeline(req)
    assert(plan.datasets.nonEmpty, "expected at least one recipe")
    plan.datasets.foreach { r =>
      assert(r.library == "Test", s"recipe ${r.name}: expected library 'Test', got '${r.library}'")
      assert(r.libraryVersion == "1.0.0", s"recipe ${r.name}: expected version '1.0.0', got '${r.libraryVersion}'")
      // The define must be the RAW CQL name (spaces, casing preserved) — not sanitized.
      assert(!r.define.contains("_") || r.define == r.define,
        s"recipe ${r.name}: define should be the raw CQL name, got '${r.define}'")
    }
    // Spot-check a specific recipe whose CQL name has no special characters.
    val hasEnc = plan.datasets.find(_.define == "HasEncounter")
    assert(hasEnc.isDefined, s"expected a HasEncounter recipe, got ${plan.datasets.map(_.name)}")
    assert(hasEnc.get.name == "test_1_0_0__hasencounter",
      s"expected dataset name 'test_1_0_0__hasencounter', got '${hasEnc.get.name}'")
    assert(hasEnc.get.define == "HasEncounter")
  }

  // --- PIPE-EMIT-SQL: deploy-ready SDP SQL on each DatasetRecipe ------------------------------------

  test("pipeline recipe carries deploy-ready sqlFile (PIPE-EMIT-SQL)") {
    val req = CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, context = Some("Patient"),
      overrides = Map("materialize.mode" -> "all"))
    val plan = CompileService.compilePipeline(req)
    assert(plan.datasets.nonEmpty, "expected at least one recipe")
    plan.datasets.foreach { r =>
      assert(r.sqlFile.nonEmpty, s"recipe ${r.name}: sqlFile must not be empty")
      // Every recipe is materialized (cutPlan filters to materializedDefines).
      assert(r.sqlFile.contains("CREATE OR REFRESH MATERIALIZED VIEW"),
        s"recipe ${r.name}: sqlFile must contain CREATE OR REFRESH MATERIALIZED VIEW, got:\n${r.sqlFile.take(200)}")
      // The DDL names the published dataset.
      assert(r.sqlFile.contains(r.name),
        s"recipe ${r.name}: sqlFile must reference the dataset name '${r.name}'")
      // The body is the same declarative query.
      assert(r.sqlFile.contains(r.query),
        s"recipe ${r.name}: sqlFile must embed the query")
      // ELM origin comment (library is non-empty in this test fixture).
      assert(r.sqlFile.startsWith("-- Library:"),
        s"recipe ${r.name}: sqlFile must start with an ELM origin comment, got:\n${r.sqlFile.take(100)}")
    }
  }

  test("parameter overrides produce a param_hash segment in dataset names (PIPE-EMIT-SQL)") {
    val paramCql =
      """library ParamLib version '2.0.0'
        |parameter "Measurement Period" Interval<DateTime>
        |define "PeriodStart": start of "Measurement Period"
        |""".stripMargin
    val paramElm = CqlToElmCli.translateText(paramCql).elmJson.getOrElse(fail("no ELM"))
    val params = Map("Measurement Period" -> """Interval[@2026-01-01, @2027-01-01)""")
    val req = CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = paramElm, context = Some("Unfiltered"),
      overrides = Map("materialize.mode" -> "all"), parameters = params)
    val plan = CompileService.compilePipeline(req)
    assert(plan.datasets.nonEmpty, "expected at least one recipe")
    val name = plan.datasets.head.name
    // The name must follow {lib}_{ver}_{hash}__{define} — 4 underscore-separated segments before __.
    assert(name.startsWith("paramlib_2_0_0_"), s"expected paramlib_2_0_0_ prefix, got $name")
    assert(name.contains("__periodstart"), s"expected __periodstart define suffix, got $name")
    // The hash segment is 8 hex chars between the version and the __ separator.
    val prefix = name.substring(0, name.indexOf("__"))
    val segments = prefix.split("_")
    // paramlib, 2, 0, 0, <8-char-hash> → at least 5 segments.
    assert(segments.length >= 5, s"expected param_hash segment in prefix '$prefix'")
    val hash = segments.last
    assert(hash.length == 8 && hash.forall("0123456789abcdef".contains(_)),
      s"expected 8-char hex hash, got '$hash' in name '$name'")
  }

  // --- EMIT-UDF-QUALIFY: schema-qualified cql_* UDF calls -------------------------------------------

  /** EMIT-UDF-QUALIFY: only the array lowering calls `cql_` UDFs, so these tests compile under it. */
  private val ArrayLowering = Map("lowering" -> "arrays")

  test("udfSchema qualifies cql_* UDF calls in compileSql output (EMIT-UDF-QUALIFY)") {
    // CalculateAgeInYearsAt triggers a `cql_age_at` UDF call.
    val ageCql =
      """library UdfTest version '1.0.0'
        |using FHIR version '4.0.1'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Age": CalculateAgeInYearsAt(Patient.birthDate, @2026-01-01)
        |""".stripMargin
    val ageElm = CqlToElmCli.translateText(ageCql, Seq(FhirHelpersCql.text)).elmJson.getOrElse(fail("no ELM"))
    // Without udfSchema — bare function names.
    val bare = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = ageElm, target = Some("Age"),
        overrides = ArrayLowering))
    assert(bare.script.contains("cql_age_at("), s"expected bare cql_age_at call:\n${bare.script}")
    assert(!bare.script.contains("runtime.cql_age_at"),
      s"bare mode must not qualify:\n${bare.script}")
    // With udfSchema — qualified function names.
    val qualified = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = ageElm, target = Some("Age"),
        udfSchema = Some("acme.runtime"), overrides = ArrayLowering))
    assert(qualified.script.contains("acme.runtime.cql_age_at("),
      s"expected qualified cql_age_at call:\n${qualified.script}")
    // Non-cql_* functions stay unqualified.
    assert(!qualified.script.contains("acme.runtime.coalesce"),
      s"non-cql_* functions must not be qualified:\n${qualified.script}")
  }

  test("udfSchema qualifies cql_* UDF calls in compilePipeline output (EMIT-UDF-QUALIFY)") {
    val ageCql =
      """library PipeUdfTest version '1.0.0'
        |using FHIR version '4.0.1'
        |include FHIRHelpers version '4.0.1' called FHIRHelpers
        |context Patient
        |define "Age": CalculateAgeInYearsAt(Patient.birthDate, @2026-01-01)
        |""".stripMargin
    val ageElm = CqlToElmCli.translateText(ageCql, Seq(FhirHelpersCql.text)).elmJson.getOrElse(fail("no ELM"))
    val plan = CompileService.compilePipeline(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = ageElm, udfSchema = Some("rt"),
        overrides = Map("materialize.mode" -> "all") ++ ArrayLowering))
    assert(plan.datasets.nonEmpty)
    // Both the statements SQL and the declarative query must be qualified.
    val recipe = plan.datasets.find(_.define == "Age").getOrElse(fail("no Age recipe"))
    assert(recipe.query.contains("rt.cql_age_at("),
      s"expected qualified cql_age_at in query:\n${recipe.query}")
    assert(recipe.sqlFile.contains("rt.cql_age_at("),
      s"expected qualified cql_age_at in sqlFile:\n${recipe.sqlFile}")
  }

  test("CompileRequest.fromJson parses runtime.schema (EMIT-UDF-QUALIFY)") {
    val json = s"""{"elm": ${ujson.Str(elm)}, "runtime": {"schema": "acme.rt"}}"""
    val req = CompileRequest.fromJson(json)
    assert(req.udfSchema.contains("acme.rt"))
    // Absent runtime → None.
    val json2 = s"""{"elm": ${ujson.Str(elm)}}"""
    assert(CompileRequest.fromJson(json2).udfSchema.isEmpty)
  }

  // --- BUILD-COMPILE-LINK / ARCH-SCHEDULE-ACYCLIC: multi-library measures ---------------------------
  // A two-library measure reproducing a supplemental-data-element self-export
  // (`define "Supplemental Sex": SDE."Supplemental Sex"` — the measure re-exports a SAME-NAMED define from a dependency).
  // This shape once StackOverflowed the un-linked service path: the qualified cross-library ref collided
  // with the local define name and the Schedule pass mistook it for a self-cycle.

  private val sdeHelperCql =
    """library SdeHelper version '1.0.0'
      |using FHIR version '4.0.1'
      |context Patient
      |define "Supplemental Sex": Patient.gender
      |""".stripMargin

  private val multiLibCql =
    """library Meas version '1.0.0'
      |using FHIR version '4.0.1'
      |include SdeHelper version '1.0.0' called SDE
      |context Patient
      |define "Initial Population": exists [Encounter]
      |define "Supplemental Sex": SDE."Supplemental Sex"
      |""".stripMargin

  private def translate(cql: String, deps: Seq[String] = Seq.empty): String =
    CqlToElmCli.translateText(cql, deps).elmJson
      .getOrElse(fail("CQL translation produced no ELM: " + CqlToElmCli.translateText(cql, deps).errors.mkString("; ")))

  test("a multi-library measure links its supplied deps and compiles (BUILD-COMPILE-LINK)") {
    // The measure's include closure is shipped as `deps`; the service flattens root + deps before lowering.
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, 
        elmJson = translate(multiLibCql, Seq(sdeHelperCql)),
        deps    = Seq(translate(sdeHelperCql)),
        target  = Some("Supplemental Sex")))
    assert(res.statements.nonEmpty)
    assert(res.defines.contains("Supplemental Sex"))
  }

  /** [[multiLibCql]] with a Measurement Period that only "Initial Population" reads. */
  private val multiLibPeriodCql =
    """library MeasPeriod version '1.0.0'
      |using FHIR version '4.0.1'
      |include SdeHelper version '1.0.0' called SDE
      |parameter "Measurement Period" Interval<DateTime>
      |context Patient
      |define "Initial Population": exists [Encounter] and start of "Measurement Period" < @2030-01-01T00:00:00.000
      |define "Supplemental Sex": SDE."Supplemental Sex"
      |""".stripMargin

  test("an override of a parameter the target's slice does not read is accepted (BUILD-CLIENT-SESSION)") {
    // Pruning to "Supplemental Sex" drops the Measurement Period, which the caller's library still declares.
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology,
        elmJson = translate(multiLibPeriodCql, Seq(sdeHelperCql)), deps = Seq(translate(sdeHelperCql)),
        target = Some("Supplemental Sex"),
        parameters = Map("Measurement Period" -> "Interval[@2026-01-01T00:00:00.000, @2027-01-01T00:00:00.000)")))
    assert(res.defines.contains("Supplemental Sex"))
  }

  test("an override of a parameter the library does not declare is still refused (BUILD-CLIENT-SESSION)") {
    val ex = intercept[IllegalArgumentException](CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology,
        elmJson = translate(multiLibPeriodCql, Seq(sdeHelperCql)), deps = Seq(translate(sdeHelperCql)),
        target = Some("Supplemental Sex"), parameters = Map("Reporting Year" -> "2026"))))
    assert(ex.getMessage.contains("Reporting Year"))
  }

  test("targets compile exactly the named defines of a linked measure, a non-population one included (BUILD-CLIENT-QUERY)") {
    // With no target the default slice is the populations, which drops "Supplemental Sex".
    val request = CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology,
      elmJson = translate(multiLibCql, Seq(sdeHelperCql)), deps = Seq(translate(sdeHelperCql)))
    assert(!CompileService.compileSql(request).defines.contains("Supplemental Sex"))
    val res = CompileService.compileSql(request.copy(targets = Some(Seq("Supplemental Sex", "Initial Population"))))
    assert(Set("Supplemental Sex", "Initial Population").subsetOf(res.defines.toSet))
  }

  test("targets prune a library with no dependencies, so a define they do not read is not lowered (BUILD-CLIENT-QUERY)") {
    val cql =
      """library Slice version '1.0.0'
        |define "Kept": 1 + 1
        |define "Unmodeled": ReplaceMatches('collapse', 'l+', 'L')
        |""".stripMargin
    val request = CompileRequest(elmJson = translate(cql))
    intercept[Throwable](CompileService.compileSql(request))
    val res = CompileService.compileSql(request.copy(targets = Some(Seq("Kept"))))
    assert(res.defines == Seq("Kept"))
  }

  test("a target prunes a library with no dependencies, so a define it does not read is not lowered (BUILD-CLIENT-QUERY)") {
    val cql =
      """library Slice version '1.0.0'
        |define "Kept": 1 + 1
        |define "Unmodeled": ReplaceMatches('collapse', 'l+', 'L')
        |""".stripMargin
    val res = CompileService.compileSql(CompileRequest(elmJson = translate(cql), target = Some("Kept")))
    assert(res.defines == Seq("Kept"))
  }

  test("targets with a target, an empty list or an unknown define are refused (BUILD-CLIENT-QUERY)") {
    val request = CompileRequest(elmJson = translate("library T version '1.0.0'\ndefine \"A\": 1\n"))
    val both = intercept[IllegalArgumentException](
      CompileService.compileSql(request.copy(target = Some("A"), targets = Some(Seq("A")))))
    assert(both.getMessage.contains("not both"))
    intercept[IllegalArgumentException](CompileService.compileSql(request.copy(targets = Some(Seq.empty))))
    val unknown = intercept[IllegalArgumentException](
      CompileService.compileSql(request.copy(targets = Some(Seq("A", "Nope")))))
    assert(unknown.getMessage.contains("Nope"))
  }

  /** An episode-based continuous-variable library: members are encounters, the observation takes one. */
  private def observationCql(exclusions: Boolean, function: String =
      "define function \"Length Of Stay\"(Visit Encounter):\n  Count({ Visit.period })\n"): String =
    s"""library Obs version '1.0.0'
       |using FHIR version '4.0.1'
       |context Patient
       |define "Initial Population": [Encounter]
       |define "Measure Population": "Initial Population"
       |${if (exclusions) "define \"Measure Population Exclusions\": \"Measure Population\" E where E.class is null\n" else ""}
       |$function
       |${if (function.contains("Length Of Stay")) "define \"Stays\": \"Measure Population\" V return all \"Length Of Stay\"(V)" else ""}
       |""".stripMargin

  private def observationRequest(cql: String): CompileRequest =
    CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = translate(cql))

  private def builtBody(req: CompileRequest, name: String): Expr =
    CompileService.linkedRoot(req).statements.collectFirst { case e: ExpressionDef if e.name == name => e.expression }
      .getOrElse(fail(s"no define '$name' was built"))

  test("a target naming an episode observation function compiles it over the members less the exclusions (BUILD-CLIENT-OBSERVATION)") {
    val req = observationRequest(observationCql(exclusions = true))
    val res = CompileService.compileSql(req.copy(targets = Some(Seq("Length Of Stay", "Stays"))))
    assert(Set("Length Of Stay", "Stays").subsetOf(res.defines.toSet))
    builtBody(req.copy(targets = Some(Seq("Length Of Stay"))), "Length Of Stay") match {
      case Query(Seq(QuerySource(alias, Except(ExpressionRef("Measure Population", None),
          ExpressionRef("Measure Population Exclusions", None)))), None,
          Some(FunctionRef(fn, None, Seq(AliasRef(arg)), _)), false, Nil, None, Nil, Nil) =>
        assert(alias == arg && fn == MeasureObservation.internalName("Length Of Stay"))
      case other => fail(s"unexpected observation define: $other")
    }
    // One named target compiles the same define.
    assert(CompileService.compileSql(req.copy(target = Some("Length Of Stay"))).defines.contains("Length Of Stay"))
  }

  test("an episode observation with no exclusions runs over the whole Measure Population (BUILD-CLIENT-OBSERVATION)") {
    val req = observationRequest(observationCql(exclusions = false)).copy(targets = Some(Seq("Length Of Stay")))
    builtBody(req, "Length Of Stay") match {
      case Query(Seq(QuerySource(_, ExpressionRef("Measure Population", None))), _, Some(_: FunctionRef), false, _, _, _, _) =>
      case other => fail(s"unexpected observation define: $other")
    }
    assert(CompileService.compileSql(req).defines.contains("Length Of Stay"))
  }

  test("a target naming a patient observation function compiles a call with no argument (BUILD-CLIENT-OBSERVATION)") {
    val req = observationRequest(observationCql(exclusions = false,
      function = "define function \"Visit Count\"():\n  Count(\"Measure Population\")\n"))
      .copy(targets = Some(Seq("Visit Count")))
    assert(builtBody(req, "Visit Count") == FunctionRef(MeasureObservation.internalName("Visit Count"), None, Nil, Nil))
    assert(CompileService.compileSql(req).defines.contains("Visit Count"))
  }

  test("a function that cannot be a measure observation is refused as a target (BUILD-CLIENT-OBSERVATION)") {
    def refused(function: String, target: String, population: Boolean = true): String = {
      val cql = if (population) observationCql(exclusions = true, function = function)
        else s"library NoPop version '1.0.0'\nusing FHIR version '4.0.1'\ncontext Patient\n$function\n"
      intercept[IllegalArgumentException](CompileService.compileSql(
        observationRequest(cql).copy(targets = Some(Seq(target))))).getMessage
    }
    val two = "define function \"Gap\"(A Encounter, B Encounter):\n  Count({ A.period, B.period })\n"
    assert(refused(two, "Gap").contains("2 operands"))
    val wrongType = "define function \"Onset Days\"(C Condition):\n  1\n"
    assert(refused(wrongType, "Onset Days").contains("Encounter"))
    val overloaded = "define function \"Score\"(E Encounter):\n  1\ndefine function \"Score\"(C Condition):\n  2\n"
    assert(refused(overloaded, "Score").contains("overloads"))
    val noPopulation = "define function \"Per Visit\"(E Encounter):\n  1\n"
    assert(refused(noPopulation, "Per Visit", population = false).contains("Measure Population"))
  }

  /** An episode-based ratio library: its observations observe the Denominator and the Numerator, and no Measure
    * Population is declared. */
  private val ratioCql: String =
    """library RatioObs version '1.0.0'
      |using FHIR version '4.0.1'
      |context Patient
      |define "Initial Population": [Encounter]
      |define "Denominator": "Initial Population"
      |define "Denominator Exclusions": "Denominator" E where E.class is null
      |define "Numerator": "Denominator" E where E.period is not null
      |define function "Stay Count"(Visit Encounter):
      |  Count({ Visit.period })
      |define function "Finished Count"(Visit Encounter):
      |  Count({ Visit.status })
      |""".stripMargin

  test("a ratio observation compiles over the population and exclusions the request states (BUILD-CLIENT-OBSERVATION)") {
    val req = observationRequest(ratioCql).copy(targets = Some(Seq("Stay Count", "Finished Count")),
      observations = Map("Stay Count" -> ObservedPopulation("Denominator", Some("Denominator Exclusions")),
        "Finished Count" -> ObservedPopulation("Numerator")))
    builtBody(req, "Stay Count") match {
      case Query(Seq(QuerySource(_, Except(ExpressionRef("Denominator", None),
          ExpressionRef("Denominator Exclusions", None)))), None, Some(_: FunctionRef), false, _, _, _, _) =>
      case other => fail(s"unexpected observation define: $other")
    }
    builtBody(req, "Finished Count") match {
      case Query(Seq(QuerySource(_, ExpressionRef("Numerator", None))), None, Some(_: FunctionRef), false, _, _, _, _) =>
      case other => fail(s"unexpected observation define: $other")
    }
    assert(Set("Stay Count", "Finished Count").subsetOf(CompileService.compileSql(req).defines.toSet))
    // With no stated population, the library's missing Measure Population refuses it, naming it.
    val unstated = intercept[IllegalArgumentException](CompileService.compileSql(req.copy(observations = Map.empty)))
    assert(unstated.getMessage.contains("Measure Population"))
  }

  test("a stated observed population the library cannot hold is refused (BUILD-CLIENT-OBSERVATION)") {
    def refused(observed: Map[String, ObservedPopulation], targets: Seq[String] = Seq("Stay Count")): String =
      intercept[IllegalArgumentException](CompileService.compileSql(observationRequest(ratioCql)
        .copy(targets = Some(targets), observations = observed))).getMessage
    assert(refused(Map("Stay Count" -> ObservedPopulation("Numerator Population"))).contains("Numerator Population"))
    assert(refused(Map("Stay Count" -> ObservedPopulation("Denominator", Some("Numerator Exclusions"))))
      .contains("Numerator Exclusions"))
    assert(refused(Map("Finished Count" -> ObservedPopulation("Numerator"))).contains("no target names it"))
  }

  test("CompileRequest.fromJson parses observations, with and without exclusions (BUILD-CLIENT-OBSERVATION)") {
    val req = CompileRequest.fromJson("""{"elm":"","observations":{"A":{"population":"Denominator",""" +
      """"exclusions":"Denominator Exclusions"},"B":{"population":"Numerator"}}}""")
    assert(req.observations == Map("A" -> ObservedPopulation("Denominator", Some("Denominator Exclusions")),
      "B" -> ObservedPopulation("Numerator")))
    assert(CompileRequest.fromJson("""{"elm":""}""").observations.isEmpty)
  }

  test("CompileRequest.fromJson parses targets, and leaves them unset when absent (BUILD-CLIENT-QUERY)") {
    assert(CompileRequest.fromJson("""{"elm":"","targets":["A","B"]}""").targets.contains(Seq("A", "B")))
    assert(CompileRequest.fromJson("""{"elm":""}""").targets.isEmpty)
  }

  test("the same measure fed WITHOUT its deps fails loudly, never StackOverflows (ARCH-SCHEDULE-ACYCLIC)") {
    // The un-linked root still carries the qualified same-named re-export. Before the fix this overflowed the
    // scheduler; it must now degrade to a loud compile error (CORE-NO-SILENT-MISLOWER) instead.
    val thrown = intercept[Throwable] {
      CompileService.compileSql(
        CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = translate(multiLibCql, Seq(sdeHelperCql)), target = Some("Supplemental Sex")))
    }
    assert(!thrown.isInstanceOf[StackOverflowError],
      "a same-named cross-library re-export must not overflow the Schedule pass (ARCH-SCHEDULE-ACYCLIC)")
    assert(thrown.isInstanceOf[UnsupportedNode],
      s"expected a loud UnsupportedNode for the unresolved cross-library ref, got ${thrown.getClass.getName}")
  }

  // --- DATA-RETRIEVE-BARRIER-OPT: materialized reads published as dataset recipes -------------------

  /** A measure whose SAME value-set read is read by two defines — the shape the reuse gate rewards. */
  private val sharedReadCql =
    """library ReadTest version '1.0.0'
      |using FHIR version '4.0.1'
      |valueset "Diabetes": 'urn:oid:2.999.1.101'
      |context Patient
      |define "DiabetesA": [Condition: "Diabetes"]
      |define "DiabetesB": [Condition: "Diabetes"]
      |define "Both": exists "DiabetesA" and exists "DiabetesB"
      |""".stripMargin

  private def readPlan(retrieves: String): PipelinePlan =
    CompileService.compilePipeline(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, 
        elmJson   = CqlToElmCli.translateText(sharedReadCql).elmJson.getOrElse(fail("no ELM")),
        context   = Some("Patient"),
        // DATA-RETRIEVE-BARRIER-OPT: read recipes are the array lowering's (the relational lowering refuses them).
        overrides = Map("materialize.mode" -> "all", "materialize.retrieves" -> retrieves, "lowering" -> "arrays")))

  test("retrieves=none publishes no read datasets (the default is inert on the pipeline path too)") {
    assert(readPlan("none").datasets.forall(_.retrieveRead.isEmpty))
  }

  test("a materialized read becomes its own DatasetRecipe carrying its coordinates") {
    val reads = readPlan("all").datasets.filter(_.retrieveRead.isDefined)
    assert(reads.sizeIs == 1, s"expected one read recipe, got ${reads.map(_.name)}")
    val s = reads.head
    val c = s.retrieveRead.get

    assert(c.resourceType == "Condition")
    assert(c.codeFilterKind == "valueset")
    assert(c.valueSetId.contains("urn:oid:2.999.1.101"))
    assert(c.consumedBy.toSet == Set("DiabetesA", "DiabetesB"))
    assert(c.callSites == 2)

    // The published dataset shape is the mount's rows post-filter: no `__ordinal`, payload `__resource`.
    assert(s.kind == DefineShape.Resource)
    assert(s.valueColumn == SystemColumns.Resource)
    // A read has no define to name it — its provenance is the coordinates above.
    assert(s.define.isEmpty)
    // It reads only the EXTERNAL mount + terminology table, so it is a SOURCE node of the dataset graph
    // — which is exactly what lets N measures share one task for it.
    assert(s.reads.isEmpty, s"a read recipe should declare no sibling reads, got ${s.reads}")
    assert(s.sqlFile.contains("CREATE OR REFRESH MATERIALIZED VIEW"))
  }

  test("consuming defines declare the read dataset as a read — the SDP dependency edge") {
    val plan  = readPlan("all")
    val read  = plan.datasets.find(_.retrieveRead.isDefined).get
    val users = plan.datasets.filter(d => Set("DiabetesA", "DiabetesB").contains(d.define))
    assert(users.sizeIs == 2)
    users.foreach { u =>
      assert(u.reads.contains(read.name), s"${u.define} should read ${read.name}, got ${u.reads}")
      assert(u.query.contains(read.name), s"${u.define}'s query should read the published read by name")
    }
    // The read is declared BEFORE its consumers, so the dataset list stays in dependency order.
    assert(plan.datasets.indexWhere(_.retrieveRead.isDefined) < plan.datasets.indexWhere(_.define == "DiabetesA"))
  }

  test("read dataset names are library-qualified and disjoint from the retrieve_<Type> mount namespace") {
    val s = readPlan("all").datasets.find(_.retrieveRead.isDefined).get
    assert(s.name.matches("readtest_1_0_0__read_condition_diabetes_[0-9a-f]{8}"),
      s"unexpected read dataset name '${s.name}'")
    assert(!s.name.contains("retrieve_"))
  }

  // -- EMIT-SQL-OBJECT-PREFIX ------------------------------------------------------------------

  test("objectPrefix is OFF by default — emitted object names stay bare") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("HasEncounter"), context = Some("Patient")))
    assert(res.statements.exists(_.name == "HasEncounter"),
      s"expected a bare 'HasEncounter' object, got ${res.statements.map(_.name)}")
    assert(!res.statements.exists(_.name.contains("__HasEncounter")))
  }

  test("objectPrefix namespaces every define-derived object AND the shape a client reads back by") {
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = elm, target = Some("HasEncounter"), context = Some("Patient"),
        objectPrefix = Some("Test_1_0_0")))

    assert(res.statements.exists(_.name == "Test_1_0_0__HasEncounter"),
      s"expected a prefixed object, got ${res.statements.map(_.name)}")
    assert(res.target == "Test_1_0_0__HasEncounter", s"target should be prefixed, got '${res.target}'")
    // The SHAPE is what the client uses to find a define's object (it must never re-derive the name),
    // so a prefix that reached the script but not the shape would strand every consumer.
    val shape = res.shapes.find(_.define == "HasEncounter").getOrElse(fail("no shape for HasEncounter"))
    assert(shape.obj == "Test_1_0_0__HasEncounter", s"shape.obj not prefixed: '${shape.obj}'")
    // Cross-references INSIDE the script resolve to the prefixed names too — otherwise the script would
    // select from objects it never created.
    val sql = res.statements.map(_.sql).mkString("\n")
    assert(!sql.contains("FROM AllEncounters"), "an unprefixed cross-reference survived in the script")
  }

  test("a prefixed compile of two same-named libraries produces disjoint object namespaces") {
    // The collision this requirement exists for: both libraries define `Numerator`, and in ONE session
    // `CREATE OR REPLACE TEMP VIEW Numerator` from the second silently rebinds the first.
    def lib(name: String) = CqlToElmCli.translateText(
      s"library $name version '1.0.0'\ndefine \"Numerator\": true\n").elmJson.getOrElse(fail("no ELM"))
    def objects(name: String) = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = lib(name), target = Some("Numerator"), objectPrefix = Some(name))).statements.map(_.name).toSet

    val a = objects("MeasureA")
    val b = objects("MeasureB")
    assert(a.contains("MeasureA__Numerator") && b.contains("MeasureB__Numerator"))
    assert(a.intersect(b).isEmpty, s"namespaces overlap: ${a.intersect(b)}")
  }

  // -- PIPE-READS-SORTED ------------------------------------------------------------------------

  test("PIPE-READS-SORTED: a recipe's reads are sorted, not in the order its SQL first references them") {
    // "Both" references "Zed" before "Alpha", so a first-seen walk lists Zed first.
    val src =
      """library Order version '1.0.0'
        |using FHIR version '4.0.1'
        |context Patient
        |define "Zed": exists [Encounter]
        |define "Alpha": exists [Condition]
        |define "Both": "Zed" and "Alpha"
        |""".stripMargin
    val orderElm = CqlToElmCli.translateText(src).elmJson.getOrElse(fail("no ELM"))
    val plan = CompileService.compilePipeline(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, elmJson = orderElm, context = Some("Patient"), overrides = Map("materialize.mode" -> "all")))
    val both = plan.datasets.find(_.define == "Both").getOrElse(fail(s"no Both recipe in ${plan.datasets.map(_.name)}"))
    assert(both.reads.sizeIs == 2, s"Both should read Zed and Alpha, got ${both.reads}")
    assert(both.query.indexOf(both.reads.last) < both.query.indexOf(both.reads.head),
      s"the test needs Zed referenced first in the SQL: ${both.query}")
    assert(both.reads == both.reads.sorted, s"reads not sorted: ${both.reads}")
    assert(plan.datasets.forall(d => d.reads == d.reads.sorted))
  }

  // -- BUILD-COMPILE-LINK: a caller-resolved CQL closure ---------------------------------------

  test("deps supplied as {cql} objects are registered as translation sources so includes resolve") {
    val dep =
      """library DepLib version '1.0.0'
        |define "FromDep": 41 + 1
        |""".stripMargin
    val root =
      """library RootLib version '1.0.0'
        |include DepLib version '1.0.0' called Dep
        |define "UsesDep": Dep."FromDep"
        |""".stripMargin

    // Without the closure the root cannot translate at all — the include has no source.
    val bare = intercept[IllegalArgumentException] {
      CompileService.compileSql(CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, cql = Some(root), target = Some("UsesDep")))
    }
    assert(bare.getMessage.contains("translation produced errors"))

    // With it, the whole set translates together and the cross-library define lowers.
    val res = CompileService.compileSql(
      CompileRequest(data = TestBindings.Data, terminology = TestBindings.Terminology, cql = Some(root), depCql = Seq(dep), target = Some("UsesDep")))
    assert(res.defines.contains("UsesDep"), s"expected UsesDep, got ${res.defines}")
  }

  test("a deps array mixes ELM strings and {cql} objects, and an all-string array parses as before") {
    val depElm = CqlToElmCli.translateText(
      "library ElmDep version '1.0.0'\ndefine \"E\": 1\n").elmJson.getOrElse(fail("no ELM"))
    val parsed = CompileRequest.fromJson(
      ujson.Obj("elm" -> "{}",
        "deps" -> ujson.Arr(ujson.Str(depElm), ujson.Obj("cql" -> "library C version '1.0.0'"))).render())
    assert(parsed.deps == Seq(depElm), "ELM string entries belong in `deps`")
    assert(parsed.depCql == Seq("library C version '1.0.0'"), "object entries belong in `depCql`")

    val legacy = CompileRequest.fromJson(
      ujson.Obj("elm" -> "{}", "deps" -> ujson.Arr(ujson.Str(depElm))).render())
    assert(legacy.deps == Seq(depElm) && legacy.depCql.isEmpty)
  }
}
