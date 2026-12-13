package com.databricks.cql.verify

import com.databricks.cql.TestFixtures._
import com.databricks.cql.error.{ReferenceCycle, VerifierError}
import com.databricks.cql.ir._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Verifier checkpoints (CONF-VERIFIER) and DAG cycle detection (ARCH-PIPELINE). */
@RunWith(classOf[JUnitRunner])
class VerifierSpec extends AnyFunSuite {

  test("OnlyKernelNodes passes when no unmodeled nodes remain") {
    val l = lib(edef("A", And(bool(true), bool(false))))
    Verifier.OnlyKernelNodes.verify(l) // does not throw
  }

  test("OnlyKernelNodes fails loudly when an UnknownExpr is present (CORE-NO-SILENT-MISLOWER)") {
    val l = lib(edef("A", UnknownExpr("ToDecimal", "{\"type\":\"ToDecimal\"}")))
    val ex = intercept[VerifierError](Verifier.OnlyKernelNodes.verify(l))
    assert(ex.getMessage.contains("ToDecimal"))
  }

  test("Normalize rejects unmodeled ELM right after Load, with verifiers off (CONF-VERIFIER, CORE-NO-SILENT-MISLOWER)") {
    val l = lib(edef("A", UnknownExpr("TimezoneOffsetFrom", "{\"type\":\"TimezoneOffsetFrom\"}")))
    val off = com.databricks.cql.env.Config.defaults.copy(verifiersEnabled = false)
    val ex = intercept[VerifierError](com.databricks.cql.passes.Pipeline(off).normalize(l))
    assert(ex.getMessage.contains("Load") && ex.getMessage.contains("TimezoneOffsetFrom"))
  }

  test("an unmodeled node a Normalize pass would type is named, not reported as a type error (CORE-NO-SILENT-MISLOWER)") {
    // PrecisionInResolver types the container of a precision `in`. Before the check after Load it reached the unknown
    // node first and failed with a TypeError that did not name the construct.
    val unknown = UnknownExpr("Expand", "{\"type\":\"Expand\"}")
    val l = lib(edef("A", InAtPrecision(int("1"), unknown, "Day", containerIsInterval = false)))
    val ex = intercept[VerifierError](com.databricks.cql.passes.Pipeline().normalize(l))
    assert(ex.getMessage.contains("UnknownExpr(Expand)"))
  }

  test("WellTyped passes on a well-formed kernel library") {
    val l = lib(edef("A", And(bool(true), bool(false))), edef("B", If(ref("A"), int("1"), int("2"))))
    Verifier.WellTyped.verify(l) // does not throw
  }

  test("WellTyped fails loudly, naming the define, when a node cannot be typed") {
    val l = lib(edef("Bad", UnknownExpr("SomeOp", "{\"type\":\"SomeOp\"}")))
    val ex = intercept[VerifierError](Verifier.WellTyped.verify(l))
    assert(ex.getMessage.contains("Type/Encoding") && ex.getMessage.contains("Bad"))
  }

  test("WellFormedLibrary rejects an unnamed statement") {
    val l = lib(edef("", int("1")))
    assertThrows[VerifierError](Verifier.WellFormedLibrary.verify(l))
  }

  test("DefineGraph accepts an acyclic define DAG") {
    val l = lib(edef("A", int("1")), edef("B", ref("A")), edef("C", And(ref("A"), ref("B"))))
    DefineGraph.assertAcyclic(l) // does not throw
  }

  test("DefineGraph rejects a circular define reference (CQL forbids it)") {
    val l = lib(edef("A", ref("B")), edef("B", ref("A")))
    val ex = intercept[ReferenceCycle](DefineGraph.assertAcyclic(l))
    assert(ex.getMessage.contains("A") && ex.getMessage.contains("B"))
  }

  test("DefineGraph detects a self-cycle") {
    val l = lib(edef("A", ref("A")))
    assertThrows[ReferenceCycle](DefineGraph.assertAcyclic(l))
  }

  // LANG-FUNCTION: one overload calling another of the same name and arity is not recursion.
  private val strT = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}String")
  private val intT = TypeSpecifier.Named("{urn:hl7-org:elm-types:r1}Integer")
  private val aString = Literal("{urn:hl7-org:elm-types:r1}String", Some("a"))
  private def fdef(operand: TypeSpecifier, body: Expr) =
    FunctionDef("f", None, Seq(OperandDef("x", Some(operand))), body, fluent = true, external = false)

  test("DefineGraph accepts an overload that calls another overload of the same name (LANG-FUNCTION)") {
    val l = lib(fdef(strT, bool(true)), fdef(intT, FunctionRef("f", None, Seq(aString), Seq(strT))))
    DefineGraph.assertAcyclic(l) // does not throw
  }

  test("DefineGraph rejects an overload that calls itself (LANG-FUNCTION)") {
    val l = lib(fdef(strT, bool(true)), fdef(intT, FunctionRef("f", None, Seq(int("1")), Seq(intT))))
    val ex = intercept[ReferenceCycle](DefineGraph.assertAcyclic(l))
    assert(ex.getMessage.contains("f(Integer)"))
  }
}
