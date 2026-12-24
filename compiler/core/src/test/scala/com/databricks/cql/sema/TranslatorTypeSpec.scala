package com.databricks.cql.sema

import com.databricks.cql.ir.CqlType._
import com.databricks.cql.ir.TypeSpecifier
import com.databricks.cql.sema.generated.ModelValueTypes
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** BUILD-MODEL-VALUE-TYPES: a translator type of a model type based on System.DateTime, System.Concept or System.String
  * is that System type, and a model type based on another System type keeps its name. */
@RunWith(classOf[JUnitRunner])
class TranslatorTypeSpec extends AnyFunSuite {

  private val notDoneRecorded = TypeSpecifier.Named("{http://hl7.org/fhir}NotDoneRecorded")

  test("the generated table names the QI-Core types based on System.DateTime (BUILD-MODEL-VALUE-TYPES)") {
    assert(ModelValueTypes.dateTimes.contains("{http://hl7.org/fhir}NotDoneRecorded"))
    assert(ModelValueTypes.dateTimes.contains("{http://hl7.org/fhir}assertedDate"))
  }

  test("a model type based on System.DateTime is a DateTime, alone, in a list, and in an interval (BUILD-MODEL-VALUE-TYPES)") {
    assert(TranslatorType.of(notDoneRecorded) == DateTimeType())
    assert(TranslatorType.of(TypeSpecifier.ListOf(notDoneRecorded)) == ListType(DateTimeType()))
    assert(TranslatorType.of(TypeSpecifier.IntervalOf(notDoneRecorded)) == IntervalType(DateTimeType()))
  }

  test("the generated table names the QI-Core types based on System.Concept (BUILD-MODEL-VALUE-TYPES)") {
    assert(ModelValueTypes.concepts.contains("{http://hl7.org/fhir}DoNotPerformReason"))
    assert(ModelValueTypes.concepts.contains("{http://hl7.org/fhir}NotDoneReason"))
  }

  test("a model type based on System.Concept is a Concept, alone and in a list (BUILD-MODEL-VALUE-TYPES)") {
    val reason = TypeSpecifier.Named("{http://hl7.org/fhir}DoNotPerformReason")
    assert(TranslatorType.of(reason) == NamedType("Concept"))
    assert(TranslatorType.of(TypeSpecifier.ListOf(reason)) == ListType(NamedType("Concept")))
  }

  test("a model type based on System.String is a String, alone and in a tuple (BUILD-MODEL-VALUE-TYPES)") {
    val status = TypeSpecifier.Named("{http://hl7.org/fhir}ServiceRequestStatus")
    assert(ModelValueTypes.strings.contains("{http://hl7.org/fhir}ServiceRequestStatus"))
    assert(TranslatorType.of(status) == StringType)
    assert(TranslatorType.of(TypeSpecifier.TupleOf(Seq("s" -> status))) == TupleType(Seq("s" -> StringType)))
  }

  test("a model type based on another System type keeps its name, so a form that reads it is refused (BUILD-MODEL-VALUE-TYPES)") {
    assert(TranslatorType.of(TypeSpecifier.Named("{http://hl7.org/fhir}resolutionAge")) == NamedType("resolutionAge"))
  }
}
