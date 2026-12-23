package com.databricks.cql.load

import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Load (ELM JSON -> IR) and the ELM->IR->ELM round-trip, on inline ELM (no translator).
  * Covers the ELM->IR->ELM round-trip at the unit level and pins Load fidelity. */
@RunWith(classOf[JUnitRunner])
class ElmCodecSpec extends AnyFunSuite {

  private val sampleElm =
    """{"library":{
      |  "identifier":{"id":"Sample","version":"1.0.0"},
      |  "usings":{"def":[{"localIdentifier":"System","uri":"urn:hl7-org:elm-types:r1"}]},
      |  "statements":{"def":[
      |    {"type":"ExpressionDef","name":"One","context":"Unfiltered",
      |     "expression":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}},
      |    {"type":"ExpressionDef","name":"Logic","context":"Unfiltered",
      |     "expression":{"type":"And","operand":[
      |        {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Boolean","value":"true"},
      |        {"type":"ExpressionRef","name":"One"}]}}
      |  ]}
      |}}""".stripMargin

  test("Load lifts a library and its statements into the IR") {
    val lib = ElmCodec.loadString(sampleElm)
    assert(lib.id == "Sample")
    assert(lib.version.contains("1.0.0"))
    assert(lib.statements.size == 2)
    val one = lib.statements.collectFirst { case e: ExpressionDef if e.name == "One" => e }.get
    assert(one.expression == Literal("{urn:hl7-org:elm-types:r1}Integer", Some("1")))
    val logic = lib.statements.collectFirst { case e: ExpressionDef if e.name == "Logic" => e }.get
    assert(logic.expression.isInstanceOf[And])
  }

  test("ELM -> IR -> ELM -> IR is a fixed point (round-trip invariant)") {
    val ir1 = ElmCodec.loadString(sampleElm)
    val elm2 = ElmCodec.emitString(ir1)
    val ir2 = ElmCodec.loadString(elm2)
    assert(ir1 == ir2)
  }

  test("an unmodeled ELM node lifts to UnknownExpr and round-trips losslessly") {
    val elm =
      """{"library":{"identifier":{"id":"U","version":"1"},
        | "statements":{"def":[
        |   {"type":"ExpressionDef","name":"Tz","context":"Unfiltered",
        |    "expression":{"type":"TimezoneOffsetFrom","operand":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Decimal","value":"3.7"}}}
        | ]}}}""".stripMargin
    val ir1 = ElmCodec.loadString(elm)
    val unknown = ir1.collect { case u: UnknownExpr => u }
    assert(unknown.size == 1, "TimezoneOffsetFrom is not modeled and must become an UnknownExpr")
    assert(unknown.head.elmType == "TimezoneOffsetFrom")
    // round-trips losslessly
    val ir2 = ElmCodec.loadString(ElmCodec.emitString(ir1))
    assert(ir1 == ir2)
  }

  test("Load is total: malformed ELM fails loudly, never silently") {
    assertThrows[com.databricks.cql.error.ElmLoadError] {
      ElmCodec.loadString("""{"not a library":true}""")
    }
  }

  // LANG-INSTANCE / LANG-QUERY-SORT (a front-end gap): Instance + IdentifierRef load as kernel
  // nodes (not UnknownExpr) and round-trip losslessly.
  test("ELM Instance loads as InstanceExpr and round-trips") {
    val elm =
      """{"library":{"identifier":{"id":"I","version":"1"},
        | "statements":{"def":[
        |   {"type":"ExpressionDef","name":"Q","context":"Unfiltered",
        |    "expression":{"type":"Instance","classType":"{urn:hl7-org:elm-types:r1}Quantity",
        |     "element":[
        |       {"name":"value","value":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Decimal","value":"5"}},
        |       {"name":"unit","value":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}String","value":"mg"}}]}}
        | ]}}}""".stripMargin
    val ir1 = ElmCodec.loadString(elm)
    assert(ir1.collect { case _: UnknownExpr => 1 }.isEmpty, "Instance must not be UnknownExpr")
    val inst = ir1.collect { case i: InstanceExpr => i }.head
    assert(inst.classType == "{urn:hl7-org:elm-types:r1}Quantity")
    assert(inst.elements.map(_.name) == Seq("value", "unit"))
    assert(ElmCodec.loadString(ElmCodec.emitString(ir1)) == ir1)
  }

