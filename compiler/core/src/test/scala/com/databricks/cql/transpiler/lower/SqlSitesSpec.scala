package com.databricks.cql.transpiler.lower

import com.databricks.cql.env.{Config, Context, DataBinding, RetrieveRelation, TerminologyBinding}
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** BIND-RETRIEVE-REQUEST: the request a retrieve call site carries ([[SqlSites.retrieveCall]]): its value set or direct
  * codes, its folded date window, and the parameters of the define it is in. */
@RunWith(classOf[JUnitRunner])
class SqlSitesSpec extends AnyFunSuite {

  private val Encounter = "{http://hl7.org/fhir}Encounter"
  private def retrieve(dataType: String, codeProperty: Option[String] = None, codes: Option[Expr] = None,
                       dateProperty: Option[String] = None, dateRange: Option[Expr] = None): Retrieve =
    Retrieve(dataType, None, codeProperty, codes, dateProperty, dateRange)

  private def lit(t: String, v: String): Literal = Literal(s"{urn:hl7-org:elm-types:r1}$t", Some(v))

  /** BIND-CALL-SITE: every retrieve bound by rule to `acme.data.<type>`, every value set to one relation. */
  private def env(): SqlEvalEnv =
    SqlEvalEnv(context = Context.Patient, config = Config.defaults,
      data = Some(DataBinding(Some(DataBinding.Rule("acme.data")), Map.empty, com.databricks.cql.TestFixtures.stockShapes)),
      terminologyBinding = Some(TerminologyBinding(Some(Seq(RetrieveRelation("acme.terminology.valueset"))), Map.empty)))

  private val lib: Library = Library("Test", None, Nil, Nil, Nil, Nil,
    valueSets = Seq(ValueSetDef("RoutineEncounter", "urn:oid:2.999.1.102", None)),
    codes = Nil, concepts = Nil, contexts = Nil, statements = Nil)

  /** A retrieve lowered inside define `D`, which uses every parameter `l` declares (EMIT-ROOT-INDEPENDENT). */
  private def scoped(l: Library): SqlEvalEnv =
    env().copy(currentDefine = Some("D"), defineParameters = Map("D" -> l.parameters.map(p => p.name -> p)))

  test("a bare retrieve's request has every predicate absent (BIND-RETRIEVE-REQUEST)") {
    val req = SqlSites.retrieveCall(None, "Encounter", lib, env()).requestJson
    assert(req("valueSet").isNull && req("codes").arr.isEmpty && req("dateProperty").isNull &&
      req("dateLow").isNull && req("dateHigh").isNull && req("parameters").obj.isEmpty)
  }

  test("EMIT-ROOT-INDEPENDENT: retrieveCall names no library, and passes only the current define's parameters") {
    val libV = lib.copy(version = Some("1.2.000"))
    val req = SqlSites.retrieveCall(None, "Encounter", libV, env()).requestJson
    assert(!ujson.write(req).contains("Test"))
    // The context base belongs to no define, so its parameters map is empty.
    assert(req("parameters").obj.isEmpty)
  }

  test("retrieveCall carries literal parameter defaults in its request (BIND-RETRIEVE-REQUEST)") {
    val dt = "{urn:hl7-org:elm-types:r1}DateTime"
    val mp = IntervalExpr(Some(Literal(dt, Some("2026-01-01"))), Some(Literal(dt, Some("2026-12-31"))),
      lowClosed = true, highClosed = false)
    val libP = lib.copy(parameters = Seq(
      ParameterDef("Measurement Period", Some("Interval<DateTime>"), Some(mp)),
      ParameterDef("Threshold", Some("Integer"), Some(Literal("{urn:hl7-org:elm-types:r1}Integer", Some("40"))))))
    val out = SqlSites.retrieveCall(None, "Encounter", libP, scoped(libP)).requestJson("parameters")
    // An INTERVAL default lands as a `{low, high}` object with its closure, a scalar as its string — one open
    // container keyed by the CQL name, spaces and all.
    assert(out == ujson.Obj(
      "Measurement Period" -> ujson.Obj("low" -> "2026-01-01", "lowClosed" -> true, "high" -> "2026-12-31",
        "highClosed" -> false),
      "Threshold" -> "40"))
  }

  test("retrieveCall carries DIRECT codes, with no value set") {
    val libC = lib.copy(codes = Seq(CodeDef("Aspirin", "1191", Some("RxNorm"))),
      codeSystems = Seq(CodeSystemDef("RxNorm", "http://www.nlm.nih.gov/research/umls/rxnorm", None)))
    val r = retrieve("{http://hl7.org/fhir}MedicationRequest", codeProperty = Some("medication"),
      codes = Some(ToList(CodeRef("Aspirin", None))))
    val req = SqlSites.retrieveCall(Some(r), "MedicationRequest", libC, env()).requestJson
    assert(req("valueSet").isNull) // no value set on a direct-code retrieve
    assert(req("codes") == ujson.Arr(ujson.Obj("system" -> "http://www.nlm.nih.gov/research/umls/rxnorm",
      "code" -> "1191")))
  }

