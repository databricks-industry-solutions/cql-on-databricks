package com.databricks.cql.verify

import com.databricks.cql.error.{ReferenceCycle, TypeError, VerifierError}
import com.databricks.cql.ir._
import com.databricks.cql.passes.{BinderNames, FunctionInliner, TypeEncoding}

/** A verifier pass: a cheap assertion of a post-condition at a pass boundary, run in
  * test/debug builds (CONF-VERIFIER, ARCH-ROBUSTNESS pillar 4; cf. LLVM's verifier and
  * Catalyst's `CheckAnalysis`).
  *
  * The point is locality: a verifier failure points at the pass boundary that produced
  * it, so bugs are caught where they originate, not three passes downstream as a wrong
  * rate. Verifiers throw `VerifierError` (a CompileError) on failure.
  */
trait Verifier {
  /** The pass this verifier guards (used in the failure message). */
  def pass: String
  def verify(node: IrNode): Unit
}

object Verifier {

  /** Run a sequence of verifiers; the first failure throws. */
  def runAll(node: IrNode, verifiers: Seq[Verifier]): Unit =
    verifiers.foreach(_.verify(node))

  /** Post-Load (CONF-VERIFIER, CORE-NO-SILENT-MISLOWER): no unmodeled ELM, as `UnknownExpr` or `UnknownStatement`, in
    * the library Normalize receives. It runs in every build, before any Normalize pass: a pass that types the tree
    * (`PrecisionInResolver`, `LetQueryInliner`) would otherwise reach the unknown node first and fail with a type error
    * that does not name the construct. No pass makes an unknown node, so none can appear later. */
  object OnlyKernelNodes extends Verifier {
    val pass = "Load"
    def verify(node: IrNode): Unit = {
      val offenders = node.collect {
        case u: UnknownExpr      => s"UnknownExpr(${u.elmType})"
        case u: UnknownStatement => s"UnknownStatement(${u.elmType}${u.name.fold("")(n => s" '$n'")})"
      }
      if (offenders.nonEmpty)
        throw VerifierError(pass,
          s"unmodeled ELM after Load: ${offenders.distinct.mkString(", ")}")
    }
  }

  /** Post-Type/Encoding (ARCH-TYPE-ATTR / CONF-VERIFIER / ARCH-ROBUSTNESS pillar 4): every
    * expression in the kernel types successfully. Types are recomputable (see
    * [[com.databricks.cql.passes.TypeEncoding]]), so this asserts the invariant on the
    * kernel that Lower consumes; it moves ahead of Normalize once type-directed desugaring
    * (Phase 4) begins consuming types. A genuinely untypeable node surfaces as a `TypeError`,
    * re-raised here as a `VerifierError` pointing at the offending define. [[OnlyKernelNodes]] has already
    * rejected an unmodeled construct after Load. */
  object WellTyped extends Verifier {
    val pass = "Type/Encoding"
    def verify(node: IrNode): Unit = node match {
      case lib: Library =>
        val ctx = TypeEncoding.ctxOf(lib)
        lib.statements.foreach {
          case e: ExpressionDef =>
            try { TypeEncoding.typeOf(e.expression, ctx); () }
            catch { case t: TypeError => throw VerifierError(pass, s"define '${e.name}': ${t.getMessage}") }
          case f: FunctionDef =>
            try { TypeEncoding.typeOf(f.body, ctx); () }
            catch { case t: TypeError => throw VerifierError(pass, s"function '${f.name}': ${t.getMessage}") }
          case _: UnknownStatement => () // OnlyKernelNodes is the gate for these
        }
      case _ => () // verifier runs on the library root
    }
  }

  /** Post-Normalize (ARCH-RESOLVED-NAMES, CONF-VERIFIER): in each define, no query binder hides an enclosing binder of
    * the same name, and binders that share a name belong to equal queries (copies of one value, such as a `let` read
    * twice). So a binder's name identifies it. */
  object ResolvedNames extends Verifier {
    val pass = "Normalize"
    def verify(node: IrNode): Unit = node match {
      case lib: Library =>
        lib.statements.foreach {
          case d: ExpressionDef =>
            val byName = scala.collection.mutable.Map.empty[String, List[Query]].withDefaultValue(Nil)
            // ARCH-IR: a node read in several places is one node, so it is checked once for each set of enclosing
            // binders it is read under. Walking every path to it would take time that doubles with each level.
            val checked = new java.util.IdentityHashMap[Expr, java.util.HashSet[Set[String]]]()
            def walk(e: Expr, bound: Set[String]): Unit =
              if (checked.computeIfAbsent(e, _ => new java.util.HashSet[Set[String]]()).add(bound)) walkNode(e, bound)
            def walkNode(e: Expr, bound: Set[String]): Unit = e match {
              case q: Query =>
                val own = BinderNames.bindersOf(q)
                own.find(bound.contains).foreach { n =>
                  throw VerifierError(pass, s"define '${d.name}': binder '$n' hides an enclosing binder of that name")
                }
                own.foreach(n => byName(n) = q :: byName(n))
                q.children.foreach { case c: Expr => walk(c, bound ++ own); case _ => () }
              case other => other.children.foreach { case c: Expr => walk(c, bound); case _ => () }
            }
            walk(d.expression, Set.empty)
            byName.find(_._2.distinct.size > 1).foreach { case (n, _) =>
              throw VerifierError(pass, s"define '${d.name}': two different binders are named '$n'")
            }
          case _ => ()
        }
      case _ => ()
    }
  }

