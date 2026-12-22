package com.databricks.cql.passes

import com.databricks.cql.ir._
import com.databricks.cql.sema.ExtensionModel

/** Normalize step (DATA-MODEL-SCHEMA, BUILD-MODEL-EXTENSIONS): read a model's extension value from its typed slot.
  *
  * The translator expands a model element backed by an extension (`Patient.race`, `R.ombCategory`) into a query
  * over the owner's `extension` list, filtered on the extension's `url`, that returns `$this.value` (HL7 CQL 1.5.3
  * Author's Guide, Choice Types: `value` is the extension's `value[x]`). The data holds `value[x]` as typed slots
  * (`valueCoding`, `valueString`), so this rewrites each `value` read of such a query to the slots
  * [[ExtensionModel.valueSlots]] gives for its url, coalesced when FHIR has several for one type.
  *
  * A sub-extension's url is relative (`ombCategory`), so its owner's url decides it: the owner is an extension query
  * written in place, or an alias or `let` bound to one in an enclosing query. An extension no supported model
  * declares is left as it is, so a read of its bare `value` fails loudly in Spark (CORE-NO-SILENT-MISLOWER). */
object ExtensionValueResolver {

  /** The extension an expression denotes: its absolute url, or for a sub-extension its owner's url and its own. */
  private final case class Ext(parent: Option[String], url: String) {
    def identity: String = parent.fold(url)(p => s"$p|$url")
  }

