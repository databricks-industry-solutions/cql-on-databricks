package com.databricks.cql.passes

import com.databricks.cql.ir._

/** Normalize step (LANG-QUERY): fuse a query whose single source is a CORRELATED filter query into one query.
  *
  * `(Q A where p) L where r` is `Q L where p[A := L] and r` when the inner query only filters: one source, no
  * `return`, `sort`, `aggregate`, `let` or relationship. The inner query yields the elements of `Q` for which `p`
  * is true, in order, so the outer query sees the same elements under `L`, and `p and r` is true exactly when both
  * are (CQL Reference, Logical Operators, And; Author's Guide, Queries: a query source may be any expression).
  *
  * It fires only when the inner query references an ENCLOSING alias (`Visit` in
  * `exists ((Visit.diagnoses()) D where D.code in "Injury")`). Lowered as a nested source, such a query loses the
  * enclosing alias; fused, it is one query whose `where` reads it, the form a correlated `exists` already lowers.
  * An uncorrelated nested source lowers as it is, so it is left untouched and every existing plan stays
  * byte-identical. Nor does it fire when `p` already reads a different binding named `L`, since the rename would
  * capture it; when `A` and `L` are the same name (an inlined fluent filter often reuses it), the rename is a no-op. */
object CorrelatedSourceFusion {

  def normalize(lib: Library): Library = {
    // ARCH-IR: a node read in several places is one node. Its rewrite is a function of the node and the aliases in
    // scope around it, so each node is rewritten once per scope and every place that reads it in that scope reads
    // that one rewrite. Rewriting each place apart would copy the node once per path to it.
    val done = new java.util.IdentityHashMap[Expr, java.util.HashMap[Set[String], Expr]]()
    def rewrite(expr: Expr, enclosing: Set[String]): Expr = {
      val byScope = done.computeIfAbsent(expr, _ => new java.util.HashMap[Set[String], Expr]())
      val hit = byScope.get(enclosing)
      if (hit != null) hit else { val out = rewriteNode(expr, enclosing, rewrite); byScope.put(enclosing, out); out }
    }
    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = rewrite(e.expression, Set.empty))
      case other            => other
    })
  }

  /** Rewrite bottom-up, the children through `rewrite`. `enclosing` is the aliases in scope around `expr`. */
  private def rewriteNode(expr: Expr, enclosing: Set[String], rewrite: (Expr, Set[String]) => Expr): Expr = expr match {
    case q: Query =>
      // Sources and relationship sources see the enclosing scope; every other clause also sees this query's
      // aliases and lets.
      val inner = enclosing ++ q.sources.map(_.alias) ++ q.relationships.map(_.alias) ++ q.lets.map(_.identifier)
      val q2 = Expr.carry(q, q.copy(
        sources       = q.sources.map(s => s.copy(expr = rewrite(s.expr, enclosing))),
        lets          = q.lets.map(l => l.copy(expr = rewrite(l.expr, inner))),
        where         = q.where.map(rewrite(_, inner)),
        returnExpr    = q.returnExpr.map(rewrite(_, inner)),
        sort          = q.sort.map(si => si.copy(expr = si.expr.map(rewrite(_, inner)))),
        aggregate     = q.aggregate.map(a => a.copy(starting = rewrite(a.starting, enclosing), body = rewrite(a.body, inner))),
        relationships = q.relationships.map(r => r.copy(expr = rewrite(r.expr, enclosing), suchThat = rewrite(r.suchThat, inner)))))
      fuse(q2, enclosing).getOrElse(q2)
    case other =>
      other.withNewChildren(other.children.map {
        case e: Expr => rewrite(e, enclosing)
        case c       => c
      }).asInstanceOf[Expr]
  }

  private def fuse(q: Query, enclosing: Set[String]): Option[Query] = q.sources match {
    case Seq(QuerySource(outerAlias, qi: Query))
        if qi.sources.sizeIs == 1 && qi.returnExpr.isEmpty && !qi.returnDistinct && qi.sort.isEmpty &&
          qi.aggregate.isEmpty && qi.relationships.isEmpty && qi.lets.isEmpty &&
          reads(qi, enclosing) &&
          (qi.sources.head.alias == outerAlias || !qi.where.exists(readsAlias(_, outerAlias))) =>
      val src = qi.sources.head
      val p = qi.where.map(renameAlias(_, src.alias, outerAlias))
      val where = (p, q.where) match {
        case (Some(a), Some(b)) => Some(And(a, b))
        case (a, b)             => a.orElse(b)
      }
      Some(Expr.carry(q, q.copy(sources = Seq(QuerySource(outerAlias, src.expr)), where = where)))
    case _ => None
  }

  /** True iff the inner query reads an enclosing alias: it is correlated. */
  private def reads(qi: Query, enclosing: Set[String]): Boolean =
    enclosing.exists(a => readsAlias(qi, a))

  private def readsAlias(e: Expr, alias: String): Boolean = e.exists {
    case AliasRef(`alias`)                => true
    case Property(_, Some(`alias`), _)    => true
    case _                                => false
  }

  /** Rename alias `from` to `to` in `e`, as an `AliasRef` and as a `Property` scope, stopping at a nested query
    * that re-binds `from`. */
  private def renameAlias(e: Expr, from: String, to: String): Expr = e match {
    case a @ AliasRef(`from`)                 => Expr.carry(a, AliasRef(to))
    case p @ Property(src, Some(`from`), path) => Expr.carry(p, Property(src.map(renameAlias(_, from, to)), Some(to), path))
    case q: Query if (q.sources.map(_.alias) ++ q.relationships.map(_.alias) ++ q.lets.map(_.identifier)).contains(from) =>
      // The nested query re-binds `from`: only its sources still see the outer binding.
      Expr.carry(q, q.copy(sources = q.sources.map(s => s.copy(expr = renameAlias(s.expr, from, to)))))
    case other =>
      other.withNewChildren(other.children.map {
        case c: Expr => renameAlias(c, from, to)
        case c       => c
      }).asInstanceOf[Expr]
  }
}