  // LANG-AGGREGATE-FUNCTIONS: each aggregate loads from its `source` into one node and round-trips; a `path`
  // (never emitted for CQL) is refused rather than dropped.
  test("ELM aggregate functions load as AggregateFunction and round-trip") {
    def lib(expr: String) =
      s"""{"library":{"identifier":{"id":"A","version":"1"},"statements":{"def":[
         |  {"type":"ExpressionDef","name":"X","context":"Unfiltered","expression":$expr}]}}}""".stripMargin
    val list = """{"type":"List","element":[{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}]}"""
    AggregateOp.all.foreach { op =>
      val ir1 = ElmCodec.loadString(lib(s"""{"type":"${op.elmType}","source":$list}"""))
      assert(ir1.collect { case a: AggregateFunction => a.op }.toList == List(op))
      assert(ElmCodec.loadString(ElmCodec.emitString(ir1)) == ir1)
    }
    assertThrows[com.databricks.cql.error.ElmLoadError] {
      ElmCodec.loadString(lib(s"""{"type":"Sum","source":$list,"path":"value"}"""))
    }
  }

  test("ELM string operators load as modeled nodes and round-trip (LANG-STRING)") {
    def lib(expr: String) =
      s"""{"library":{"identifier":{"id":"A","version":"1"},"statements":{"def":[
         |  {"type":"ExpressionDef","name":"X","context":"Unfiltered","expression":$expr}]}}}""".stripMargin
    def literal(t: String, v: String) = s"""{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}$t","value":"$v"}"""
    val (s, b, one, two) = (literal("String", "abc"), literal("String", "b"), literal("Integer", "1"), literal("Integer", "2"))
    val substring = s"""{"type":"Substring","stringToSub":$s,"startIndex":$one,"length":$two}"""
    val positionOf = s"""{"type":"PositionOf","pattern":$b,"string":$s}"""
    Seq(s"""{"type":"Upper","operand":$s}""", s"""{"type":"Lower","operand":$s}""",
        s"""{"type":"Length","operand":$s}""", s"""{"type":"StartsWith","operand":[$s,$s]}""",
        s"""{"type":"EndsWith","operand":[$s,$s]}""",
        s"""{"type":"Substring","stringToSub":$s,"startIndex":$one}""", substring, positionOf).foreach { expr =>
      val ir = ElmCodec.loadString(lib(expr))
      assert(ir.collect { case u: UnknownExpr => u.elmType }.isEmpty, s"$expr loads as UnknownExpr")
      assert(ElmCodec.loadString(ElmCodec.emitString(ir)) == ir)
    }
    // Each named operand lands in its own field, so a swapped pair cannot round-trip unnoticed.
    assert(ElmCodec.loadString(lib(substring)).collect {
      case Substring(Literal(_, Some(text)), Literal(_, Some(start)), Some(Literal(_, Some(length)))) => (text, start, length)
    } == Seq(("abc", "1", "2")))
    assert(ElmCodec.loadString(lib(positionOf)).collect {
      case PositionOf(Literal(_, Some(pattern)), Literal(_, Some(text))) => (pattern, text)
    } == Seq(("b", "abc")))
  }

  // LANG-INTERVAL-PRECISION: a relation's named precision is kept at load and emitted again, never dropped.
  test("ELM point and interval relations keep their named precision through load and emit (LANG-INTERVAL-PRECISION)") {
    def lib(expr: String) =
      s"""{"library":{"identifier":{"id":"P","version":"1"},"statements":{"def":[
         |  {"type":"ExpressionDef","name":"X","context":"Unfiltered","expression":$expr}]}}}""".stripMargin
    val d = """{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}"""
    Seq("Before", "After", "SameOrBefore", "SameOrAfter", "Includes", "Starts", "Ends").foreach { t =>
      val ir = ElmCodec.loadString(lib(s"""{"type":"$t","precision":"Day","operand":[$d,$d]}"""))
      val precision = ir.collect {
        case Before(_, _, p) => p; case After(_, _, p) => p; case SameOrBefore(_, _, p) => p
        case SameOrAfter(_, _, p) => p; case Includes(_, _, p) => p; case Starts(_, _, p) => p; case Ends(_, _, p) => p
      }
      assert(precision == Seq(Some("Day")), s"$t lost its precision at load")
      assert(ElmCodec.loadString(ElmCodec.emitString(ir)) == ir, s"$t lost its precision at emit")
    }
  }

