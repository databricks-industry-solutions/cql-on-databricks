package com.databricks.cql.passes

import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.lower.Encoding

/** Normalize step: eliminate a CORRELATED scalar-source "let-query" by substitution (LANG-QUERY).
  *
  * CQL uses a single-source query with only a `return` as a let-binding: `(e) a return body`. When the
  * source `e` is SINGULAR (not a list), it binds `a = e` once and yields `body`, or null when `e` is null — exactly
  * `if e is null then null else body[a := e]`.
  * A helper fluent that builds an onset-to-abatement interval uses this idiom (`(end of condition.abatementSpan())
  * abatementDate return …`); after [[FunctionInliner]] substitutes `condition` with the CALLER's query
  * alias `C`, the let-query's source references that OUTER alias, so lowering the nested query fails
  * (`AliasRef 'C' referenced outside a query`). Inlining the let removes the nested query: the
  * abatement/onset expressions land directly in the enclosing clause, scope-bound to `C`.
  *
  * Fires ONLY when BOTH hold: (1) the source is non-list (`encodingOf` scalar — a list source is a
  * genuine map/filter and must not collapse); (2) the source references an ENCLOSING query alias (it is
  * CORRELATED — the only case that escapes). A self-contained scalar let-query lowers fine as-is, so we
  * leave it untouched to keep every existing plan byte-identical (no golden churn). Type-/scope-driven
  * (ARCH-TYPE-ATTR), threading the alias scope exactly as [[TypeEncoding.typeOf]] does. */
object LetQueryInliner {

  import TypeEncoding.{TypeCtx, typeOf, encodingOf, ctxOf}

