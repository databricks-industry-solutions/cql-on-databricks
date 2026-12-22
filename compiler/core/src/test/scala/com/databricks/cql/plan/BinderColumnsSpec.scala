package com.databricks.cql.plan

import com.databricks.cql.transpiler.emit.{SqlRel, SqlRender}
import com.databricks.cql.transpiler.emit.SqlExpr._
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

@RunWith(classOf[JUnitRunner])
final class BinderColumnsSpec extends AnyFunSuite {
  /** The rows of `base` keyed by binder `b`, with its value and a read of it qualified by the relation's alias. */
  private def keyed(b: String): SqlRel =
    SqlRel.Select(Seq(SqlRel.Proj(Col("__ordinal"), s"__k_$b"), SqlRel.Proj(Col("__val"), s"__v_$b"),
      SqlRel.Proj(Field(Col("__f"), s"__v_$b"), "__val")), SqlRel.AliasRel(SqlRel.TableRef("base"), "__f"))

  test("two relations that differ only by binder names are one relation, each read back by its own names (ARCH-STMT-CUT)") {
    val (a, ra) = BinderColumns.canonical(keyed("MR"))
    val (b, rb) = BinderColumns.canonical(keyed("MR_2"))
    assert(a == b, SqlRender.renderRel(a, 0) + "\n" + SqlRender.renderRel(b, 0))
    assert(ra == Map("__k_MR" -> "__k0", "__v_MR" -> "__v0") && rb == Map("__k_MR_2" -> "__k0", "__v_MR_2" -> "__v0"))
    val back = SqlRender.renderRel(BinderColumns.readBack(SqlRel.TableRef("t"), Seq("__k_MR_2", "__v_MR_2", "__val"), rb), 0)
      .replaceAll("\\s+", " ")
    assert(back.contains("__k0 AS __k_MR_2") && back.contains("__v0 AS __v_MR_2"), back)
    // A relation with no binder column is read as it is.
    assert(BinderColumns.readBack(SqlRel.TableRef("t"), Seq("__val"), Map.empty) == SqlRel.TableRef("t"))
  }

  test("a full read-back that a later renaming makes the identity is the table it reads (ARCH-STMT-CUT)") {
    val back = BinderColumns.readBack(SqlRel.TableRef("t"), Seq("__k_X", "__val"), Map("__k_X" -> "__k0"))
    val outer = SqlRel.Select(Seq(SqlRel.Proj(Col("__k_X"))), SqlRel.AliasRel(back, "__o"))
    val (c, _) = BinderColumns.canonical(outer)
    assert(c == SqlRel.Select(Seq(SqlRel.Proj(Col("__k0"))), SqlRel.AliasRel(SqlRel.TableRef("t"), "__o")), c.toString)
    // A read-back of some columns stays, so its reader never gets more columns than it asked for.
    val some = BinderColumns.readBack(SqlRel.TableRef("t"), Seq("__k_X"), Map("__k_X" -> "__k0"), all = false)
    assert(BinderColumns.canonical(some)._1 != SqlRel.TableRef("t"))
  }
}
