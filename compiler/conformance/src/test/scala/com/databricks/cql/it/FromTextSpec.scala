package com.databricks.cql.it

import com.databricks.cql.plan.TemporalForms
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRender}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** EMIT-SQL-NO-REGEX, EXEC-CANON-TYPE, LANG-EVALUATION-OFFSET: `TemporalForms.fromText` reads FHIR date and dateTime
  * text with fixed-position string functions, and gives the `(ts, p, off)` that the regular expression form anchored at
  * the end of the text gives, `(Z|[+-][0-9]{2}:[0-9]{2})\z`, for every row of a table of text: each FHIR form, each
  * fraction length, each offset, each line terminator after it, and malformed text. The form the compiler wrote before
  * anchored with `$`, which also matches before one line terminator that ends the text, so the two differ on text with
  * a line terminator right after its offset, and only there. It runs under the session time zones UTC,
  * America/New_York and Asia/Kolkata, since the form reads no session time zone. The query is written to
  * `build/fromtext-compare.sql`, so it can run on a warehouse too. */
@RunWith(classOf[JUnitRunner])
final class FromTextSpec extends AnyFunSuite {

  import FromTextSpec.{inputs, offsetBeforeLineEnd}

  /** The regular expression form with the offset at `anchor`, as `name`: the pattern gives the offset and, cut from
    * the text, the local part, its fraction cut to milliseconds. */
  private def oracle(anchor: String, name: String): String = {
    val pattern = s"'(Z|[+-][0-9]{2}:[0-9]{2})$anchor'"
    s"""SELECT i, CASE WHEN ts IS NULL THEN CAST(NULL AS ${TemporalForms.SqlType}) ELSE named_struct('ts', ts,
       |    'p', CASE WHEN length(local) > 19 THEN 6 ELSE (length(local) - 4) div 3 END,
       |    'off', CASE WHEN zone = '' THEN CAST(NULL AS INT) WHEN zone = 'Z' THEN 0
       |      ELSE CASE WHEN substr(zone, 1, 1) = '-' THEN -1 ELSE 1 END
       |        * (CAST(substr(zone, 2, 2) AS INT) * 60 + CAST(substr(zone, 5, 2) AS INT)) END) END AS $name
       |FROM (
       |  SELECT i, zone, local,
       |    try_cast(concat(local, substr('0001-01-01T00:00:00.000', length(local) + 1)) AS TIMESTAMP_NTZ) AS ts
       |  FROM (SELECT i, regexp_extract(s, $pattern, 0) AS zone,
       |    substr(regexp_replace(s, $pattern, ''), 1, 23) AS local FROM inputs))""".stripMargin
  }

  /** A SQL literal of `s` with each character outside printable ASCII, a quote and a backslash written as a `\uXXXX`
    * escape, so the text reaches Spark as it is: a warehouse reads a `\r` in SQL text as a `\n`. */
  private def escaped(s: String): String =
    s.map(c => if (c >= ' ' && c <= '~' && c != '\'' && c != '\\') c.toString else f"\\u${c.toInt}%04x").mkString("'", "", "'")

  private val query: String = {
    val rows = inputs.zipWithIndex.map { case (s, i) =>
      s"($i, ${s.fold("CAST(NULL AS STRING)")(escaped)})"
    }.mkString(",\n  ")
    val form = SqlRender.expr(TemporalForms.fromText(SqlExpr.Col("s"), identity))
    // `\\z` in the SQL literal is `\z` to the regular expression: the very end of the text.
    s"""WITH inputs AS (SELECT * FROM VALUES
       |  $rows AS t(i, s)),
       |atEnd AS (${oracle("\\\\z", "atEnd")}),
       |before AS (${oracle("$", "before")}),
       |new AS (SELECT i, s, $form AS new FROM inputs)
       |SELECT i, s, to_json(atEnd) AS atEnd, to_json(before) AS before, to_json(new) AS new, atEnd <=> new AS same,
       |  atEnd <=> before AS unchanged
       |FROM new JOIN atEnd USING (i) JOIN before USING (i) ORDER BY i""".stripMargin
  }

  test("the fixed-position form gives the end-anchored regular expression form's (ts, p, off) for every text, in " +
    "every session time zone, and differs from the `$` form only after a line terminator (EMIT-SQL-NO-REGEX, " +
    "LANG-EVALUATION-OFFSET)") {
    val out = new java.io.File("build", "fromtext-compare.sql")
    Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, false)
    try w.write(query) finally w.close()
    // The form calls no regular expression function.
    val form = SqlRender.expr(TemporalForms.fromText(SqlExpr.Col("s"), identity))
    assert(!form.toLowerCase.contains("regexp"), form)