  def normalize(lib: Library): Library = {
    val ctx = ctxOf(lib)
    // ARCH-IR: a node read in several places is one node (an inlined function's argument read in several places of
    // its body). The rewrite is a function of the node and the aliases in scope around it, so each node is rewritten
    // once per scope and every place that reads it in that scope reads that one rewrite. Every context of a run grows
    // from `ctx` by its aliases alone, so the aliases are the scope. Rewriting each place apart would copy the node
    // once per path to it.
    val done = new java.util.IdentityHashMap[Expr, java.util.HashMap[Map[String, CqlType], Expr]]()
    def rewrite(expr: Expr, c: TypeCtx): Expr = {
      val byScope = done.computeIfAbsent(expr, _ => new java.util.HashMap[Map[String, CqlType], Expr]())
      val hit = byScope.get(c.aliases)
      if (hit != null) hit else { val out = rewriteNode(expr, c, rewrite); byScope.put(c.aliases, out); out }
    }
    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = rewrite(e.expression, ctx))
      case other            => other
    })
  }

  /** The element type an alias binds over a source: a list source binds the ELEMENT, a singular
    * source binds the value itself (mirrors `typeOf`'s alias-scope rule). */
  private def aliasType(sourceType: CqlType): CqlType = sourceType match {
    case ListType(e) => e
    case t           => t
  }

  /** `expr` rewritten in `ctx`, its children through `rewrite`. */
  private def rewriteNode(expr: Expr, ctx: TypeCtx, rewrite: (Expr, TypeCtx) => Expr): Expr = expr match {
    case q: Query =>
      // Sources type in the ENCLOSING scope; the rest see the aliases this query introduces.
      val innerCtx = q.sources.foldLeft(ctx) { (c, s) => c.withAlias(s.alias, aliasType(typeOf(s.expr, c))) }
      val relCtx   = q.relationships.foldLeft(innerCtx) { (c, r) => c.withAlias(r.alias, aliasType(typeOf(r.expr, innerCtx))) }
      // `let` bindings see the source/relationship aliases + earlier lets (dependency-ordered); the
      // remaining clauses see the lets too. `bodyCtx == relCtx` when there are no lets (no behaviour
      // change for let-free queries). Threading them PRESERVES the clause — a rebuild that dropped
      // `lets` would silently discard the bindings (they default to Nil).
      val (newLets, bodyCtx) = q.lets.foldLeft((Vector.empty[LetClause], relCtx)) { case ((acc, c), l) =>
        (acc :+ l.copy(expr = rewrite(l.expr, c)), c.withAlias(l.identifier, typeOf(l.expr, c)))
      }
      val q2 = Expr.carry(q, Query(
        sources        = q.sources.map(s => s.copy(expr = rewrite(s.expr, ctx))),
        where          = q.where.map(rewrite(_, bodyCtx)),
        returnExpr     = q.returnExpr.map(rewrite(_, bodyCtx)),
        returnDistinct = q.returnDistinct,
        sort           = q.sort.map(si => si.copy(expr = si.expr.map(rewrite(_, bodyCtx)))),
        aggregate      = q.aggregate.map(a => a.copy(starting = rewrite(a.starting, ctx), body = rewrite(a.body, bodyCtx))),
        relationships  = q.relationships.map(r => r.copy(expr = rewrite(r.expr, innerCtx), suchThat = rewrite(r.suchThat, bodyCtx))),
        lets           = newLets))
      inlineLet(q2, ctx).getOrElse(q2)
    case other =>
      other.withNewChildren(other.children.map {
        case e: Expr => rewrite(e, ctx)
        case c       => c
      }).asInstanceOf[Expr]
  }

  /** If `q` is a CORRELATED scalar-source let-query, return `if source is null then null else body[alias := source]`;
    * else `None`. CQL Developer's Guide, Non-Retrieve Queries: "If all the sources of a query evaluate to null, the
    * result is null", so the return clause runs only for a value that is not null. */
  private def inlineLet(q: Query, ctx: TypeCtx): Option[Expr] =
    q.returnExpr.filter(_ =>
      q.sources.size == 1 && q.where.isEmpty && q.sort.isEmpty && q.aggregate.isEmpty &&
        q.relationships.isEmpty && q.lets.isEmpty)
      .flatMap { body =>
        val src = q.sources.head
        val correlated = referencesEnclosingAlias(src.expr, ctx.aliases.keySet)
        encodingOf(typeOf(src.expr, ctx)) match {
          case Encoding.Scalar if correlated =>
            Some(Expr.carry(q, If(IsNull(src.expr), Expr.carry(q, NullExpr()), substituteAlias(body, src.alias, src.expr))))
          case _                             => None
        }
      }

  /** True iff `e` references any alias in `names` (the enclosing-query scope) — i.e. the let-query is
    * correlated and would escape its enclosing alias if lowered as a nested query. */
  private def referencesEnclosingAlias(e: Expr, names: Set[String]): Boolean =
    names.nonEmpty && e.exists { case AliasRef(n) => names.contains(n); case _ => false }

  /** Replace every read of `alias` with `replacement`, stopping at any nested query that re-binds `alias`. A read is
    * an `AliasRef` or a property read scoped to the alias (`P.rank`, which the translator emits as a `Property`
    * with the alias as its scope); the latter becomes the same property read off `replacement`. */
  private def substituteAlias(expr: Expr, alias: String, replacement: Expr): Expr = {
    // ARCH-IR: each node of `expr` is substituted once, so a node read in several places stays one node.
    val done = new java.util.IdentityHashMap[Expr, Expr]()
    def go(e: Expr): Expr = {
      val hit = done.get(e)
      if (hit != null) hit
      else {
        val out = e match {
          case AliasRef(`alias`) => replacement
          case p @ Property(None, Some(`alias`), path) => Expr.carry(p, Property(Some(replacement), None, path))
          case q: Query if (q.sources.map(_.alias) ++ q.relationships.map(_.alias) ++ q.lets.map(_.identifier)).contains(alias) => q
          case other =>
            other.withNewChildren(other.children.map {
              case c: Expr => go(c)
              case c       => c
            }).asInstanceOf[Expr]
        }
        done.put(e, out)
        out
      }
    }
    go(expr)
  }
}
