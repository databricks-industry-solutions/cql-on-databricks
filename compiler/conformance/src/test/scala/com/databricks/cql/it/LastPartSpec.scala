package com.databricks.cql.it

import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRender}
import com.databricks.cql.transpiler.lower.SqlScalarForms
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** EMIT-SQL-NO-REGEX, LANG-STRING: `Last(Split(s, sep))` at a separator that cannot overlap itself is
  * `substring_index(s, sep, -1)`, and gives the last element of Spark's `split` at the quoted separator for every text:
  * empty parts, a separator at either end, the separator alone, the empty string, characters outside the Basic
  * Multilingual Plane and null. The SplitLastPart fixture checks the cases the CQF reference agrees on. The query is
  * written to `build/lastpart-compare.sql`, so it can run on a warehouse too. */
@RunWith(classOf[JUnitRunner])
final class LastPartSpec extends AnyFunSuite {

  private val separators = Seq("/", ":", ".", "|", "$", "\\", "'", "😀", "ab", "a/b", "::", "aa", "aba")
  private val texts: Seq[Option[String]] = Seq("Patient/123", "urn:uuid:abc", "https://example.org/fhir/Patient/9",
    "abc", "", "/", "//", "a/b/", "/a", "a//b", "a.b.c", "a|b", "a$b", "a\\b", "it's/x", "x😀y😀z", "1ab2ab3", "ab",
    "abab", "a/b/a/b", "a:::b", "::", ":::", "aaa", "aaaa", "ababa", "abababa", "x\ny/z").map(Some(_)) :+ None

  test("separators that cannot overlap themselves are the ones substring_index reads (EMIT-SQL-NO-REGEX)") {
    assert(Seq("/", ":", "😀", "ab", "a/b").forall(SqlScalarForms.lastPartIsSubstringIndex))
    assert(!Seq("", "::", "aa", "aba").exists(SqlScalarForms.lastPartIsSubstringIndex))
  }

  /** A SQL literal with each character outside printable ASCII, a quote and a backslash written as a `\\uXXXX`
    * escape, so the text reaches Spark as it is. */
  private def escaped(s: String): String =
    s.map(c => if (c >= ' ' && c <= '~' && c != '\'' && c != '\\') c.toString else f"\\u${c.toInt}%04x").mkString("'", "", "'")

  private val query: String = {
    val rows = texts.zipWithIndex.map { case (s, i) => s"($i, ${s.fold("CAST(NULL AS STRING)")(escaped)})" }.mkString(", ")
    val cases = separators.filter(SqlScalarForms.lastPartIsSubstringIndex).map { sep =>
      val parts = s"split(s, ${SqlExpr.quote(java.util.regex.Pattern.quote(sep))})"
      val form = SqlRender.expr(SqlScalarForms.lastPart(SqlExpr.Col("s"), sep))
      s"SELECT i, s, ${escaped(sep)} AS sep, get($parts, size($parts) - 1) AS old, $form AS new FROM inputs"
    }
    s"WITH inputs AS (SELECT * FROM VALUES $rows AS t(i, s))\nSELECT *, old <=> new AS same FROM (\n" +
      cases.mkString("\nUNION ALL\n") + ")\nORDER BY sep, i"
  }

  test("Last of a Split is the text after the last separator, as the split's last element, for every text " +
    "(EMIT-SQL-NO-REGEX, LANG-STRING)") {
    val out = new java.io.File("build", "lastpart-compare.sql")
    Option(out.getParentFile).foreach(_.mkdirs())
    val w = new java.io.FileWriter(out, false)
    try w.write(query) finally w.close()
    val rows = SparkConnect.session().sql(query).collect().toSeq
    assert(rows.size == texts.size * separators.count(SqlScalarForms.lastPartIsSubstringIndex))
    val differ = rows.filterNot(_.getAs[Boolean]("same"))
    assert(differ.isEmpty, differ.map(r => s"  ${r.get(1)} at ${r.get(2)}: old=${r.get(3)} new=${r.get(4)}").mkString("\n"))
    assert(rows.map(r => Option(r.getAs[String]("s"))).distinct.size == texts.size)
  }
}
