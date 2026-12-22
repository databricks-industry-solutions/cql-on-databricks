package com.databricks.cql.passes

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir._

/** Normalize step: eliminate user-defined functions by INLINING (LANG-FUNCTION). CQL forbids
  * recursion ("a function reference must not result in a circular reference", enforced as a
  * cycle check in Resolve), so every `FunctionRef` rewrites to the resolved body with its
  * `OperandRef`s bound to the (already-inlined) argument expressions — never a runtime call
  * mechanism. Nested and argument-position calls inline by structural recursion.
  *
  * OVERLOADS (LANG-FUNCTION; CQL Author's Guide, Libraries, Functions): several functions may share a name,
  * differing by operand count or types (`ToDaily(Integer, Quantity)` and `ToDaily(Code)`; `isOrdered(ServiceRequest)`
  * and `isOrdered(MedicationRequest)`). The table keys by name to all same-named defs. A call selects the one def
  * with its arity; when several share the arity, the one whose declared operand types equal the call's ELM
  * `signature`, which the translator emits for an overloaded call. Several with no signature to choose by, or none
  * matching it, fail loudly rather than pick one. */
object FunctionInliner {

  /** LANG-FUNCTION: the overload a call to `name` with `argCount` arguments resolves to: the one def of that arity, or
    * among several the one whose operand types are the ELM call's `signature` (HL7 CQL 1.5.3 Author's Guide,
    * Libraries, Functions: a call resolves to the overload whose operand types match). `Left` says why none does. */
  def resolve(name: String, argCount: Int, signature: Seq[TypeSpecifier],
              functions: Map[String, Seq[FunctionDef]]): Either[String, FunctionDef] =
    functions.get(name) match {
      case None => Left(s"unresolved function '$name' (external or cross-library not yet supported)")
      case Some(overloads) => overloads.filter(_.operands.size == argCount) match {
        case Seq(one) => Right(one)
        case Seq()    => Left(s"arity mismatch calling '$name': no $argCount-operand overload " +
          s"(have ${overloads.map(_.operands.size).sorted.mkString("/")})")
        case many if signature.isEmpty => Left(s"ambiguous overload calling '$name': ${many.size} defs with " +
          s"$argCount operands, and the ELM call carries no signature to choose by")
        case many => many.filter(_.operands.map(_.operandType) == signature.map(Some(_))) match {
          case Seq(one) => Right(one)
          case matched  => Left(s"overload calling '$name': ${matched.size} of ${many.size} same-arity defs match " +
            s"the call's signature $signature")
        }
      }
    }

  /** One define's inlining: the namer of its binders, and the renamed body of each call so far, by function and
    * arguments. */
  final class Site(val namer: BinderNames.Namer) {
    private[FunctionInliner] val bodies = scala.collection.mutable.HashMap.empty[(FunctionDef, Seq[Expr]), Expr]
  }

  /** Inline every `FunctionRef` in `expr`. `functions` maps a name to its overload set (all
    * same-named `FunctionDef`s); `bindings` maps an enclosing function's operand names to their
    * bound argument expressions. Each inlined body's binders take fresh names from the define's namer
    * (ARCH-RESOLVED-NAMES), so a body that binds the caller's alias name cannot capture an argument that reads it. */
  def inline(expr: Expr, functions: Map[String, Seq[FunctionDef]], site: Site,
             bindings: Map[String, Expr] = Map.empty): Expr = expr match {
    case OperandRef(name) =>
      bindings.getOrElse(name,
        throw UnsupportedNode("OperandRef", s"unbound operand '$name' (not inside an inlined function)"))

    // Cross-library calls (e.g. FHIRHelpers.ToString) are NOT inlined — they are lowered
    // directly (FHIR primitive conversions). Recurse into their args, preserve the call.
    case fr @ FunctionRef(_, Some(_), _, _) =>
      fr.withNewChildren(fr.children.map {
        case e: Expr => inline(e, functions, site, bindings)
        case c       => c
      }).asInstanceOf[Expr]

    case FunctionRef(name, _, args, signature) =>
      val fn = resolve(name, args.size, signature, functions).fold(msg => throw UnsupportedNode("FunctionRef", msg), identity)
      if (fn.external)
        throw UnsupportedNode("FunctionRef", s"external function '$name' has no inlinable body")
      // Arguments are in the CALLER's scope: inline them under the current bindings first,
      // then bind by operand name and inline the body under those fresh bindings.
      val inlinedArgs = args.map(a => inline(a, functions, site, bindings))
      // Calls with equal arguments are one value: their bodies take the same names, so the expansions stay equal
      // (ARCH-RESOLVED-NAMES).
      val body = site.bodies.getOrElseUpdate((fn, inlinedArgs), BinderNames.rename(fn.body, site.namer))
      val newBindings = fn.operands.map(_.name).zip(inlinedArgs).toMap
      inline(body, functions, site, newBindings)

    case other =>
      // Structural recursion: inline every Expr child, preserving node shape.
      val rebuilt = other.withNewChildren(other.children.map {
        case e: Expr => inline(e, functions, site, bindings)
        case c       => c
      }).asInstanceOf[Expr]
      // ARCH-TYPE-DIRECTED-LOWER: a body's translator type holding a choice was derived from its children's types,
      // such as a choice-typed operand. When an argument of one member replaces that operand, the choice no longer
      // describes the node (`value.low` over `Choice<Interval<DateTime>, Interval<Quantity>>`, bound to an
      // Interval<DateTime>, is a DateTime). Such a node keeps no translator type, so the typer types it.
      val childTypeChanged = other.children.zip(rebuilt.children).exists {
        case (a: Expr, b: Expr) => a.elmResultType != b.elmResultType
        case _                  => false
      }
      if (!(rebuilt eq other) && childTypeChanged && rebuilt.elmResultType.exists(holdsChoice)) rebuilt.elmResultType = None
      rebuilt
  }

  private def holdsChoice(t: TypeSpecifier): Boolean = t match {
    case _: TypeSpecifier.ChoiceOf   => true
    case TypeSpecifier.ListOf(e)     => holdsChoice(e)
    case TypeSpecifier.IntervalOf(p) => holdsChoice(p)
    case TypeSpecifier.TupleOf(es)   => es.exists { case (_, e) => holdsChoice(e) }
    case _: TypeSpecifier.Named      => false
  }

  /** Inline functions across a whole library and DROP the now-eliminated `FunctionDef`s
    * (they are not kernel nodes). `ExpressionDef`s keep their order. */
  def normalize(lib: Library): Library = {
    val functions = lib.statements.collect { case f: FunctionDef => f }.groupBy(_.name)
    if (functions.isEmpty) lib
    else {
      val reserved = BinderNames.bindersIn(lib)
      val rewritten = lib.statements.flatMap {
        case e: ExpressionDef =>
          val site = new Site(new BinderNames.Namer(reserved, BinderNames.bindersIn(e.expression)))
          Some(e.copy(expression = inline(e.expression, functions, site)))
        case _: FunctionDef   => None // eliminated by inlining
        case other            => Some(other)
      }
      lib.copy(statements = rewritten)
    }
  }
}