  test("retrieveCall renders a Date/DateTime CONSTRUCTOR bound at its authored precision") {
    // `@2023-06-01` reaches the IR as DateTimeExpr(Literal(2023), Literal(6), Literal(1)) — not a string
    // literal. A PARTIAL bound stays partial: padding would widen the window the binding prunes on.
    def dtParts(ns: Int*): Expr = DateTimeExpr(ns.map(n => lit("Integer", n.toString)))
    def window(lo: Expr, hi: Expr) = IntervalExpr(Some(lo), Some(hi), lowClosed = true, highClosed = true)
    def bounds(lo: Expr, hi: Expr): (ujson.Value, ujson.Value) = {
      val a = SqlSites.retrieveCall(
        Some(retrieve(Encounter, dateProperty = Some("period"), dateRange = Some(window(lo, hi)))),
        "Encounter", lib, env()).requestJson
      (a("dateLow"), a("dateHigh"))
    }
    def both(lo: String, hi: String): (ujson.Value, ujson.Value) = (ujson.Str(lo), ujson.Str(hi))
    assert(bounds(dtParts(2023, 6, 1), dtParts(2023, 6, 30)) == both("2023-06-01", "2023-06-30"))
    assert(bounds(dtParts(2023), dtParts(2024)) == both("2023", "2024"))            // year precision kept
    assert(bounds(dtParts(2023, 6, 1, 12, 30, 0), dtParts(2023, 6, 1, 13, 0, 0)) ==
      both("2023-06-01T12:30:00", "2023-06-01T13:00:00"))
    assert(bounds(DateExpr(Seq(lit("Integer", "2023"), lit("Integer", "1"), lit("Integer", "5"))),
                  DateExpr(Seq(lit("Integer", "2023"), lit("Integer", "12"), lit("Integer", "31")))) ==
      both("2023-01-05", "2023-12-31"))
    // A non-literal component leaves the bound ABSENT rather than guess.
    assert(bounds(DateTimeExpr(Seq(ExpressionRef("SomeYear", None))), dtParts(2024))._1.isNull)
  }

  test("retrieveCall carries a Measurement Period interval default into the parameters map") {
    // Every eCQM declares this; the bound is a DateTime CONSTRUCTOR, which is why the retired
    // context.measurementPeriod field was always absent in the real corpus.
    val mp = IntervalExpr(
      Some(DateTimeExpr(Seq(lit("Integer", "2026"), lit("Integer", "1"), lit("Integer", "1")))),
      Some(DateTimeExpr(Seq(lit("Integer", "2026"), lit("Integer", "12"), lit("Integer", "31")))),
      lowClosed = true, highClosed = true)
    val libP = lib.copy(parameters = Seq(ParameterDef("Measurement Period", Some("Interval<DateTime>"), Some(mp))))
    val out = SqlSites.retrieveCall(None, "Encounter", libP, scoped(libP)).requestJson("parameters")
    // The CLOSURE is carried, not assumed — the standard eCQM period is HALF-OPEN, and a binding that
    // read a bare `high` as inclusive would over-select the boundary instant.
    assert(out == ujson.Obj("Measurement Period" -> ujson.Obj("low" -> "2026-01-01", "lowClosed" -> true,
      "high" -> "2026-12-31", "highClosed" -> true)))
  }

  test("retrieveCall emits the folded date window as inclusive bounds; a half-open range stays absent") {
    val dt = "{urn:hl7-org:elm-types:r1}DateTime"
    def range(closedHigh: Boolean) = IntervalExpr(Some(Literal(dt, Some("2026-01-01"))),
      Some(Literal(dt, Some("2026-12-31"))), lowClosed = true, highClosed = closedHigh)
    val closed = retrieve(Encounter, dateProperty = Some("period"), dateRange = Some(range(true)))
    val cArgs = SqlSites.retrieveCall(Some(closed), "Encounter", lib, env()).requestJson
    assert(cArgs("dateProperty").str == "period" && cArgs("dateLow").str == "2026-01-01" &&
      cArgs("dateHigh").str == "2026-12-31")
    // A half-open interval leaves the WINDOW absent rather than shift a bound (CORE-NO-SILENT-MISLOWER);
    // the date PROPERTY is still named.
    val open = retrieve(Encounter, dateProperty = Some("period"), dateRange = Some(range(false)))
    val oArgs = SqlSites.retrieveCall(Some(open), "Encounter", lib, env()).requestJson
    assert(oArgs("dateProperty").str == "period" && oArgs("dateLow").isNull && oArgs("dateHigh").isNull)
  }
}
