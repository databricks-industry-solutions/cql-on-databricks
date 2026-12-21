package com.databricks.cql.transpiler.emit

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** Walking-skeleton test for the SQL AST + renderer (EMIT-SQL-EXECUTE, Phase 1). Builds scripts by hand
  * and locks the emitted TEXT — no Spark, no proto, no server. Proves the target artifact is readable,
  * define-once/reference-many SQL. The IR → AST lowering that produces these scripts lands in Phases
  * 2-3; this pins the contract the lowering renders to. */
@RunWith(classOf[JUnitRunner])
class SqlRenderSpec extends AnyFunSuite {
  import SqlExpr._
  import SqlRel._

  test("a two-statement define-once script renders as readable, correctly-quoted SQL") {
    val retrieve = SqlStmt.CreateView(
      "retrieve_Encounter",
      Select(
        projections = Seq(Proj(col("__subject_id")), Proj(Field(col("__resource"), "status"), "status")),
        from = TableRef("encounter_source")
      )
    )
    // A define name with a space MUST be backtick-quoted; a plain reference must not be.
    val define = SqlStmt.CreateView(
      "Visits During Period",
      Select(
        projections = Seq(Proj.star),
        from = TableRef("retrieve_Encounter"),
        where = Some(Infix("=", col("status"), str("finished")))
      )
    )
    val out = SqlRender.render(SqlScript(Seq(retrieve, define), "Visits During Period"))

    val expected =
      """CREATE OR REPLACE TEMP VIEW retrieve_Encounter AS
        |SELECT
        |  __subject_id,
        |  __resource.status AS status
        |FROM encounter_source;
        |
        |CREATE OR REPLACE TEMP VIEW `Visits During Period` AS
        |SELECT
        |  *
        |FROM retrieve_Encounter
        |WHERE (status = 'finished');
        |""".stripMargin
    assert(out == expected)
  }

  test("string literals are SQL-escaped by doubling the single quote") {
    assert(SqlRender.expr(str("O'Brien")) == "'O\\'Brien'")
    // EMIT-SQL-LITERAL: a doubled quote would be two adjacent literals, which Spark joins without the quote.
    assert(SqlRender.expr(str("a\\b'c")) == "'a\\\\b\\'c'")
    Seq("it's", "a\\'b", "'", "\\", "", "x\\", "\\'").foreach(t => assert(SqlExpr.unquote(SqlExpr.quote(t)).contains(t), t))
  }

  test("CASE, HOF lambda, and named_struct render natively (no UDF)") {
    val caseExpr = Case(Seq((Postfix(col("x"), "IS NOT NULL"), int(1))), Some(Null))
    assert(SqlRender.expr(caseExpr) == "CASE WHEN x IS NOT NULL THEN 1 ELSE NULL END")

    val hof = call("transform", col("xs"), Lambda(Seq("e"), Field(col("e"), "value")))
    assert(SqlRender.expr(hof) == "transform(xs, e -> e.value)")

    val q = Struct(Seq("value" -> decimal(BigDecimal("5.0")), "unit" -> str("mg")))
    assert(SqlRender.expr(q) == "named_struct('value', CAST(5.0 AS DECIMAL(38,8)), 'unit', 'mg')")
  }

  test("a barrier define becomes a temporary table; a lateral posexplode renders grain-first rows") {
    val rel = LateralView(
      input = TableRef("AllEncounters"),
      generator = call("posexplode", col("__val")),
      tableAlias = "p",
      columnAliases = Seq("__ordinal", "__item"),
      outer = true
    )
    val out = SqlRender.render(SqlStmt.TempTable("Numerator", Select(Seq(Proj.star), rel)))
    assert(out.startsWith("CREATE OR REPLACE TEMPORARY TABLE Numerator AS"))
    assert(out.contains("FROM AllEncounters LATERAL VIEW OUTER posexplode(__val) p AS __ordinal, __item"))
  }

  test("a table barrier renders qualified, after a drop of the same name (DATA-MATERIALIZE-STORAGE)") {
    assert(SqlRender.render(SqlStmt.DropTable("my catalog.runs.Numerator")) ==
      "DROP TABLE IF EXISTS `my catalog`.runs.Numerator")
    assert(SqlRender.render(SqlStmt.Table("runs.Numerator", Select(Seq(Proj.star), TableRef("Base"))))
      .startsWith("CREATE TABLE runs.Numerator AS"))
  }

  test("window over renders with partition and order") {
    val e = Over(call("row_number"), Seq(col("__subject_id")), Seq(SortKey(col("__ordinal"), ascending = true)))
    assert(SqlRender.expr(e) == "row_number() OVER (PARTITION BY __subject_id ORDER BY __ordinal ASC)")
  }
  test("a date-time pattern with a quoted literal fails to render; a space put back by replace renders (EMIT-SQL-EXECUTE)") {
    val ts = col("ts")
    for (fn <- Seq("date_format", "to_timestamp", "TO_DATE")) {
      val e = intercept[IllegalStateException](SqlRender.expr(Call(fn, Seq(ts, str("yyyy-MM-dd'T'HH:mm:ss.SSS")))))
      assert(e.getMessage.contains("quoted literal"), e.getMessage)
    }
    val spaced = Call("replace", Seq(Call("date_format", Seq(ts, str("yyyy-MM-dd HH:mm:ss.SSS"))), str(" "), str("T")))
    assert(SqlRender.expr(spaced) == "replace(date_format(ts, 'yyyy-MM-dd HH:mm:ss.SSS'), ' ', 'T')")
    // A quote outside the pattern argument is a value, not a pattern.
    assert(SqlRender.expr(Call("concat", Seq(str("a'b"), str("c")))) == "concat('a\\'b', 'c')")
  }
}
