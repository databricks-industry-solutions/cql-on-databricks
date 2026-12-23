package com.databricks.cql.plan

import com.databricks.cql.transpiler.emit.{SqlExpr, SqlRel}
import com.databricks.cql.transpiler.emit.SqlExpr._

import scala.collection.mutable

/** ARCH-STMT-CUT: the columns a relation carries for its query binders, `__k_<binder>` (the binder's key) and
  * `__v_<binder>` (its value), named the same in every relation that computes the same thing.
  *
  * A binder's name is unique within its define (ARCH-RESOLVED-NAMES), so a function inlined twice binds its query
  * under two names (`MR` and `MR_2`), and the two relations it computes differ only by those names. [[canonical]]
  * renames them by the order they first appear, so the two are one relation, stored once. A reader reads the
  * relation back under its own names ([[readBack]]). */
object BinderColumns {

  private val Binder = "^__([kv])_(.+)$".r

  /** `rel` with each binder column renamed by first appearance, `__k_<binder>` to `__k<i>` and `__v_<binder>` to
    * `__v<i>`, and the renaming, by original name. The new names never start `__k_` or `__v_`. */
  def canonical(rel: SqlRel): (SqlRel, Map[String, String]) = {
    val index = mutable.LinkedHashMap[String, Int]()
    val renamed = mutable.LinkedHashMap[String, String]()
    def name(n: String): String = n match {
      case Binder(kind, binder) =>
        renamed.getOrElseUpdate(n, s"__$kind${index.getOrElseUpdate(binder, index.size)}")
      case _ => n
    }
    def alias(a: Option[String]): Option[String] = a.map(name)
    def expr(e: SqlExpr): SqlExpr = e match {
      case Col(n)               => Col(name(n))
      // A column qualified by its relation's alias (`__f.__k_MR`) is a field read. No struct field is named `__k_`.
      case Field(b, n)          => val x = expr(b); Field(x, name(n))
      case l: Lit               => l
      case Call(fn, as)         => Call(fn, as.map(expr))
      case Infix(op, l, r)      => val x = expr(l); Infix(op, x, expr(r))
      case Prefix(op, x)        => Prefix(op, expr(x))
      case Postfix(x, op)       => Postfix(expr(x), op)
      case Case(ws, oe)         => val w = ws.map { case (c, v) => val x = expr(c); (x, expr(v)) }; Case(w, oe.map(expr))
      case Cast(x, t)           => Cast(expr(x), t)
      case TryCast(x, t)        => TryCast(expr(x), t)
      case Lambda(ps, b)        => Lambda(ps, expr(b))
      case Struct(fs)           => Struct(fs.map { case (f, v) => f -> expr(v) })
      case Over(fn, pb, ob)     => val f = expr(fn); val p = pb.map(expr); Over(f, p, ob.map(key))
    }
    def key(k: SqlRel.SortKey): SqlRel.SortKey = k.copy(expr = expr(k.expr))
    def go(r: SqlRel): SqlRel = r match {
      case t: SqlRel.TableRef => t
      case SqlRel.OneRow      => SqlRel.OneRow
      case s: SqlRel.Select =>
        val from = go(s.from)
        val projs = s.projections.map(p => { val x = expr(p.expr); SqlRel.Proj(x, alias(p.alias)) })
        val where = s.where.map(expr)
        val groupBy = s.groupBy.map(expr)
        val having = s.having.map(expr)
        val out = s.copy(projections = projs, from = from, where = where, groupBy = groupBy, having = having,
          orderBy = s.orderBy.map(key))
        // A full read-back the renaming makes the identity is the relation it reads.
        out match {
          case SqlRel.Select(ps, SqlRel.AliasRel(t: SqlRel.TableRef, Full), None, Nil, None, false, Nil, None)
              if ps.forall { case SqlRel.Proj(Col(c), a) => a.forall(_ == c); case _ => false } => t
          case other => other
        }
      case SqlRel.Join(l, rr, kind, on, using) =>
        val left = go(l); val right = go(rr)
        SqlRel.Join(left, right, kind, on.map(expr), using.map(name))
      case SqlRel.UnionAll(parts)                 => SqlRel.UnionAll(parts.map(go))
      case SqlRel.LateralView(in, g, a, cs, o)    => val i = go(in); SqlRel.LateralView(i, expr(g), a, cs.map(name), o)
      case SqlRel.AliasRel(x, a)                  => SqlRel.AliasRel(go(x), a)
      case SqlRel.With(ctes, body)                => val cs = ctes.map { case (n, c) => n -> go(c) }; SqlRel.With(cs, go(body))
      case SqlRel.Recursive(ins, n, cols, level, a, st, body) =>
        val is = ins.map { case (m, c) => m -> go(c) }; val an = go(a); val stp = go(st)
        SqlRel.Recursive(is, n, cols.map(name), level, an, stp, go(body))
    }
    val out = go(rel)
    (out, renamed.toMap)
  }

  /** The alias of a read-back of every column, and of some of them. */
  private val Full = "__cn"
  private val Some_ = "__cs"

  /** `ref`, a relation stored under the names [[canonical]] gave it, read back as the columns `columns` of the relation
    * it was made from, `renamed` the renaming. `all` says the columns are all of them, so a read-back that a later
    * renaming makes the identity is `ref` itself. A relation with no binder column is `ref` itself. */
  def readBack(ref: SqlRel, columns: Seq[String], renamed: Map[String, String], all: Boolean = true): SqlRel =
    if (!columns.exists(renamed.contains)) ref
    else SqlRel.Select(columns.map(c => renamed.get(c).fold(SqlRel.Proj(Col(c)))(k => SqlRel.Proj(Col(k), c))),
      SqlRel.AliasRel(ref, if (all) Full else Some_))
}
