package com.databricks.cql.passes

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._
import com.databricks.cql.ir.CqlType._

/** Normalize step (LANG-INTERVAL-PRECISION): decide an `In` that names a precision by its container's type.
  *
  * `X during day of Y` with a point `X` translates to ELM `In(X, Y, Day)`. Over an interval it is the point's unit
  * interval included in `Y` at that precision, and a null point stays null (HL7 CQL 1.5.3 Reference, Interval
  * Operators, In). The ELM does not always type `Y`: a FHIRHelpers `ToInterval` or a user function call carries no
  * result type. So the loader keeps an [[InAtPrecision]], and this step types the container after inlining, threading
  * the query alias scope as [[TypeEncoding.typeOf]] does. A precision over any other container is not modeled and
  * fails loudly (CORE-NO-SILENT-MISLOWER). */
object PrecisionInResolver {

  import TypeEncoding.{TypeCtx, typeOf, ctxOf}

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

  private def aliasType(sourceType: CqlType): CqlType = sourceType match {
    case ListType(e) => e
    case t           => t
  }

  /** `expr` rewritten in `ctx`, its children through `rewrite`. */
  private def rewriteNode(expr: Expr, ctx: TypeCtx, rewrite: (Expr, TypeCtx) => Expr): Expr = expr match {
    case InAtPrecision(element, container, precision, typedInterval) =>
      val (l, r) = (rewrite(element, ctx), rewrite(container, ctx))
      val interval = typedInterval || (typeOf(r, ctx) match { case IntervalType(_) => true; case _ => false })
      if (!interval)
        throw UnsupportedNode("In", s"'In' with precision '$precision' over a non-interval operand is not modeled")
      If(IsNull(l), NullExpr(), IncludedIn(IntervalExpr(Some(l), Some(l), lowClosed = true, highClosed = true), r, Some(precision)))
    case q: Query =>
      // Sources type in the enclosing scope; the other clauses see the aliases this query introduces.
      val innerCtx = q.sources.foldLeft(ctx) { (c, s) => c.withAlias(s.alias, aliasType(typeOf(s.expr, c))) }
      val relCtx   = q.relationships.foldLeft(innerCtx) { (c, r) => c.withAlias(r.alias, aliasType(typeOf(r.expr, innerCtx))) }
      val (newLets, bodyCtx) = q.lets.foldLeft((Vector.empty[LetClause], relCtx)) { case ((acc, c), l) =>
        (acc :+ l.copy(expr = rewrite(l.expr, c)), c.withAlias(l.identifier, typeOf(l.expr, c)))
      }
      Expr.carry(q, q.copy(
        sources       = q.sources.map(s => s.copy(expr = rewrite(s.expr, ctx))),
        where         = q.where.map(rewrite(_, bodyCtx)),
        returnExpr    = q.returnExpr.map(rewrite(_, bodyCtx)),
        sort          = q.sort.map(si => si.copy(expr = si.expr.map(rewrite(_, bodyCtx)))),
        aggregate     = q.aggregate.map(a => a.copy(starting = rewrite(a.starting, ctx), body = rewrite(a.body, bodyCtx))),
        relationships = q.relationships.map(r => r.copy(expr = rewrite(r.expr, innerCtx), suchThat = rewrite(r.suchThat, bodyCtx))),
        lets          = newLets))
    case other =>
      other.withNewChildren(other.children.map {
        case e: Expr => rewrite(e, ctx)
        case c       => c
      }).asInstanceOf[Expr]
  }
}
