package com.databricks.cql.passes

import com.databricks.cql.error.TypeError
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.ir._
import com.databricks.cql.lower.Encoding
import com.databricks.cql.sema.{FhirModel, Ucum}
import com.databricks.cql.sema.generated.ModelValueTypes

/** The Type/Encoding step (ARCH-TYPE-ATTR, ARCH-PIPELINE, `compiler/docs/compiler-internals.md`): the
  * result type and physical encoding of every kernel node.
  *
  * It is a RECOMPUTABLE synthesized attribute, not state stored on the IR. `typeOf` derives
  * a node's [[CqlType]] bottom-up on demand — leaves seed from declared/parsed types and the
  * inherited [[TypeCtx]] (parameter types, define result types, query-alias element types);
  * every other node folds its children. Because nothing is cached on the tree, typing
  * survives Normalize rewrites (inlining, desugaring) for free, exactly as Catalyst's
  * `dataType` does (ARCH-IR). The design requires this run before rewrite/lowering so
  * type-directed transforms (ARCH-CONDITIONAL section 6) and Phase 3 interval/quantity lowering can
  * consume it.
  *
  * The `WellTyped` verifier asserts totality at the pass boundary (every node types without
  * throwing); the loud failure for a genuinely untypeable node is [[TypeError]]. In this
  * foundation typing is conservative — it returns `AnyType` where precise typing needs model
  * info a later phase supplies (FHIR property navigation), rather than guessing — and gets
  * stricter as Phase 3 enriches the temporal/quantity families (ARCH-SEAMS).
  */
object TypeEncoding {

  /** Inherited typing context (ARCH-ENV inherited attributes): declared parameter types,
    * the library's define bodies (for `ExpressionRef` result typing), and the query-alias
    * element-type scope that grows as `typeOf` descends into a query. */
  final case class TypeCtx(
      params: Map[String, CqlType],
      defines: Map[String, Expr],
      aliases: Map[String, CqlType] = Map.empty) {
    def withAlias(name: String, t: CqlType): TypeCtx = copy(aliases = aliases + (name -> t))
  }

  /** Build the typing context from a resolved library: parameter types from their
    * declarations, define bodies by name. */
  def ctxOf(lib: Library): TypeCtx = {
    val params = lib.parameters.map { p =>
      p.name -> p.parameterTypeName.fold(AnyType: CqlType)(CqlType.parse)
    }.toMap
    val defines = lib.statements.collect { case e: ExpressionDef => e.name -> e.expression }.toMap
    TypeCtx(params, defines)
  }

  /** The result type of an expression under a typing context. Total over the kernel:
    * throws [[TypeError]] only for an unmodeled node (which the OnlyKernelNodes check after Load
    * has already rejected). */
  def typeOf(expr: Expr, ctx: TypeCtx): CqlType = infer(expr, ctx, Set.empty, Rules.none, new Memo)

  /** A typing rule a later stage adds for names only it knows: a query alias's element type, a `let`'s type, a
    * boxed list's type (ARCH-TYPE-ATTR). It sees a node and the typer for that node's scope, and answers or passes
    * (`None`). An alias or `let` that a query inside the typed expression binds is typed from that binding, never
    * by a rule, so an inner binding shadows an outer one (CQL Author's Guide, Queries: aliases are scoped to their
    * query). */
  type Rule = (Expr, Expr => CqlType) => Option[CqlType]

  /** A navigation rule: the type of element `path` of a source of type `t` when the model alone cannot tell (a choice
    * element read whole). Consulted only where the built-in navigation gives `Any`. */
  type NavRule = (CqlType, String) => Option[CqlType]

  /** The rules of a [[Typer]], newest first. */
  final case class Rules(node: List[Rule], nav: List[NavRule])
  object Rules { val none: Rules = Rules(Nil, Nil) }