  // LANG-INTERVAL-PRECISION: `overlaps before` and `overlaps after` load as an edge test and `overlaps`, both at the
  // named precision (CQL Reference, Interval Operators).
  test("ELM OverlapsBefore and OverlapsAfter load as an edge comparison and Overlaps at the named precision") {
    def lib(expr: String) =
      s"""{"library":{"identifier":{"id":"O","version":"1"},"statements":{"def":[
         |  {"type":"ExpressionDef","name":"X","context":"Unfiltered","expression":$expr}]}}}""".stripMargin
    val iv = """{"type":"Interval","lowClosed":true,"highClosed":true,
               |"low":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"},
               |"high":{"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"2"}}""".stripMargin
    def load(t: String) =
      ElmCodec.loadString(lib(s"""{"type":"$t","precision":"Day","operand":[$iv,$iv]}"""))
        .statements.collect { case ExpressionDef(_, _, e) => e }.head
    load("OverlapsBefore") match {
      case And(Before(Start(_), Start(_), Some("Day")), Overlaps(_, _, Some("Day"))) =>
      case other => fail(s"OverlapsBefore loaded as $other")
    }
    load("OverlapsAfter") match {
      case And(After(End(_), End(_), Some("Day")), Overlaps(_, _, Some("Day"))) =>
      case other => fail(s"OverlapsAfter loaded as $other")
    }
  }

  test("ELM IdentifierRef loads as IdentifierRef and round-trips") {
    val elm =
      """{"library":{"identifier":{"id":"R","version":"1"},
        | "statements":{"def":[
        |   {"type":"ExpressionDef","name":"E","context":"Unfiltered",
        |    "expression":{"type":"IdentifierRef","name":"effective"}}
        | ]}}}""".stripMargin
    val ir1 = ElmCodec.loadString(elm)
    assert(ir1.collect { case _: UnknownExpr => 1 }.isEmpty, "IdentifierRef must not be UnknownExpr")
    assert(ir1.collect { case r: IdentifierRef => r.name }.headOption.contains("effective"))
    assert(ElmCodec.loadString(ElmCodec.emitString(ir1)) == ir1)
  }

  // LANG-QUERY-LET: a query `let` clause loads into Query.lets (dependency-ordered) and round-trips.
  test("ELM query let clause loads into Query.lets and round-trips") {
    val elm =
      """{"library":{"identifier":{"id":"L","version":"1"},
        | "statements":{"def":[
        |   {"type":"ExpressionDef","name":"E","context":"Unfiltered",
        |    "expression":{"type":"Query",
        |     "source":[{"alias":"N","expression":{"type":"List","element":[
        |        {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}]}}],
        |     "let":[
        |       {"identifier":"doubled","expression":{"type":"Multiply","operand":[
        |          {"type":"AliasRef","name":"N"},
        |          {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"2"}]}},
        |       {"identifier":"plusOne","expression":{"type":"Add","operand":[
        |          {"type":"QueryLetRef","name":"doubled"},
        |          {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}]}}],
        |     "return":{"expression":{"type":"QueryLetRef","name":"plusOne"}}}}
        | ]}}}""".stripMargin
    val ir1 = ElmCodec.loadString(elm)
    val q = ir1.collect { case q: Query => q }.head
    assert(q.lets.map(_.identifier) == Seq("doubled", "plusOne"))
    assert(ElmCodec.loadString(ElmCodec.emitString(ir1)) == ir1)
  }

  test("an Interval selector with closedness expressions loads as a guarded promotion and round-trips (LANG-INTERVAL)") {
    def read(p: String) = s"""{"type":"Property","path":"$p","source":{"type":"ExpressionRef","name":"X"}}"""
    val elm =
      s"""{"library":{"identifier":{"id":"P","version":"1"},
         | "statements":{"def":[
         |   {"type":"ExpressionDef","name":"E","context":"Unfiltered",
         |    "expression":{"type":"Interval","low":${read("low")},"high":${read("high")},
         |     "lowClosedExpression":${read("lowClosed")},"highClosedExpression":${read("highClosed")}}}
         | ]}}}""".stripMargin
    val ir1 = ElmCodec.loadString(elm)
    val e = ir1.statements.collectFirst { case d: ExpressionDef => d.expression }.get
    assert(e.isInstanceOf[If] && e.asInstanceOf[If].elseExpr.isInstanceOf[IntervalPromotion], e)
    assert(ElmCodec.loadString(ElmCodec.emitString(ir1)) == ir1)
  }

