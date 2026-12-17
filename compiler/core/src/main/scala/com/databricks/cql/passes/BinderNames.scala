package com.databricks.cql.passes

import com.databricks.cql.ir._

import scala.collection.mutable

/** ARCH-RESOLVED-NAMES: every query binder (a source alias, a `let`, a related source, an `aggregate` accumulator) has a
  * name unique within its define, so a name identifies its binder and no inlined body can capture an argument's alias.
  *
  * A define's binders are named in order, outermost first. The first binder of a name keeps it. A later binder of a
  * used name takes `<name>_<k>`, the least `k` from 2 whose name no binder of the library has. Every reference to a
  * binder (`AliasRef`, `QueryLetRef`, a scope-rooted `Property`) follows the binder it resolves to by CQL scoping
  * (HL7 CQL 1.5.3 Author's Guide, Queries: an alias is in scope only in its own query; an inner binder of the same
  * name hides the outer one). `FunctionInliner` names an inlined body's binders with the same [[Namer]], so they never
  * take a name the define already uses. */
object BinderNames {

  /** The fresh names of one define. `used` holds the names its binders already have, `reserved` every binder name of
    * the library, which a generated name avoids. */
  final class Namer(reserved: Set[String], initiallyUsed: Iterable[String] = Nil) {
    private val used = mutable.Set.empty[String] ++= initiallyUsed

    /** `name` if no binder of the define has it yet, else `<name>_<k>`. The result is then used. */
    def fresh(name: String): String = {
      val chosen =
        if (!used(name)) name
        else Iterator.from(2).map(k => s"${name}_$k").find(n => !used(n) && !reserved(n)).get
      used += chosen
      chosen
    }
  }

  /** The names `q` itself binds, in the order it binds them. */
  def bindersOf(q: Query): Seq[String] =
    q.sources.map(_.alias) ++ q.lets.map(_.identifier) ++ q.relationships.map(_.alias) ++
      q.aggregate.map(_.identifier).toSeq

  /** Every binder name in `e`, nested queries included. */
  def bindersIn(e: Expr): Seq[String] = e.collect { case q: Query => bindersOf(q) }.flatten

  /** Every binder name of a library's defines and function bodies. */
  def bindersIn(lib: Library): Set[String] = lib.statements.flatMap {
    case d: ExpressionDef => bindersIn(d.expression)
    case f: FunctionDef   => bindersIn(f.body)
    case _                => Nil
  }.toSet

  /** Each define with its binders named by [[rename]]. Function bodies are left as they are: inlining names them. */
  def normalize(lib: Library): Library = {
    val reserved = bindersIn(lib)
    lib.copy(statements = lib.statements.map {
      case d: ExpressionDef => d.copy(expression = rename(d.expression, new Namer(reserved)))
      case other            => other
    })
  }

  /** `e` with each binder named by `namer`, and each reference following its binder. A reference with no binder in
    * `e` (an operand, or an alias of an enclosing query) keeps its name. */
  def rename(e: Expr, namer: Namer): Expr = new Renamer(namer).go(e, Map.empty)

  private def carry[T <: Expr](from: Expr, to: T): T = { to.elmResultType = from.elmResultType; to }

  /** One renaming. Two equal queries in the same scope are one value, so the second is renamed as the first was: they
    * stay equal, and a pass that shares equal expressions still shares them. */
  private final class Renamer(namer: Namer) {
    private val done = mutable.HashMap.empty[(Query, Map[String, String]), Expr]

    def go(e: Expr, env: Map[String, String]): Expr = e match {
      case AliasRef(n)    => env.get(n).fold(e)(m => carry(e, AliasRef(m)))
      case QueryLetRef(n) => env.get(n).fold(e)(m => carry(e, QueryLetRef(m)))
      case Property(src, scope, path) =>
        carry(e, Property(src.map(go(_, env)), scope.map(s => env.getOrElse(s, s)), path))
      case q: Query =>
        done.get((q, env)) match {
          case Some(same) => same
          case None       => val r = query(q, env); done((q, env)) = r; r
        }
      case other =>
        other.withNewChildren(other.children.map {
          case x: Expr => go(x, env)
          case c       => c
        }).asInstanceOf[Expr]
    }

    private def query(q: Query, env: Map[String, String]): Expr = {
      // The query names its own binders before any nested query names one.
      val sourceNames = q.sources.map(s => namer.fresh(s.alias))
      val letNames = q.lets.map(l => namer.fresh(l.identifier))
      val relationshipNames = q.relationships.map(r => namer.fresh(r.alias))
      val aggregateName = q.aggregate.map(a => namer.fresh(a.identifier))
      // A source and a `let` see the ones before it (as TypeEncoding types them); every other clause sees them all.
      var inQuery = env
      val sources = q.sources.zip(sourceNames).map { case (s, m) =>
        val x = go(s.expr, inQuery); inQuery += s.alias -> m; QuerySource(m, x)
      }
      val lets = q.lets.zip(letNames).map { case (l, m) =>
        val x = go(l.expr, inQuery); inQuery += l.identifier -> m; LetClause(m, x)
      }
      val scope = inQuery
      val relationships = q.relationships.zip(relationshipNames).map { case (r, m) =>
        r.copy(alias = m, expr = go(r.expr, scope), suchThat = go(r.suchThat, scope + (r.alias -> m)))
      }
      val aggregate = q.aggregate.zip(aggregateName).map { case (a, m) =>
        a.copy(identifier = m, starting = go(a.starting, scope), body = go(a.body, scope + (a.identifier -> m)))
      }
      carry(q, q.copy(
        sources = sources,
        lets = lets,
        where = q.where.map(go(_, scope)),
        returnExpr = q.returnExpr.map(go(_, scope)),
        sort = q.sort.map(s => s.copy(expr = s.expr.map(go(_, scope)))),
        aggregate = aggregate,
        relationships = relationships))
    }
  }
}
