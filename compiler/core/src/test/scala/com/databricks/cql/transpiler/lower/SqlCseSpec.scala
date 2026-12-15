package com.databricks.cql.transpiler.lower

import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRel, SqlRender}
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** The statement pass that binds repeated values ([[SqlCse]]). */
@RunWith(classOf[JUnitRunner])
class SqlCseSpec extends AnyFunSuite {

  /** A value of the row large enough that two copies put a statement over the size the pass binds from (256 KB). */
  private def big(tag: String): SqlExpr = Call("concat", Seq(Col("E"), str(tag * 140000)))
  private def where(p: SqlExpr): SqlRel = SqlRel.Select(Seq(SqlRel.Proj.star), from = SqlRel.TableRef("t"), where = Some(p))
  private def count(needle: String, hay: String): Int = hay.sliding(needle.length).count(_ == needle)
  private def render(r: SqlRel): String = SqlRender.renderRel(r, 0)

  test("a value of the row read twice in a WHERE is bound once inside it (ARCH-SQL-CSE)") {
    val v = big("a")
    val out = render(SqlCse(where(Infix("AND", Infix("=", v, str("x")), Infix("<>", v, str("y"))))))
    assert(count("a" * 140000, out) == 1, "the value is written once")
    assert(out.contains("element_at(transform(array(named_struct('__sh"), "it is bound in a one-element carrier")
    assert(!out.contains(" AS __sh"), "no projected column holds it")
  }

  test("a value of a lambda's variable read twice in its body is bound in that lambda (ARCH-SQL-CSE)") {
    val v = Call("concat", Seq(Field(Col("x"), "f"), str("b" * 140000)))
    val lam = Call("filter", Seq(Col("arr"), Lambda(Seq("x"), Infix("AND", Infix("=", v, str("p")), Infix("<>", v, str("q"))))))
    val out = render(SqlCse(where(Call("exists", Seq(lam, Lambda(Seq("y"), bool(true)))))))
    assert(count("b" * 140000, out) == 1, "the value is written once")
    assert(out.contains("filter(arr, "), "the lambda stays")
  }

  test("a value that can raise an error is not moved out of the branch that guards it (ARCH-SQL-CSE)") {
    val div = Infix("/", Col("n"), Call("length", Seq(Call("concat", Seq(Col("d"), str("c" * 140000))))))
    val guarded = SqlExpr.Case(Seq(Infix("=", Col("d"), str("0")) -> Null), Some(Infix("+", div, div)))
    val out = render(SqlCse(where(Infix("=", guarded, int(1)))))
    val branch = out.substring(out.indexOf("ELSE"))
    assert(count("(n / ", branch) == 2, "the division stays in its branch, computed at each use")
    assert(count("(n / ", out) == 2, "and nowhere outside it")
  }

  test("copies of one lambda that name their variables differently are one value (ARCH-SQL-CSE)") {
    def copy(name: String) = Call("transform", Seq(Col("arr"), Lambda(Seq(name),
      Call("concat", Seq(Col(name), str("d" * 140000))))))
    val out = render(SqlCse(where(Infix("=", Call("size", Seq(copy("p_1"))), Call("size", Seq(copy("p_7")))))))
    assert(count("d" * 140000, out) == 1, "the two copies are bound as one")
  }

  test("a small statement is left as it is (ARCH-SQL-CSE)") {
    val v = Call("concat", Seq(Col("E"), str("small")))
    val rel = where(Infix("AND", Infix("=", v, str("x")), Infix("<>", v, str("y"))))
    assert(render(SqlCse(rel)) == render(rel))
  }

  test("columns over a filter's result are computed with its predicate in one projection (EMIT-SQL-ANALYZER-PASSES)") {
    val inner = SqlRel.Select(Nil, from = SqlRel.TableRef("t"), where = Some(Infix("=", Col("a"), int(1))))
    val outer = SqlRel.Select(Seq(SqlRel.Proj.star, SqlRel.Proj(Call("upper", Seq(Col("b"))), "u")),
      from = SqlRel.AliasRel(inner, "w"))
    val out = SqlCse(outer)
    out match {
      case SqlRel.Select(Seq(SqlRel.Proj(Col("*"), None)), SqlRel.AliasRel(SqlRel.Select(ps, SqlRel.TableRef("t"), None, _, _, _, _, _), "w"),
          Some(Col(flag)), _, _, _, _, _) =>
        assert(ps.exists(_.alias.contains("u")) && ps.exists(_.alias.contains(flag)), render(out))
      case other => fail(s"expected the predicate folded into the projection:\n${render(other)}")
    }
  }

  test("a column that can raise an error stays above the filter that guards it (EMIT-SQL-ANALYZER-PASSES)") {
    val inner = SqlRel.Select(Nil, from = SqlRel.TableRef("t"), where = Some(Infix("<>", Col("a"), int(0))))
    val outer = SqlRel.Select(Seq(SqlRel.Proj.star, SqlRel.Proj(Infix("/", int(1), Col("a")), "q")),
      from = SqlRel.AliasRel(inner, "w"))
    assert(render(SqlCse(outer)) == render(outer))
  }
}