  /** The result type of an expression with [[Rule]]s that apply at EVERY node, children included (ARCH-TYPE-ATTR,
    * LANG-QUERY-LET). A rule written as `{ case AliasRef(a) => … ; case other => base(other) }` would apply only at
    * the root, so `Start + 1 day` with `Start` a `let` typed its operand with no scope: `Any + Quantity` is a
    * Quantity, and the date arithmetic lowered as quantity arithmetic. */
  final class Typer private[TypeEncoding] (ctx: TypeCtx, rules: Rules) extends (Expr => CqlType) {
    private val memo = new Memo
    def apply(e: Expr): CqlType = infer(e, ctx, Set.empty, rules, memo)
    /** This typer with `rule` consulted first. */
    def withRule(rule: Rule): Typer = new Typer(ctx, rules.copy(node = rule :: rules.node))
    /** This typer with navigation rule `nav` consulted first. */
    def withNav(nav: NavRule): Typer = new Typer(ctx, rules.copy(nav = nav :: rules.nav))
    /** ARCH-TYPE-DIRECTED-LOWER: every node this typer has typed so far, with the type it inferred in the node's own
      * scope (query aliases and lets bound), for the check against the translator's types. A node typed in two scopes
      * gives the first. */
    def typedInScope: java.util.IdentityHashMap[Expr, CqlType] = {
      val all = new java.util.IdentityHashMap[Expr, CqlType]()
      memo.byCtx.values.forEach(_.forEach((e, t) => all.putIfAbsent(e, t)))
      all
    }
  }

  /** The [[Typer]] of a library's typing context, with no rules. */
  def typer(ctx: TypeCtx): Typer = new Typer(ctx, Rules.none)

  /** `base` with `rule` consulted first, at every node when `base` is a [[Typer]] (only at the root otherwise). */
  def extend(base: Expr => CqlType)(rule: Rule): Expr => CqlType = base match {
    case t: Typer => t.withRule(rule)
    case f        => e => rule(e, f).getOrElse(f(e))
  }

  /** `base` with navigation rule `nav`; only a [[Typer]] can take one, since it applies inside the built-in rules. */
  def extendNav(base: Expr => CqlType)(nav: NavRule): Expr => CqlType = base match {
    case t: Typer => t.withNav(nav)
    case f        => f
  }

  /** [[extend]] with a rule that needs no recursive typer. */
  def extendWith(base: Expr => CqlType)(pf: PartialFunction[Expr, CqlType]): Expr => CqlType =
    extend(base)((e, _) => pf.lift(e))

  /** The physical encoding implied by a type (DATA-LIST-ENCODING): **`Relation` is the default for
    * lists** (rows + `__subject_id` + `__ordinal`), because filtering/projection/existence/
    * membership/set-ops/aggregates are all native set operations there. Everything else is scalar.
    *
    * The `Array` boxing (`collect_list`) is forced only at specific BOUNDARIES — the output/export
    * boundary, a list that is a tuple/struct field, a nested `List<List<T>>` (inner list pinned to
    * `Array`), and whole-list operators (`Count`/`Indexer`/list `=`/`~`/order-or-position-dependent
    * ops). Those are CONTEXTUAL lowering-site decisions (the box is inserted where the value flows
    * into such a position), not properties of the type alone, so they are realized in the lowering
    * (`FrameLowering`/`QueryLowering.collectList`), not encoded here. A list-valued define therefore
    * materializes as a `Relation` frame (DATA-DEFINE-DF), boxed to `Array` only at those boundaries. */
  def encodingOf(t: CqlType): Encoding = t match {
    case _: ListType => Encoding.Relation
    case _           => Encoding.Scalar
  }

  /** ARCH-TYPE-ATTR: the types one typer has inferred, per scope and node object. A `let` or an inlined argument is
    * one node at every use, so the expression is a graph whose paths multiply with the uses; each node in a scope is
    * typed once. A type inferred inside a define reference's body (`visiting` not empty) is not kept. */
  private final class Memo {
    val byCtx = new java.util.IdentityHashMap[TypeCtx, java.util.IdentityHashMap[Expr, CqlType]]()
  }

  // `visiting` guards `ExpressionRef` chains against runaway recursion; Resolve already
  // rejects true cycles (DefineGraph), so this only bounds the walk defensively.
  private def infer(expr: Expr, ctx: TypeCtx, visiting: Set[String], rules: Rules, memo: Memo): CqlType =
    if (visiting.nonEmpty) inferOnce(expr, ctx, visiting, rules, memo)
    else {
      val m = { val x = memo.byCtx.get(ctx); if (x != null) x else { val n = new java.util.IdentityHashMap[Expr, CqlType](); memo.byCtx.put(ctx, n); n } }
      val hit = m.get(expr)
      if (hit != null) hit else { val t = inferOnce(expr, ctx, visiting, rules, memo); m.put(expr, t); t }
    }

