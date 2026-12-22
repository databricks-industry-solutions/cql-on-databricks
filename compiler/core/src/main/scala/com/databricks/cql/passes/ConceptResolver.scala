package com.databricks.cql.passes

import com.databricks.cql.ir._

/** Normalize step: resolve CQL terminology promotions to a literal [[ConceptValue]] (LANG-TERMINOLOGY).
  *
  * A measure compares a FHIR CodeableConcept to a declared code/concept with `~`, e.g.
  * `condition.clinicalStatus ~ "active"` or `verificationStatus ~ "confirmed"`. The translator emits
  * the right-hand code as `ToConcept(CodeRef("active"))` (the implicit Code->Concept promotion). The
  * code/concept declarations (`CodeDef`/`CodeSystemDef`/`ConceptDef`) are compile-time constants in the
  * library, so this pass resolves each `ToConcept(...)` / standalone `ConceptRef` to the literal
  * `(codeSystemUrl, code)` set it denotes — a self-contained kernel node lowering can test against a
  * CodeableConcept's `.coding` array with NO runtime terminology lookup or env plumbing.
  *
  * A bare `CodeRef` used as a value (a `case` result, a returned code) resolves to its [[CodeValue]]. One under a
  * `Retrieve` code filter or a value-set membership test stays a reference, as their lowering reads it. Runs after
  * function inlining so codes inside inlined fluent-function bodies
  * (a helper library's status filters and prevalence interval) are resolved too. */
object ConceptResolver {

  def normalize(lib: Library): Library = {
    val csUrl: Map[String, String] = lib.codeSystems.map(cs => cs.name -> cs.id).toMap
    // A code resolves to (codeSystemUrl, code); the CodeDef `id` IS the code, `codeSystem` its name.
    val codePair: Map[String, (String, String)] =
      lib.codes.map(cd => cd.name -> (cd.codeSystem.flatMap(csUrl.get).getOrElse(""), cd.id)).toMap
    val conceptPairs: Map[String, Seq[(String, String)]] =
      lib.concepts.map(cn => cn.name -> cn.codeNames.flatMap(codePair.get)).toMap
    // A `code` declaration used as a value is the System.Code it declares (CQL Author's Guide, Terminology, Codes).
    val csVersion: Map[String, String] = lib.codeSystems.flatMap(cs => cs.version.map(cs.name -> _)).toMap
    val codeValue: Map[String, CodeValue] = lib.codes.map(cd => cd.name -> CodeValue(
      cd.codeSystem.flatMap(csUrl.get).getOrElse(""), cd.id, cd.display, cd.codeSystem.flatMap(csVersion.get))).toMap

    // ARCH-IR: a node read in several places is one node (an inlined function's argument read in several places of
    // its body). Each rewrite is a function of the node alone, so each node is rewritten once per rewrite and every
    // place that reads it reads that one rewrite. Rewriting each place apart would copy the node once per path to it.
    val rewritten = new java.util.IdentityHashMap[Expr, Expr]()
    val rewrittenKeepingCodeRefs = new java.util.IdentityHashMap[Expr, Expr]()
    def rw(e: Expr): Expr = {
      val hit = rewritten.get(e)
      if (hit != null) hit else { val out = rwNode(e); rewritten.put(e, out); out }
    }
    def rwKeepingCodeRefs(e: Expr): Expr = {
      val hit = rewrittenKeepingCodeRefs.get(e)
      if (hit != null) hit else { val out = keepingCodeRefsNode(e); rewrittenKeepingCodeRefs.put(e, out); out }
    }

    /** The literal concept a (possibly `ToConcept`-wrapped) code/concept reference denotes, if known. */
    def resolved(e: Expr): Option[ConceptValue] = e match {
      case CodeRef(n, _)    => codePair.get(n).map(p => ConceptValue(Seq(p)))
      case ConceptRef(n, _) => conceptPairs.get(n).map(ConceptValue(_))
      case ToConcept(inner) => resolved(inner)
      case cv: ConceptValue => Some(cv)
      case _                => None
    }

    // A code/concept reference in `~`/`!~` OPERAND position resolves to its literal ConceptValue —
    // including a BARE `CodeRef` (`Encounter.class !~ "virtual"`), which is safe here (unlike a
    // `Retrieve` code filter) because it is an equivalence operand, not a scan-filter reference.
    def rwCodeOperand(x: Expr): Expr = x match {
      case _: CodeRef | _: ConceptRef | _: ToConcept if resolved(x).isDefined => resolved(x).get
      case _                                                                  => rw(x)
    }

    def rwNode(e: Expr): Expr = e match {
      case (_: ToConcept | _: ConceptRef) if resolved(e).isDefined => resolved(e).get
      case Equivalent(l, r)                                        => Equivalent(rwCodeOperand(l), rwCodeOperand(r))
      // A retrieve's code filter and a value-set membership test read the code by reference, as their lowering does.
      case r: Retrieve =>
        r.withNewChildren(r.children.map { case c: Expr => rwKeepingCodeRefs(c); case c => c }).asInstanceOf[Expr]
      case iv @ InValueSet(code, _, _) =>
        iv.withNewChildren(iv.children.map {
          case c: Expr if c eq code => rwKeepingCodeRefs(c)
          case c: Expr              => rw(c)
          case c                    => c
        }).asInstanceOf[Expr]
      case CodeRef(n, None) if codeValue.contains(n) => codeValue(n)
      case other =>
        other.withNewChildren(other.children.map { case c: Expr => rw(c); case c => c }).asInstanceOf[Expr]
    }
    def keepingCodeRefsNode(e: Expr): Expr = e match {
      case c: CodeRef                                              => c
      case (_: ToConcept | _: ConceptRef) if resolved(e).isDefined => resolved(e).get
      case other =>
        other.withNewChildren(other.children.map { case c: Expr => rwKeepingCodeRefs(c); case c => c }).asInstanceOf[Expr]
    }

    lib.copy(statements = lib.statements.map {
      case e: ExpressionDef => e.copy(expression = rw(e.expression))
      case f: FunctionDef   => f.copy(body = rw(f.body))
      case other            => other
    })
  }
}