  /** The ELM of `<codes> in "VS"` for a list `codes`, with the value set by name. */
  private def anyInValueSet(codes: String): Expr = {
    val elm =
      s"""{"library":{"identifier":{"id":"A","version":"1"},
         | "statements":{"def":[
         |   {"type":"ExpressionDef","name":"E","context":"Patient",
         |    "expression":{"type":"AnyInValueSet","valueset":{"name":"VS"},"codes":$codes}}
         | ]}}}""".stripMargin
    ElmCodec.loadString(elm).statements.collectFirst { case e: ExpressionDef => e.expression }.get
  }

  test("AnyInValueSet over a list property returned as itself is a list-valued InValueSet (LANG-TERMINOLOGY)") {
    val e = anyInValueSet(
      """{"type":"Query","source":[{"alias":"$this","expression":{"type":"Property","path":"type","scope":"E"}}],
        | "return":{"expression":{"type":"FunctionRef","name":"ToConcept","libraryName":"FHIRHelpers",
        |   "operand":[{"type":"AliasRef","name":"$this"}]}}}""".stripMargin)
    assert(e == InValueSet(Property(None, Some("E"), "type"), ValueSetRef("VS", None), anyOf = true))
  }

  test("AnyInValueSet whose query returns another value tests that value, not the source (LANG-TERMINOLOGY)") {
    // `([Condition] C return C.code) in "VS"`: the source is the retrieve, the codes are the returned `C.code`.
    val codes =
      """{"type":"Query","source":[{"alias":"C","expression":{"type":"ExpressionRef","name":"Conditions"}}],
        | "return":{"expression":{"type":"Property","path":"code","scope":"C"}}}""".stripMargin
    val e = anyInValueSet(codes)
    val inner = Query(Seq(QuerySource("C", ExpressionRef("Conditions", None))), None, Some(Property(None, Some("C"), "code")),
      returnDistinct = true)
    assert(e == Exists(Query(Seq(QuerySource("__anyInVs", inner)),
      where = Some(InValueSet(AliasRef("__anyInVs"), ValueSetRef("VS", None))), returnExpr = None)))
  }

  test("AnyInValueSet over a define or a filtered query tests each element (LANG-TERMINOLOGY)") {
    val ref = anyInValueSet("""{"type":"ExpressionRef","name":"Codes"}""")
    assert(ref == Exists(Query(Seq(QuerySource("__anyInVs", ExpressionRef("Codes", None))),
      where = Some(InValueSet(AliasRef("__anyInVs"), ValueSetRef("VS", None))), returnExpr = None)))
    val filtered = anyInValueSet(
      """{"type":"Query","source":[{"alias":"K","expression":{"type":"ExpressionRef","name":"Codes"}}],
        | "where":{"type":"Not","operand":{"type":"IsNull","operand":{"type":"Property","path":"display","scope":"K"}}}}"""
        .stripMargin)
    assert(filtered.isInstanceOf[Exists])
  }

  /** The sort items of a query over `{3, 1}` sorted by the element in ELM direction `direction`. */
  private def sortOf(direction: String): Seq[SortItem] = {
    val elm =
      s"""{"library":{"identifier":{"id":"S","version":"1"},
         | "statements":{"def":[
         |   {"type":"ExpressionDef","name":"E","context":"Unfiltered",
         |    "expression":{"type":"Query",
         |      "source":[{"alias":"X","expression":{"type":"List","element":[
         |        {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"3"},
         |        {"type":"Literal","valueType":"{urn:hl7-org:elm-types:r1}Integer","value":"1"}]}}],
         |      "sort":{"by":[{"type":"ByDirection","direction":"$direction"}]}}}
         | ]}}}""".stripMargin
    ElmCodec.loadString(elm).statements.collectFirst { case e: ExpressionDef => e.expression }.get
      .asInstanceOf[Query].sort
  }

  test("an ELM sort direction loads as asc or desc, whichever spelling ELM uses (LANG-QUERY-SORT)") {
    assert(sortOf("asc") == Seq(SortItem("asc")))
    assert(sortOf("ascending") == Seq(SortItem("asc")))
    assert(sortOf("desc") == Seq(SortItem("desc")))
    assert(sortOf("descending") == Seq(SortItem("desc")))
    intercept[com.databricks.cql.error.ElmLoadError](sortOf("sideways"))
  }
}