  private def inferOnce(expr: Expr, ctx: TypeCtx, visiting: Set[String], rules: Rules, memo: Memo): CqlType = {
    def go(e: Expr): CqlType = infer(e, ctx, visiting, rules, memo)
    // A binding of a query inside the typed expression shadows every rule; otherwise the newest rule that answers.
    val bound = expr match {
      case AliasRef(n)    => ctx.aliases.get(n)
      case QueryLetRef(n) => ctx.aliases.get(n)
      case _              => None
    }
    bound.orElse(rules.node.iterator.map(r => r(expr, go)).collectFirst { case Some(t) => t })
      .getOrElse(builtin(expr, ctx, visiting, rules, go, memo))
  }

  private def builtin(expr: Expr, ctx: TypeCtx, visiting: Set[String], rules: Rules, go: Expr => CqlType,
                      memo: Memo): CqlType = {
    expr match {
      // -- Leaves --
      case NullExpr()             => AnyType            // null is typeless in CQL; refined by context
      case Literal(vt, _)         => CqlType.parse(vt)
      case QuantityExpr(_, unit)  => QuantityType(unit)
      // Date/DateTime carry the precision implied by their component count (LANG-INTERVAL).
      case DateExpr(parts)        => DateType(Some(DateTimePrecision.ofComponentCount(parts.size)))
      case DateTimeExpr(parts, _) => DateTimeType(Some(DateTimePrecision.ofComponentCount(parts.size)))
      // Time components start at Hour (rank 3): hour-only → Hour, +min → Minute, … +ms → Millisecond.
      case TimeExpr(parts)        =>
        TimeType(Some(DateTimePrecision.ordered(math.min(parts.size + 2, DateTimePrecision.Millisecond.rank))))
      case _: RatioExpr           => RatioType
      // ELM `Instance` — a typed constructor; its System/class type is the declared classType
      // (`{urn:hl7-org:elm-types:r1}Quantity` → QuantityType, etc.), so quantity/ratio ops route on it.
      // A Quantity built with a literal unit (`Quantity { value: n, unit: 'day' }`) carries that unit, as a literal does.
      case InstanceExpr(ct, els)  => CqlType.parse(ct) match {
        case QuantityType(None) =>
          QuantityType(els.collectFirst { case TupleElement("unit", Literal(_, Some(u))) => u })
        case t => t
      }
      case ConvertQuantity(_, u)  => QuantityType(Some(u))  // result is a Quantity in the target UCUM unit
      // A bare identifier reference; normally rewritten to a scope-rooted Property before typing
      // (IdentifierRefResolver). Typeless as a residual leaf — refined by context, like NullExpr.
      case _: IdentifierRef       => AnyType

      case ExpressionRef(name, None) =>
        ctx.defines.get(name) match {
          case Some(_) if visiting.contains(name) => AnyType
          case Some(body)                         => infer(body, ctx, visiting + name, rules, memo)
          case None                               => AnyType // cross-library / external
        }
      case _: ExpressionRef       => AnyType
      case ParameterRef(name, None) => ctx.params.getOrElse(name, AnyType)
      case _: ParameterRef        => AnyType
      case AliasRef(name)         => ctx.aliases.getOrElse(name, AnyType)
      case QueryLetRef(name)      => ctx.aliases.getOrElse(name, AnyType) // let/aggregate-accumulator scope
      case _: OperandRef          => AnyType            // bound only inside an un-inlined function body
      case _: ValueSetRef         => NamedType("ValueSet")
      case _: CodeSystemRef       => NamedType("CodeSystem")
      case _: CodeRef | _: CodeValue => NamedType("Code")
      case _: ConceptRef          => NamedType("Concept")

      // -- Boolean-valued operators --
      case _: And | _: Or | _: Xor | _: Implies | _: Not                  => BooleanType
      case _: Equal | _: NotEqual | _: Equivalent                         => BooleanType
      case _: Less | _: Greater | _: LessOrEqual | _: GreaterOrEqual      => BooleanType
      case _: IsNull | _: Exists | _: In | _: InAtPrecision | _: InValueSet | _: Is => BooleanType
      case _: IsTrue | _: IsFalse                                         => BooleanType
      // Interval (Allen-relation) operators are boolean-valued (LANG-INTERVAL).
      case _: Before | _: After | _: Overlaps                             => BooleanType
      case _: Includes | _: IncludedIn | _: Starts | _: Ends              => BooleanType
      case _: SameAs | _: SameOrBefore | _: SameOrAfter                   => BooleanType
      // String prefix and suffix tests are boolean-valued (LANG-STRING).
      case _: StartsWith | _: EndsWith                                    => BooleanType

      // -- Arithmetic. CQL `/` is always Decimal (CQL Reference section Decimal); the others widen.
      //    Quantity arithmetic keeps the (left) operand's unit (LANG-QUANTITY). --
      case Add(a, b)              => arith(go(a), go(b))
      case Subtract(a, b)         => arith(go(a), go(b))
      case Multiply(a, b)         => (go(a), go(b)) match {
        case (QuantityType(ua), QuantityType(ub)) => QuantityType(Ucum.product(ua, ub))
        case (ta, tb)                             => arith(ta, tb)
      }
      case Modulo(a, b)           => arith(go(a), go(b))
      case TruncatedDivide(a, b)  => arith(go(a), go(b))
      case Power(a, b)            => arith(go(a), go(b))
      case Negate(o)              => go(o)
      // Quantity ÷ scalar keeps the unit; quantity ÷ quantity has the quotient of the units (UCUM: `mg` ÷ `d` is
      // `mg/d`, commensurable units give the dimensionless `'1'`), known only per row when a unit is;
      // scalar ÷ scalar is Decimal (LANG-QUANTITY).
      case Divide(a, b)           => (go(a), go(b)) match {
        case (QuantityType(ua), QuantityType(ub)) => QuantityType(Ucum.quotient(ua, ub))
        case (qa: QuantityType, _)               => qa
        case _                                   => DecimalType
      }
      // Unary numeric functions: Abs/Predecessor/Successor preserve the operand
      // type; Floor/Ceiling/Truncate return Integer; Round returns Decimal.
      case Abs(o)                 => go(o)
      case Predecessor(o)         => go(o)
      case Successor(o)           => go(o)
      case _: Floor | _: Ceiling | _: Truncate => IntegerType
      case _: Precision           => IntegerType // digit-count of a Decimal / Date / DateTime / Time
      // LowBoundary/HighBoundary preserve the value operand's type (the boundary of a Decimal is a
      // Decimal; of a Date a Date; etc.).
      case LowBoundary(v, _)      => go(v)
      case HighBoundary(v, _)     => go(v)
      case _: Round               => DecimalType
      case _: Ln | _: Exp | _: Log => DecimalType
      case MinValue(vt)           => CqlType.parse(vt)
      case MaxValue(vt)           => CqlType.parse(vt)

      // -- Conditionals: result is the join of the branch types --
      // Coalesce(List<T>) (the list overload) yields the element type; variadic Coalesce joins its args.
      case Coalesce(Seq(single)) if go(single).isInstanceOf[ListType] => elementOf(go(single))
      case Coalesce(os)           => os.map(go).reduceOption(CqlType.join).getOrElse(AnyType)
      // A branch that is only null has no value to type, so it does not widen the others: `if v is null then null as
      // Quantity else Quantity { value: v, unit: 'day' }` is a quantity in days whenever it is not null.
      case If(_, t, e)            => branches(Seq(t, e)).map(go).reduce(CqlType.join)
      case Case(_, items, els)    => branches(items.map(_.thenExpr) :+ els).map(go).reduce(CqlType.join)

      // -- Lists & intervals --
      case ListExpr(elems)        => ListType(elems.map(go).reduceOption(CqlType.join).getOrElse(AnyType))
      case First(o)               => elementOf(go(o))
      case Last(o)                => elementOf(go(o))
      case SingletonFrom(o)       => elementOf(go(o))
      case ToList(o)              => ListType(go(o)) // singleton → list (null → empty list)
      case Indexer(list, _)       => elementOf(go(list))
      case Distinct(o)            => go(o)   // dedupe preserves the list type (LANG-EQUIV)
      // collapse keeps the list's type (LANG-INTERVAL); the ELM's point type when the operand's is unknown.
      case Collapse(o, _, pt)     => go(o) match {
        case l @ ListType(IntervalType(p)) if p != AnyType => l
        case other => pt.map(n => ListType(IntervalType(CqlType.parse(n)))).getOrElse(other)
      }
      // expand (LANG-INTERVAL): a list of intervals gives a list of intervals, one interval a list of its points; the
      // ELM's point type when the operand's is unknown.
      case Expand(o, _, pt)       => go(o) match {
        case l @ ListType(IntervalType(p)) if p != AnyType => l
        case IntervalType(p) if p != AnyType               => ListType(p)
        case other => pt.map(n => ListType(IntervalType(CqlType.parse(n)))).getOrElse(other)
      }
      // List<List<T>> -> List<T> (LANG-LIST); the ELM's element type when the operand's is unknown.
      case Flatten(o, et)         => elementOf(go(o)) match {
        case l @ ListType(t) if t != AnyType => l
        case other => et.map(n => ListType(CqlType.parse(n))).getOrElse(other)
      }
      case Count(_)               => IntegerType
      case AggregateFunction(op, src) => aggregateType(op, elementOf(go(src)))
      case _: Split              => ListType(StringType) // split a string -> List<String>
      // Upper, Lower, Concatenate and Substring return a String, and Length and PositionOf an Integer (LANG-STRING).
      case _: Upper | _: Lower | _: Concatenate | _: Substring => StringType
      case _: Length | _: PositionOf => IntegerType
      // List set operators yield a list whose element type unifies the two operands' elements.
      case Union(a, b)            => ListType(CqlType.join(elementOf(go(a)), elementOf(go(b))))
      // Interval intersect is an interval of the joined point type (LANG-INTERVAL); list intersect a list.
      case Intersect(a, b) if go(a).isInstanceOf[IntervalType] || go(b).isInstanceOf[IntervalType] =>
        IntervalType(CqlType.join(intervalPointOf(go(a)), intervalPointOf(go(b))))
      case Intersect(a, b)        => ListType(CqlType.join(elementOf(go(a)), elementOf(go(b))))
      case Except(a, b)           => ListType(CqlType.join(elementOf(go(a)), elementOf(go(b))))
      case IntervalExpr(low, high, _, _) =>
        IntervalType((low.toSeq ++ high.toSeq).map(go).reduceOption(CqlType.join).getOrElse(AnyType))
      case IntervalPromotion(_, iv) => go(iv)
      // Interval accessors: start/end yield the point type; width yields the point's
      // difference type (Integer for an integer interval — CQL Reference) (LANG-INTERVAL).
      case Start(o)               => intervalPointOf(go(o))
      case End(o)                 => intervalPointOf(go(o))
      case Width(o)               => intervalPointOf(go(o))
      // Temporal conversions (LANG-INTERVAL): DateFrom → Date, ToDateTime → DateTime; Message
      // returns its source unchanged; CalculateAgeAt is an Integer count of calendar units.
      case _: DateFrom            => DateType(Some(DateTimePrecision.Day))
      case _: ToDateTimeExpr      => DateTimeType()
      case Message(o)             => go(o)
      case _: CalculateAgeAt      => IntegerType
      case _: DurationBetween     => IntegerType // whole periods of the unit (LANG-INTERVAL)
      case _: DifferenceBetween   => IntegerType // unit boundaries crossed (LANG-INTERVAL)
      case _: DateTimeComponentFrom => IntegerType // one component (LANG-DATETIME-COMPONENT)
      case _: UncertainEnd        => IntegerType // an end of an uncertainty interval (LANG-INTERVAL-UNCERTAINTY)
      // Code->Concept promotion and its resolved literal (LANG-TERMINOLOGY).
      case _: ToConcept | _: ConceptValue => NamedType("Concept")

      // -- Type conversions carry their declared target type. An As to a ChoiceTypeSpecifier
      //    CONSTRUCTS a choice (LANG-CHOICE); a named As projects to that type. --
      case Convert(_, toType)            => CqlType.parse(toType)
      // As-to-choice: a list operand cast to a choice of element types is a List<Choice> (`union` of mixed lists). A
      // choice whose members are lists (`if c then [Encounter] else [Condition]`) is that choice itself.
      case As(o, _, _, cts) if cts.nonEmpty =>
        val members = cts.map(asTarget)
        val choice = ChoiceType(members)
        go(o) match {
          case _: ListType if !members.forall(_.isInstanceOf[ListType]) => ListType(choice)
          case _                                                        => choice
        }
      case As(_, asType, _, _)           => asTarget(asType)

      // -- Tuple (LANG-QUERY-MULTISOURCE): a record of named slots, each typed from its value. --
      case TupleExpr(elems)       => TupleType(elems.map(e => e.name -> go(e.value)))

      // -- Property navigation. Over a tuple it projects the named slot's type; over a FHIR model
      //    type precise typing needs model info, so it stays AnyType (Phase 2/3 refinement). The
      //    navigated source is either an explicit `source` expr or a `scope` alias in scope. --
      case Property(src, scope, path) =>
        val srcT = src.orElse(scope.map(AliasRef(_))).map(go).getOrElse(AnyType)
        val modeled = srcT match {
          case TupleType(es)                              => es.toMap.getOrElse(path, AnyType)
          // An interval's `low`/`high` are its point type (CQL spec, Interval Operators: the bounds),
          // so `(x as Interval<Quantity>).low` is a Quantity and date arithmetic on it lowers as such.
          case IntervalType(p) if path == "low" || path == "high" => p
          // A System.Quantity's `value` is a Decimal and its `unit` a String (CQL Reference, Types, Quantity).
          case _: QuantityType if path == "value"         => DecimalType
          case _: QuantityType if path == "unit"          => StringType
          // The FHIRHelpers `.value` primitive unwrap preserves a temporal source's type (so
          // `Patient.birthDate.value` stays a Date through the unwrap).
          case t if path == "value" && isTemporal(t)      => t
          // Precise FHIR navigation (TYPE-FHIR-MODEL): a modeled resource/datatype element types
          // from the static model. A `value[x]` choice base or an unmodeled element falls through to
          // `AnyType` — the conservative don't-guess policy (the `As`/`Is` value[x] path handles it).
          // A navigation already dispatched to a value[x] slot (`doseAndRate.doseQuantity`) types as the slot.
          case NamedType(n)                               => FhirModel.navType(n, path).orElse(FhirModel.slotType(n, path)).getOrElse(AnyType)
          // Navigation off a het-Choice union source (`([ServiceRequest] union [MedicationRequest]) X`
          // then `X.reasonCode`): dispatch the path into each modeled member and JOIN the per-arm
          // results. When every arm's element is 0..* (e.g. `reasonCode: List<CodeableConcept>`) the
          // join stays a `ListType`, so downstream list-cardinality reads (value-set membership's
          // list-explode, `isListElement`) see the list level the arms all share (TYPE-FHIR-MODEL).
          case ChoiceType(ms)                             =>
            ms.collect { case NamedType(n) => FhirModel.navType(n, path) }.flatten
              .reduceOption(CqlType.join).getOrElse(AnyType)
          // Unmodeled SOURCE (`AnyType`, e.g. a context `ExpressionRef` with no resolvable body):
          // the model-derived, conflict-free temporal-leaf fallback (supersedes the old hand
          // `DateElements`/`DateTimeElements` lists), else `AnyType`.
          case _                                          => FhirModel.temporalLeaf.getOrElse(path, AnyType)
        }
        if (modeled != AnyType) modeled
        else rules.nav.iterator.map(_(srcT, path)).collectFirst { case Some(t) => t }.getOrElse(AnyType)

      // -- Data access: a retrieve yields a list of the named resource type --
      case Retrieve(dataType, _, _, _, _, _, _, _) => ListType(NamedType(dataType))

      // -- Query: bind each source alias to its element type, then type the result shape. An
      //    `aggregate` yields the accumulator type (scalar); otherwise a list of the return shape. --
      case q: Query =>
        // A source alias binds a list source's ELEMENT, and a single-value source's value itself (CQL Author's Guide,
        // Queries: a query over a single value iterates that one value), as `LetQueryInliner.aliasType` does.
        def aliasType(t: CqlType): CqlType = t match { case ListType(e) => e; case other => other }
        // Each source is typed in the scope of the earlier ones.
        val (boundSrc, srcTypesRev) = q.sources.foldLeft((ctx, List.empty[CqlType])) { case ((c, ts), s) =>
          val t = infer(s.expr, c, visiting, rules, memo); (c.withAlias(s.alias, aliasType(t)), t :: ts)
        }
        val srcTypes = srcTypesRev.reverse
        // A query whose sources are all single values returns a single value, not a list (CQL Author's Guide, Queries;
        // CQL Developer's Guide, Non-Retrieve Queries: a query is a list when any source is), matching the Array
        // lowering of a single-value source (`SqlQueryLowering.sourceIsOneValue`) and LANG-QUERY-MULTISOURCE.
        val singleValue = srcTypes.nonEmpty && srcTypes.forall(t => !t.isInstanceOf[ListType] && t != AnyType)
        // `let` bindings are query-iteration-scoped VALUES (not list elements): each sees the source
        // aliases + earlier lets, so type them in order into the scope (LANG-QUERY-LET).
        val bound = q.lets.foldLeft(boundSrc) { (c, l) =>
          c.withAlias(l.identifier, infer(l.expr, c, visiting, rules, memo))
        }
        q.aggregate match {
          case Some(a) =>
            val startT = infer(a.starting, ctx, visiting, rules, memo)
            CqlType.join(startT, infer(a.body, bound.withAlias(a.identifier, startT), visiting, rules, memo))
          case None =>
            val elemT = q.returnExpr match {
              case Some(r)                     => infer(r, bound, visiting, rules, memo)
              case None if q.sources.size == 1 => aliasType(srcTypes.head)
              case None                        => AnyType // multi-source implicit tuple
            }
            if (singleValue) elemT else ListType(elemT)
        }

      // -- FHIRHelpers temporal converters carry a CQL temporal type so the interval/precision
      //    machinery engages over FHIR retrieve dates (LANG-INTERVAL); the nominal precision is
      //    DateTime=finest, Date=day (per-row precision from partial FHIR dates is deferred). --
      case FunctionRef("ToDateTime", Some("FHIRHelpers"), _, _) => DateTimeType()
      case FunctionRef("ToDate", Some("FHIRHelpers"), _, _)     => DateType(Some(DateTimePrecision.Day))
      // A FHIR Period converts to an Interval<DateTime> (its start/end are dateTimes), so the
      // Allen-relation algebra engages over a Period-typed `where` (LANG-INTERVAL).
      case FunctionRef("ToInterval", Some("FHIRHelpers"), _, _) => IntervalType(DateTimeType())
      // A FHIR Quantity/Age/SimpleQuantity converts to a System Quantity (a Range's low/high bounds,
      // for the value[x] `Interval<Quantity>` branch of `toInterval`); typed so the enclosing interval
      // is `Interval<Quantity>` (LANG-QUANTITY).
      case FunctionRef("ToQuantity", Some("FHIRHelpers"), _, _) => QuantityType(None)
      // A FHIR Coding converts to a System.Code (LANG-TERMINOLOGY), so a membership test knows to read it as a
      // Concept of its one coding.
      case FunctionRef("ToCode", Some("FHIRHelpers"), _, _)     => NamedType("Code")
      // A FHIR CodeableConcept converts to a System.Concept, so its `codes` read as System.Code values.
      case FunctionRef("ToConcept", Some("FHIRHelpers"), _, _)  => NamedType("Concept")
      // -- Other user functions are inlined in Normalize; cross-library (FHIRHelpers) calls reaching
      //    here are conservatively `AnyType` until structural converters are typed. --
      case _: FunctionRef         => AnyType

      case u: UnknownExpr =>
        throw TypeError(
          s"cannot type unmodeled node '${u.elmType}' " +
            "(the OnlyKernelNodes check after Load rejects it)")
    }
  }