  def normalize(lib: Library): Library = {
    // ARCH-IR: a node read in several places is one node (an inlined function's argument read in several places of
    // its body). The rewrite is a function of the node and the extension urls in scope around it, so each node is
    // rewritten once per scope and every place that reads it in that scope reads that one rewrite. Rewriting each
    // place apart would copy the node once per path to it.
    val done = new java.util.IdentityHashMap[Expr, java.util.HashMap[Map[String, String], Expr]]()
    def rewrite(e: Expr, scope: Map[String, String]): Expr = {
      val byScope = done.computeIfAbsent(e, _ => new java.util.HashMap[Map[String, String], Expr]())
      val hit = byScope.get(scope)
      if (hit != null) hit else { val out = rewriteNode(e, scope, rewrite); byScope.put(scope, out); out }
    }
    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = rewrite(e.expression, Map.empty))
      case other            => other
    })
  }

  /** `scope`: the absolute url each enclosing alias or `let` is bound to an extension of. */
  private def rewriteNode(e: Expr, scope: Map[String, String], rewrite: (Expr, Map[String, String]) => Expr): Expr = e match {
    case q: Query =>
      val bound = q.sources.flatMap(s => absoluteUrl(s.expr, scope).map(s.alias -> _)).toMap
      val lets = q.lets.foldLeft(Map.empty[String, String]) { (m, l) =>
        absoluteUrl(l.expr, scope ++ bound ++ m).fold(m)(u => m + (l.identifier -> u)) }
      val inner = scope ++ bound ++ lets
      // ARCH-TYPE-DIRECTED-LOWER: the query rebuilt over rewritten clauses keeps its type. One whose slots are read
      // below may change type, so it keeps none.
      val rest = Expr.carry(q, q.copy(
        sources       = q.sources.map(s => s.copy(expr = rewrite(s.expr, scope))),
        lets          = q.lets.map(l => l.copy(expr = rewrite(l.expr, inner))),
        where         = q.where.map(rewrite(_, inner)),
        returnExpr    = q.returnExpr.map(rewrite(_, inner)),
        sort          = q.sort.map(si => si.copy(expr = si.expr.map(rewrite(_, inner)))),
        aggregate     = q.aggregate.map(a => a.copy(starting = rewrite(a.starting, scope), body = rewrite(a.body, inner))),
        relationships = q.relationships.map(r => r.copy(expr = rewrite(r.expr, scope), suchThat = rewrite(r.suchThat, inner)))))
      extensionOf(q, scope).flatMap(x => ExtensionModel.valueSlots(x.parent, x.url).map(x -> _)) match {
        case Some((_, slots)) =>
          val read = new java.util.IdentityHashMap[Expr, Expr]()
          def rd(x: Expr): Expr = readSlots(x, q.sources.head.alias, slots, read)
          rest.copy(
            lets          = rest.lets.map(l => l.copy(expr = rd(l.expr))),
            where         = rest.where.map(rd),
            returnExpr    = rest.returnExpr.map(rd),
            sort          = rest.sort.map(si => si.copy(expr = si.expr.map(rd))),
            relationships = rest.relationships.map(r => r.copy(suchThat = rd(r.suchThat))))
        case None => rest
      }
    case other =>
      other.withNewChildren(other.children.map { case c: Expr => rewrite(c, scope); case c => c }).asInstanceOf[Expr]
  }

  /** The extension a one-source query over `<owner>.extension`, filtered on a literal `url`, reads. */
  private def extensionOf(q: Query, scope: Map[String, String]): Option[Ext] = q.sources match {
    case Seq(QuerySource(alias, Property(owner, ownerScope, "extension"))) =>
      urlFilter(q.where, alias).flatMap { url =>
        if (url.contains("://")) Some(Ext(None, url))
        else {
          val parent = owner.flatMap(absoluteUrl(_, scope)).orElse(ownerScope.flatMap(scope.get))
          parent.map(p => Ext(Some(p), url))
        }
      }
    case _ => None
  }

  /** The absolute url of the extension an expression is (a `SingletonFrom` of, or a reference to, an extension
    * query). A sub-extension has none: no model nests a sub-extension's own sub-extensions. */
  private def absoluteUrl(e: Expr, scope: Map[String, String]): Option[String] = e match {
    case SingletonFrom(inner)             => absoluteUrl(inner, scope)
    case q: Query                         => extensionOf(q, scope).collect { case Ext(None, u) => u }
    case AliasRef(a)                      => scope.get(a)
    case QueryLetRef(n)                   => scope.get(n)
    case _                                => None
  }

  /** The literal `url` a `where` requires of `alias` (`ToString(alias.url) = 'u'` or `~`, either order). */
  private def urlFilter(where: Option[Expr], alias: String): Option[String] = {
    def isUrl(x: Expr): Boolean = x match {
      case Property(None, Some(`alias`), "url")                     => true
      case Property(Some(AliasRef(`alias`)), None, "url")           => true
      case FunctionRef("ToString", Some("FHIRHelpers"), Seq(in), _) => isUrl(in)
      case _                                                        => false
    }
    def literal(x: Expr): Option[String] = x match {
      case Literal(t, Some(v)) if t.endsWith("String") => Some(v)
      case _                                           => None
    }
    where.toSeq.flatMap(_.collect {
      case Equal(l, r) if isUrl(l)      => literal(r)
      case Equal(l, r) if isUrl(r)      => literal(l)
      case Equivalent(l, r) if isUrl(l) => literal(r)
      case Equivalent(l, r) if isUrl(r) => literal(l)
    }.flatten).headOption
  }

  /** `alias.value…` read from the slots, the first set one where there are several. A nested query that binds the
    * same alias name shadows it. `done` holds each node's rewrite for this alias and these slots, so a node read in
    * several places is rewritten once (ARCH-IR). */
  private def readSlots(e: Expr, alias: String, slots: Seq[String], done: java.util.IdentityHashMap[Expr, Expr]): Expr = {
    val hit = done.get(e)
    if (hit != null) hit
    else {
      val out = e match {
        case Property(src, sc, path) if (path == "value" || path.startsWith("value.")) &&
            (sc.contains(alias) || src.contains(AliasRef(alias))) =>
          val reads = slots.map(s => Property(src, sc, s + path.drop("value".length)): Expr)
          if (reads.size == 1) reads.head else Coalesce(reads)
        case q: Query if q.sources.exists(_.alias == alias) || q.lets.exists(_.identifier == alias) => q
        case other =>
          other.withNewChildren(other.children.map { case c: Expr => readSlots(c, alias, slots, done); case c => c })
            .asInstanceOf[Expr]
      }
      done.put(e, out)
      out
    }
  }
}