  /** Global (CONF-VERIFIER): every `ExpressionDef`/`FunctionDef` declares a context, and
    * functions referenced are not obviously dangling. Phase 0 checks the structural
    * post-condition that defines are named and statements are well-formed. */
  object WellFormedLibrary extends Verifier {
    val pass = "Load"
    def verify(node: IrNode): Unit = node match {
      case lib: Library =>
        val unnamed = lib.statements.collect {
          case e: ExpressionDef if e.name.trim.isEmpty => "ExpressionDef"
          case f: FunctionDef if f.name.trim.isEmpty   => "FunctionDef"
        }
        if (unnamed.nonEmpty)
          throw VerifierError(pass, s"unnamed statements: ${unnamed.mkString(", ")}")
      case _ => () // verifier runs on the library root
    }
  }
}

/** DAG verification (CONF-VERIFIER "DAG: no reference cycles"). Builds the inter-define
  * dependency graph and rejects cycles — CQL forbids circular define/function references
  * (LANG-FUNCTION, ARCH-PIPELINE). Properly a Resolve-pass responsibility; exposed as a
  * verifier so the checkpoint is reusable.
  */
object DefineGraph {

  /** Map each statement name to the define/function names it references. */
  def dependencies(lib: Library): Map[String, Set[String]] = {
    val definedNames: Set[String] = lib.statements.collect {
      case e: ExpressionDef => e.name
      case f: FunctionDef   => f.name
    }.toSet

    lib.statements.collect {
      case e: ExpressionDef =>
        e.name -> refsIn(e.expression, definedNames)
      case f: FunctionDef =>
        f.name -> refsIn(f.body, definedNames)
    }.toMap
  }

  private def refsIn(expr: Expr, defined: Set[String]): Set[String] =
    expr.collect {
      case r: ExpressionRef if r.libraryName.isEmpty && defined.contains(r.name) => r.name
      case r: FunctionRef   if r.libraryName.isEmpty && defined.contains(r.name) => r.name
    }.toSet

  /** The reference graph the cycle check walks (LANG-FUNCTION): a define is a node by its name, and each function
    * overload is its own node, named with its operand types when its name is overloaded. A call is an edge to the
    * overload it resolves to ([[FunctionInliner.resolve]]), so one overload calling another of the same name is not a
    * cycle. A call that resolves to no overload has no edge; inlining fails loudly on it. */
  private def overloadGraph(lib: Library): Map[String, Set[String]] = {
    val functions = lib.statements.collect { case f: FunctionDef => f }.groupBy(_.name)
    val defines = lib.statements.collect { case e: ExpressionDef => e.name }.toSet
    def show(t: TypeSpecifier): String = t match {
      case TypeSpecifier.Named(n)      => n.substring(n.lastIndexOf('}') + 1)
      case TypeSpecifier.ListOf(e)     => s"List<${show(e)}>"
      case TypeSpecifier.IntervalOf(p) => s"Interval<${show(p)}>"
      case TypeSpecifier.ChoiceOf(ms)  => ms.map(show).mkString("Choice<", ", ", ">")
      case TypeSpecifier.TupleOf(es)   => es.map { case (n, s) => s"$n ${show(s)}" }.mkString("Tuple{", ", ", "}")
    }
    def key(f: FunctionDef): String =
      if (functions(f.name).size == 1) f.name
      else f.operands.map(o => o.operandType.map(show).getOrElse("?")).mkString(s"${f.name}(", ", ", ")")
    def refsIn(expr: Expr): Set[String] = expr.collect {
      case r: ExpressionRef if r.libraryName.isEmpty && defines.contains(r.name) => Some(r.name)
      case r: FunctionRef if r.libraryName.isEmpty && functions.contains(r.name) =>
        FunctionInliner.resolve(r.name, r.operands.size, r.signature, functions).toOption.map(key)
    }.flatten.toSet
    lib.statements.collect {
      case e: ExpressionDef => e.name -> refsIn(e.expression)
      case f: FunctionDef   => key(f) -> refsIn(f.body)
    }.toMap
  }

  /** Throw `ReferenceCycle` if the reference graph has a cycle. DFS with a recursion
    * stack; deterministic iteration order (TECH-DETERMINISM: names sorted, never hashmap
    * order). */
  def assertAcyclic(lib: Library): Unit = {
    val deps = overloadGraph(lib)
    val visited  = scala.collection.mutable.Set.empty[String]
    val onStack  = scala.collection.mutable.LinkedHashSet.empty[String]

    def dfs(name: String): Unit = {
      if (onStack.contains(name)) {
        val cycle = onStack.dropWhile(_ != name).toSeq :+ name
        throw ReferenceCycle(cycle)
      }
      if (!visited.contains(name)) {
        onStack += name
        deps.getOrElse(name, Set.empty).toSeq.sorted.foreach(dfs)
        onStack -= name
        visited += name
      }
    }

    deps.keys.toSeq.sorted.foreach(dfs)
  }
}