  /** The branches of a conditional that can hold a value: all but the null ones, or all when every one is null. */
  private def branches(es: Seq[Expr]): Seq[Expr] = {
    def onlyNull(e: Expr): Boolean = e match {
      case NullExpr()         => true
      case As(o, _, _, _)     => onlyNull(o)
      case _                  => false
    }
    es.filterNot(onlyNull) match { case Seq() => es; case live => live }
  }

  private def elementOf(t: CqlType): CqlType = t match {
    case ListType(e) => e
    case _           => AnyType
  }

  /** LANG-AGGREGATE-FUNCTIONS: the result type of an aggregate over elements of type `elem` (CQL Reference,
    * Aggregate Functions). `Sum`/`Min`/`Max`/`Mode`/`Product` return the element type; the statistics return
    * Decimal, or a Quantity over a quantity list, whose unit `Variance`/`PopulationVariance` square. */
  private def aggregateType(op: AggregateOp, elem: CqlType): CqlType = {
    import AggregateOp._
    op match {
      case AllTrue | AnyTrue                       => BooleanType
      case Sum | Min | Max | Mode | Product        => elem
      case Variance | PopulationVariance           => elem match {
        case QuantityType(u) => QuantityType(u.map(Ucum.squared))
        case _               => DecimalType
      }
      case Avg | Median | StdDev | PopulationStdDev | GeometricMean => elem match {
        case q: QuantityType => q
        case _               => DecimalType
      }
    }
  }

