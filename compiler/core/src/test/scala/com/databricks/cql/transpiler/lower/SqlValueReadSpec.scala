package com.databricks.cql.transpiler.lower

import com.databricks.cql.ir.CqlType._
import com.databricks.cql.transpiler.emit.SqlExpr.Col
import com.databricks.cql.transpiler.emit.SqlRender
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** LANG-DATETIME-OFFSET, LANG-EVALUATION-OFFSET: the read projection of a define's value appends the run's evaluation
  * offset, a literal, to each millisecond-precision date-time the value's type reaches, and leaves every other value as
  * it is. */
@RunWith(classOf[JUnitRunner])
class SqlValueReadSpec extends AnyFunSuite {

  private def read(t: com.databricks.cql.ir.CqlType): String = SqlRender.expr(SqlValueRead.of(t, Col("__val"), "+00:00"))

  private val offset = "'+00:00'"
  private def dt(v: String) = s"CASE WHEN (length($v) = 23) THEN concat($v, $offset) ELSE $v END"

  test("a date-time takes the evaluation offset at millisecond precision only") {
    assert(read(DateTimeType()) == dt("__val"))
  }

  test("the offset is the run's, never the session time zone's or the clock's") {
    val sql = SqlRender.expr(SqlValueRead.of(DateTimeType(), Col("__val"), "-05:00"))
    assert(sql == "CASE WHEN (length(__val) = 23) THEN concat(__val, '-05:00') ELSE __val END")
    assert(!sql.contains("current_timestamp"))
  }

  test("a value whose type holds no date-time reads as the plain column") {
    Seq(IntegerType, StringType, DateType(), TimeType(), IntervalType(DateType()), ListType(DecimalType),
      NamedType("FHIR.Encounter"), AnyType).foreach(t => assert(read(t) == "__val", t.show))
  }

  test("an interval's bounds, a list's elements and a tuple's elements are read in place, a null staying null") {
    assert(read(IntervalType(DateTimeType())) ==
      s"CASE WHEN __val IS NULL THEN NULL ELSE named_struct('low', ${dt("__val.low")}, 'high', ${dt("__val.high")}) END")
    assert(read(ListType(DateTimeType())) == s"transform(__val, __read0 -> ${dt("__read0")})")
    assert(read(TupleType(Seq("id" -> StringType, "at" -> DateTimeType()))) ==
      s"CASE WHEN __val IS NULL THEN NULL ELSE named_struct('id', __val.id, 'at', ${dt("__val.at")}) END")
  }

  test("nested lists bind one lambda variable per level") {
    assert(read(ListType(ListType(DateTimeType()))) ==
      s"transform(__val, __read0 -> transform(__read0, __read1 -> ${dt("__read1")}))")
  }

  test("a Choice value is read as it is, with no offset") {
    assert(read(ChoiceType(Seq(DateTimeType(), IntegerType))) == "__val")
  }
}