    val spark = SparkConnect.session()
    val zone0 = spark.conf.get("spark.sql.session.timeZone")
    try Seq("UTC", "America/New_York", "Asia/Kolkata").foreach { zone =>
      spark.conf.set("spark.sql.session.timeZone", zone)
      val rows = spark.sql(query).collect().toSeq
      assert(rows.size == inputs.size, zone)
      // Each text reaches Spark as it is.
      assert(rows.map(r => Option(r.getAs[String]("s"))) == inputs, zone)
      val differ = rows.filterNot(_.getAs[Boolean]("same"))
      assert(differ.isEmpty, s"[$zone] ${differ.size} rows differ:\n" +
        differ.take(20).map(r => s"  ${r.get(1)} atEnd=${r.get(2)} new=${r.get(4)}").mkString("\n"))
      // The rows the `$` form reads otherwise each have a line terminator right after an offset.
      val moved = rows.filterNot(_.getAs[Boolean]("unchanged")).map(r => r.getAs[String]("s"))
      assert(moved.nonEmpty && moved.forall(offsetBeforeLineEnd), s"[$zone] ${moved.take(10)}")
      // The table reaches each kind of answer: a value with an offset, one with none, and null.
      val values = rows.map(r => Option(r.getAs[String]("new")))
      assert(values.exists(_.exists(_.contains("\"off\":330"))) && values.exists(_.exists(v => !v.contains("\"off\""))) &&
        values.contains(None), zone)
      // A line terminator after the offset: the text has no offset, and its first 23 characters are the date-time.
      val i = inputs.indexOf(Some("2024-07-01T10:30:15.123+05:30\n"))
      assert(rows(i).getAs[String]("new") == """{"ts":"2024-07-01T10:30:15.123","p":6}""", zone)
    } finally spark.conf.set("spark.sql.session.timeZone", zone0)
  }
}

object FromTextSpec {
  private val dates = Seq("2024", "2024-07", "2024-07-01")
  private val times = Seq("2024-07-01T10", "2024-07-01T10:30", "2024-07-01T10:30:15")
  private val fractions = Seq(".1", ".12", ".123", ".1234", ".123456", ".123456789").map("2024-07-01T10:30:15" + _)
  private val offsets = Seq("", "Z", "+05:30", "-05:00", "+14:00", "-00:00", "+00:00")
  private val lineEnds = Seq("", "\n", "\r\n", "\r", "\u0085", "\u2028", "\u2029")
  private val malformed = Seq("", " ", "Z", "+05:30", "\n", "Z\n", "abc", "2024-13-01", "2024-02-30", "2024-7-1",
    "2024-07-01T25:00:00", "2024-07-01 10:30:15", "2024-07-01T10:30:15+5:30", "2024-07-01T10:30:15+05:3",
    "2024-07-01T10:30:15+0530", "2024-07-01T10:30:15+05:30Z", "2024-07-01T10:30:15Z+05:30", "2024-07-01T10:30:15z",
    "2024-07-01T10:30:15 Z", "2024-07-01T10:30:15+05:30 ", " 2024-07-01", "２０２４-07-01",
    "2024-07-01T10:30:15+０５:30", "2024-07-01T10:30:15.123+05:30\n\n", "2024-07-01T10:30:15\n+05:30",
    "2024-07-01T10:30:15.123\r\r", "2024-07-01T10:30:15.12+05:30\n", "2024-07-01T10:30:15.123😀",
    "2024-07-01T10:30:15😀+05:30", "2024-07-01T10:30:15.123+05:30😀", "+99:99", "2024-07-01T10:30:15-99:99",
    "2024-07-01T10:30:15+05:30\u000b", "2024-07-01T10:30:15+05:30\u000c")

  /** Whether `s` has a line terminator right after an offset: where `$` and `\z` read the offset differently. */
  def offsetBeforeLineEnd(s: String): Boolean =
    s != null && "(Z|[+-][0-9]{2}:[0-9]{2})(\r\n|[\n\r\u0085\u2028\u2029])\\z".r.findFirstIn(s).isDefined

  /** The texts: every FHIR form with every offset and line terminator after it, malformed text and null. */
  val inputs: Seq[Option[String]] =
    ((dates ++ times ++ fractions).flatMap(b => offsets.flatMap(o => lineEnds.map(t => b + o + t))) ++ malformed)
      .distinct.map(Some(_)) :+ None
}