  private def intervalPointOf(t: CqlType): CqlType = t match {
    case IntervalType(p) => p
    case _               => AnyType
  }

  /** The result type of a numeric/quantity binary op: a quantity operand makes the result a
    * quantity carrying the (left-preferred) unit (LANG-QUANTITY); otherwise numerics widen via
    * [[CqlType.join]]. */
  private def arith(a: CqlType, b: CqlType): CqlType = (a, b) match {
    // A temporal operand dominates: `Date/DateTime ± <duration>` is that temporal type, not a quantity
    // (LANG-INTERVAL) — so a chained `birthDate + age + 1 year` stays temporal through each step.
    case (ta, _) if isTemporal(ta) => ta
    case (_, tb) if isTemporal(tb) => tb
    case (qa: QuantityType, _) => qa
    case (_, qb: QuantityType) => qb
    case (ta, tb)              => CqlType.join(ta, tb)
  }

  /** The type an `As` casts to. A FHIR primitive (`{http://hl7.org/fhir}dateTime`, also as a list's element) is its
    * value's type, as navigation to that element gives (TYPE-FHIR-MODEL). A model type based on System.DateTime or
    * System.Concept, also in a tuple or a choice (a union arm's cast to a choice of tuples), is that System type, as
    * the translator's type of it reads (BUILD-MODEL-VALUE-TYPES). */
  private def asTarget(name: String): CqlType = {
    def fhir(local: String): Boolean = {
      val n = "{http://hl7.org/fhir}" + local
      name == n || name.contains(n + ">")
    }
    def unwrap(t: CqlType): CqlType = t match {
      case NamedType(n) if ModelValueTypes.dateTimes("{http://hl7.org/fhir}" + n) && !FhirModel.isModeled(n) => DateTimeType()
      case NamedType(n) if ModelValueTypes.concepts("{http://hl7.org/fhir}" + n) && !FhirModel.isModeled(n) => NamedType("Concept")
      case NamedType(n) if ModelValueTypes.strings("{http://hl7.org/fhir}" + n) && !FhirModel.isModeled(n) => StringType
      case NamedType(n) if fhir(n) => FhirModel.primitiveType(n).getOrElse(t)
      case ListType(e)             => ListType(unwrap(e))
      case IntervalType(p)         => IntervalType(unwrap(p))
      case TupleType(es)           => TupleType(es.map { case (k, et) => k -> unwrap(et) })
      case ChoiceType(ms)          => ChoiceType(ms.map(unwrap))
      case other                   => other
    }
    unwrap(CqlType.parse(name))
  }

  private def isTemporal(t: CqlType): Boolean = t match {
    case _: DateType | _: DateTimeType | _: TimeType => true
    case _                                           => false
  }
}
