package com.databricks.cql.passes

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._

/** Normalize step: bind `ParameterRef`s to values (TECH-CONFIG, LANG-PARAMETER). CQL parameters
  * are constants for a run — "literal/parameter scalars as broadcasts" (Phase 1). Phase 1 binds
  * each `ParameterRef` to its declared default; engine-supplied overrides are a later seam. A
  * parameter with neither a bound value nor a default fails loudly (CORE-NO-SILENT-MISLOWER).
  * Runs after function inlining so parameters referenced inside inlined bodies are bound too. */
object ParameterResolver {

  def normalize(lib: Library): Library = {
    if (lib.parameters.isEmpty) lib
    else {
      val defaults: Map[String, Expr] =
        lib.parameters.collect { case ParameterDef(name, _, Some(default)) => name -> default }.toMap
      // ARCH-IR: a node read in several places is one node (an inlined function's argument read in several places of
      // its body). The substitution is a function of the node alone, so each node is rewritten once and every place
      // that reads it reads that one rewrite. Rewriting each place apart would copy the node once per path to it.
      val done = new java.util.IdentityHashMap[Expr, Expr]()
      def substitute(expr: Expr): Expr = {
        val hit = done.get(expr)
        if (hit != null) hit else { val out = substituteNode(expr, defaults, substitute); done.put(expr, out); out }
      }
      val rewritten = lib.statements.map {
        case e: ExpressionDef => e.copy(expression = substitute(e.expression))
        case other            => other
      }
      lib.copy(statements = rewritten)
    }
  }

  /** `expr` with its parameter references bound, its children through `substitute`. */
  private def substituteNode(expr: Expr, defaults: Map[String, Expr], substitute: Expr => Expr): Expr = expr match {
    case ParameterRef(name, _) =>
      // Recurse into the default so a default that itself references a parameter resolves too
      // (acyclic — CQL forbids parameter cycles).
      substitute(
        defaults.getOrElse(name,
          throw UnsupportedNode("ParameterRef",
            s"parameter '$name' has no default and no bound value (Phase 1 supports defaulted parameters)")))
    case other =>
      other.withNewChildren(other.children.map {
        case e: Expr => substitute(e)
        case c       => c
      }).asInstanceOf[Expr]
  }
}
