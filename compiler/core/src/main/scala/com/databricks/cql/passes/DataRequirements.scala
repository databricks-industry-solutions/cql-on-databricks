package com.databricks.cql.passes

import com.databricks.cql.ir._
import com.databricks.cql.sema.FhirModel

import scala.collection.mutable

/** `EMIT-DESCRIBE-DATA-REQUIREMENTS`: the data a library reads, per FHIR resource type, at full depth.
  *
  * For each type: every path read, in FHIR's physical names (`code.coding.system`, `valueQuantity.value`), with
  *  - the defines that read it;
  *  - `positional`: a define reads the list on the path by position, with `First`, `Last` or an indexer, on a list
  *    not sorted first;
  *  - `precision`, on a date or time path: the finest precision every comparison on it names, or `full` when any
  *    comparison names none;
  *  - `whole`: the element is read as a whole value, not only through its children;
  *  - `tests`: the value sets and codes a terminology test compares it with;
  *  - `other`: it is read other than through a terminology test.
  * A path read only through its children is not listed: its children are. And, per type, `whole` when a whole
  * resource reaches a function the analysis does not trace into, so every path is needed; and each retrieve's
  * define, code path, code filter and date property ([[RetrieveCatalog]]). A whole resource that flows anywhere else
  * (into a query's result, a define's value, `exists`, a union or an equality) needs only its `id`, since resources
  * compare by id (`LANG-EQUIV-RESOURCE`) and every later read of it is a navigation the analysis follows.
  *
  * How a read is used decides what it needs:
  *  - a terminology test (`in` a value set, `~` a code) of a CodeableConcept or a Coding reads its codings'
  *    `system` and `code` only, and records what it compares them with (HL7 CQL 1.5.3 Reference, Terminology
  *    Operators, In (Valueset), and Comparison Operators, Equivalent: codes are equivalent when their code and system
  *    are);
  *  - a query over a list of elements reads the list as a value, since its elements and their count flow out,
  *    unless it only tests that some element exists;
  *  - a cast of a choice (`value as Quantity`) reads the slots of that type; a choice read with no cast, or cast to a
  *    type no slot has, reads every slot;
  *  - a retrieve's code filter is a terminology test of its code property, and its date filter reads its date
  *    property;
  *  - any other use reads the value whole.
  *
  * CONSERVATIVE: where the analysis can't tell, it reports the strictest need. A precision is named only by a timing
  * operator with one (`same day as`, `during day of`), `date from`, an age, or a difference at a precision (HL7 CQL
  * 1.5.3 Reference, Date and Time Operators: with a precision, the comparison is performed at that precision); any
  * other read is at full precision. A top-level field the projection demands ([[RetrieveDemand]]) that no traced
  * path covers is reported read whole, by no named define.
  *
  * Pure and Spark-free; runs over the same linked, optimized library lowering lowers. */
object DataRequirements {

  /** One path read on a type. `precision` is set only for a date or time path: `full` or the finest named
    * precision. `defines` is empty for a field no traced path covers. */
  final case class PathRead(path: String, defines: Seq[String], positional: Boolean, precision: Option[String],
                            whole: Boolean, tests: Seq[RetrieveCatalog.CodeFilter] = Nil, other: Boolean = true)

  /** One retrieve of the type. */
  final case class RetrieveNeed(define: String, codePath: Option[String],
                                codeFilter: Option[RetrieveCatalog.CodeFilter], dateProperty: Option[String])

  final case class TypeNeeds(whole: Boolean, paths: Seq[PathRead], retrieves: Seq[RetrieveNeed])

  /** HL7 CQL 1.5.3 Reference, Date and Time Operators: the precisions, coarsest first. */
  val Precisions: Seq[String] = Seq("Year", "Month", "Week", "Day", "Hour", "Minute", "Second", "Millisecond")

  private val Temporal = Set("date", "dateTime", "instant", "time", "Period")
  private val CodeTypes = Set("CodeableConcept", "Coding")
  /** The FHIRHelpers conversions whose result depends on every part of their argument. */
  private val WholeConversions = Set("ToQuantity", "ToRatio", "ToInterval")

  /** The FHIR types a value of a CQL System type comes from (FHIRHelpers 4.0.1, ToValue and the To* conversions). */
  private val SystemToFhir: Map[String, Set[String]] = Map(
    "DateTime" -> Set("dateTime", "instant"),
    "Date" -> Set("date"),
    "Time" -> Set("time"),
    "String" -> Set("string", "code", "uri", "url", "canonical", "markdown", "id", "oid", "uuid", "base64Binary"),
    "Boolean" -> Set("boolean"),
    "Integer" -> Set("integer", "positiveInt", "unsignedInt"),
    "Decimal" -> Set("decimal"),
    "Quantity" -> Set("Quantity", "Age", "Duration", "Distance", "Count", "SimpleQuantity", "MoneyQuantity"),
    "Ratio" -> Set("Ratio"),
    "Code" -> Set("Coding"),
    "Concept" -> Set("CodeableConcept"),
    "Interval<DateTime>" -> Set("Period"),
    "Interval<Quantity>" -> Set("Range"))

  /** The FHIR types a cast to `t` selects, or `None` when the cast names no type a slot can have. */
  private def fhirTypesOf(t: String): Option[Set[String]] = {
    val local = t.replaceAll("\\{[^}]*\\}", "")
    if (t.startsWith("{http://hl7.org/fhir}")) Some(Set(local)) else SystemToFhir.get(local)
  }

  /** An element of a resource: its FHIR type, the resource type it is in, and its path from that resource. A
    * `choice` names the typed slots of a `value[x]` element navigated with no slot chosen yet; its `fhirType` is
    * the type that holds the choice. */
  private final case class At(fhirType: String, root: String, path: String, choice: Seq[String] = Nil) {
    def child(seg: String): Option[At] = {
      val here = if (path.isEmpty) seg else s"$path.$seg"
      // A FHIR primitive's `.value` is the primitive itself: the data holds the value at the element's path.
      if (seg == "value" && FhirModel.primitiveBase(fhirType).isDefined) Some(this)
      else FhirModel.elementType(fhirType, seg) match {
        case Some(t) => Some(At(FhirModel.localName(t), root, here))
        case None =>
          val slots = FhirModel.choiceSlots(fhirType, seg)
          if (slots.nonEmpty) Some(At(fhirType, root, here, slots)) else None
      }
    }

    /** Each typed slot of this choice, as an element. */
    def slots: Seq[At] = choice.flatMap(parent.child)

    /** The slots a cast to `t` selects; every slot when it selects none. */
    def slotsFor(t: String): Seq[At] = {
      val wanted = fhirTypesOf(t).getOrElse(Set.empty)
      val matching = slots.filter(s => wanted.contains(s.fhirType))
      if (matching.nonEmpty) matching else slots
    }

    private def parent: At = At(fhirType, root, if (path.contains('.')) path.substring(0, path.lastIndexOf('.')) else "")
  }

  private sealed trait Use
  private case object Whole extends Use
  private case object Terminology extends Use
  private case object Navigation extends Use
  private case object Existence extends Use

  private final case class Ctx(define: String, use: Use, precision: Option[String],
                               test: Option[RetrieveCatalog.CodeFilter] = None)

  private final class Rec {
    val defines = mutable.LinkedHashSet.empty[String]
    var positional = false
    var whole = false
    var other = false
    val precisions = mutable.Set.empty[Option[String]]
    val tests = mutable.LinkedHashSet.empty[RetrieveCatalog.CodeFilter]
  }

  private type Env = Map[String, Seq[At]]

  /** Whether the top-level fields `heads` cover demanded field `f`: `f` itself, or another slot of the choice `f` is a
    * slot of. The demand reads every slot of a choice read at all, and a traced cast reads only its own. */
  def covers(heads: Set[String], f: String): Boolean =
    heads.contains(f) || FhirModel.choiceOfSlot(f).exists(base => heads.exists(h => FhirModel.choiceOfSlot(h).contains(base)))

  def analyze(lib: Library, typeOf: Expr => CqlType): Map[String, TypeNeeds] = {
    val defines = lib.statements.collect { case e: ExpressionDef => e.name -> e.expression }.toMap
    val recs = mutable.Map.empty[String, mutable.Map[String, Rec]]
    val wholeTypes = mutable.Set.empty[String]
    val defineAt = mutable.Map.empty[String, Seq[At]]

    def rec(at: At): Rec = recs.getOrElseUpdate(at.root, mutable.LinkedHashMap.empty).getOrElseUpdate(at.path, new Rec)

    def read(at: At, ctx: Ctx): Unit = ctx.use match {
      case Navigation => ()
      case _ if at.path.isEmpty => ()
      case _ if at.choice.nonEmpty => at.slots.foreach(read(_, ctx))
      case Terminology if CodeTypes.contains(at.fhirType) =>
        val codings = if (at.fhirType == "CodeableConcept") at.child("coding") else Some(at)
        codings.foreach(c => Seq("system", "code").flatMap(c.child).foreach { leaf =>
          val r = rec(leaf)
          r.defines += ctx.define
          r.precisions += None
          r.tests += ctx.test.getOrElse(RetrieveCatalog.Other("unresolved"))
        })
      case _ =>
        val r = rec(at)
        r.defines += ctx.define
        r.precisions += ctx.precision
        r.other = true
        if (FhirModel.primitiveBase(at.fhirType).isEmpty) r.whole = true
    }

    val codeFilterOf = RetrieveCatalog.codeFilterOf(lib)
    // What a terminology test compares with: a value set or codes, through the conversions that keep them.
    def codeTest(e: Expr): RetrieveCatalog.CodeFilter = e match {
      case ToConcept(o)                                  => codeTest(o)
      case FunctionRef(_, Some("FHIRHelpers"), Seq(a), _) => codeTest(a)
      case other                                         => codeFilterOf(other)
    }
    def isCode(f: RetrieveCatalog.CodeFilter): Boolean = !f.isInstanceOf[RetrieveCatalog.Other]

    def ofType(name: String): Seq[At] = {
      val t = FhirModel.localName(name)
      if (FhirModel.isModeled(t)) Seq(At(t, t, "")) else Nil
    }

    def fromType(e: Expr): Seq[At] = typeOf(e) match {
      case CqlType.NamedType(n)                   => ofType(n)
      case CqlType.ListType(CqlType.NamedType(n)) => ofType(n)
      case _                                      => Nil
    }

    def ofDefine(name: String): Seq[At] = defineAt.get(name) match {
      case Some(at) => at
      case None =>
        defineAt(name) = Nil // a define that reads itself through a cycle resolves to nothing
        val at = shape(defines(name), Map.empty)
        defineAt(name) = at
        at
    }

    def bind(q: Query, env: Env): Env = {
      val sources = env ++ q.sources.map(s => s.alias -> shape(s.expr, env)) ++
        q.relationships.map(r => r.alias -> shape(r.expr, env))
      q.lets.foldLeft(sources)((acc, l) => acc + (l.identifier -> shape(l.expr, acc)))
    }

    def navigate(ats: Seq[At], path: String): Seq[At] =
      path.split('.').foldLeft(ats)((xs, s) => xs.flatMap(_.child(s)))

    // Every element one value of `e` may be, when it is traceable to a resource: a list's element, since CQL
    // navigation flattens lists. As in SchemaPaths, which checks the same navigations against the bound shape.
    def shape(e: Expr, env: Env): Seq[At] = e match {
      case r: Retrieve    => ofType(r.dataType)
      case AliasRef(a)    => env.getOrElse(a, Nil)
      case QueryLetRef(n) => env.getOrElse(n, Nil)
      case p: Property    => navigate(root(p, env), p.path)
      case As(o, t, _, _) => shape(o, env).flatMap(a => if (a.choice.nonEmpty) a.slotsFor(t) else Seq(a))
      case q: Query =>
        q.returnExpr match {
          case Some(r) => shape(r, bind(q, env))
          case None if q.sources.size == 1 && q.aggregate.isEmpty => shape(q.sources.head.expr, env)
          case None => Nil
        }
      case FunctionRef(_, Some("FHIRHelpers"), Seq(arg), _) => shape(arg, env)
      case SingletonFrom(o) => shape(o, env)
      case First(o)         => shape(o, env)
      case Last(o)          => shape(o, env)
      case Indexer(l, _)    => shape(l, env)
      case Distinct(o)      => shape(o, env)
      case Union(l, r)      => (shape(l, env) ++ shape(r, env)).distinct
      case ExpressionRef(n, None) if defines.contains(n) => ofDefine(n)
      case other => fromType(other)
    }

    def root(p: Property, env: Env): Seq[At] = p.source match {
      case Some(s) => shape(s, env)
      case None    => p.scope.map(env.getOrElse(_, Nil)).getOrElse(Nil)
    }

    // The list a positional read reads: a navigation, or a query over one with no sort.
    def positionalList(e: Expr, env: Env): Seq[At] = e match {
      case p: Property => shape(p, env)
      case q: Query if q.sort.isEmpty && q.sources.size == 1 && q.aggregate.isEmpty && q.returnExpr.isEmpty =>
        positionalList(q.sources.head.expr, env)
      case FunctionRef(_, Some("FHIRHelpers"), Seq(arg), _) => positionalList(arg, env)
      case _ => Nil
    }

    def positional(e: Expr, env: Env): Unit =
      positionalList(e, env).filter(_.path.nonEmpty).foreach(a => rec(a).positional = true)

    // ARCH-IR: a node read in several places is one node, so it is walked once for each scope and context it is
    // read in.
    val walked = new java.util.IdentityHashMap[IrNode, mutable.HashSet[(Env, Ctx)]]()
    def walk(node: IrNode, env: Env, ctx: Ctx): Unit = {
      var seen = walked.get(node)
      if (seen == null) { seen = mutable.HashSet.empty; walked.put(node, seen) }
      if (seen.add((env, ctx))) walkNode(node, env, ctx)
    }

    def whole(ctx: Ctx): Ctx = ctx.copy(use = Whole, precision = None, test = None)
    def nav(ctx: Ctx): Ctx = ctx.copy(use = Navigation)
    def listCtx(ctx: Ctx): Ctx = if (ctx.use == Navigation || ctx.use == Existence) whole(ctx) else ctx

    // A cast or a type test of a choice reads the slots it selects, and navigates to the choice.
    def cast(o: Expr, t: String, env: Env, ctx: Ctx): Unit = {
      val choices = shape(o, env).filter(_.choice.nonEmpty)
      if (choices.isEmpty) walk(o, env, ctx)
      else {
        choices.flatMap(_.slotsFor(t)).foreach(read(_, ctx))
        walk(o, env, nav(ctx))
      }
    }

    def walkNode(node: IrNode, env: Env, ctx: Ctx): Unit = node match {
      case q: Query =>
        val inner = bind(q, env)
        // A query over a list of elements reads the list as a value, unless it only tests for an element.
        if (ctx.use != Existence && ctx.use != Navigation)
          q.sources.foreach(s => shape(s.expr, env).filter(_.path.nonEmpty).foreach(read(_, whole(ctx))))
        q.sources.foreach(s => walk(s.expr, env, nav(ctx)))
        q.relationships.foreach { r => walk(r.expr, env, nav(ctx)); walk(r.suchThat, inner, whole(ctx)) }
        q.lets.foreach(l => walk(l.expr, inner, whole(ctx)))
        q.where.foreach(walk(_, inner, whole(ctx)))
        q.returnExpr.foreach(walk(_, inner, ctx))
        q.sort.foreach(_.expr.foreach(walk(_, inner, whole(ctx))))
        q.aggregate.foreach { a => walk(a.starting, inner, whole(ctx)); walk(a.body, inner, whole(ctx)) }
      case p: Property =>
        shape(p, env).foreach(read(_, ctx))
        p.source.foreach(walk(_, env, nav(ctx)))
      case AliasRef(a)    => env.getOrElse(a, Nil).foreach(read(_, ctx))
      case QueryLetRef(n) => env.getOrElse(n, Nil).foreach(read(_, ctx))
      case As(o, t, _, _) => cast(o, t, env, ctx)
      case Is(o, t)       => cast(o, t, env, whole(ctx))
      case Exists(o) => walk(o, env, ctx.copy(use = Existence, precision = None))
      case r: Retrieve =>
        ofType(r.dataType).foreach { at =>
          val test = r.codes.map(codeTest)
          r.codeProperty.foreach(cp => navigate(Seq(at), cp).foreach(read(_, ctx.copy(use = Terminology, test = test))))
          (r.dateProperty.toSeq ++ r.periodScanFilter.map(_._1)).foreach(dp => navigate(Seq(at), dp).foreach(read(_, whole(ctx))))
          r.profileConstraint.foreach(_ => navigate(Seq(at), "meta.profile").foreach(read(_, whole(ctx))))
        }
        r.children.foreach(walk(_, env, whole(ctx)))
      case InValueSet(code, vs, _) =>
        walk(code, env, ctx.copy(use = Terminology, precision = None, test = Some(codeTest(vs))))
        walk(vs, env, whole(ctx))
      case Equivalent(l, r) if isCode(codeTest(r)) =>
        walk(l, env, ctx.copy(use = Terminology, precision = None, test = Some(codeTest(r))))
      case Equivalent(l, r) if isCode(codeTest(l)) =>
        walk(r, env, ctx.copy(use = Terminology, precision = None, test = Some(codeTest(l))))
      // FHIRHelpers 4.0.1, ToQuantity: the comparator, system, code and unit of a FHIR Quantity all decide the
      // System.Quantity it gives, so a conversion of a quantity, a ratio or an interval reads its argument whole,
      // even when only one part of the result is used.
      case FunctionRef(n, Some("FHIRHelpers"), args, _) if WholeConversions(n) =>
        args.foreach(walk(_, env, ctx.copy(use = Whole)))
      case FunctionRef(_, Some("FHIRHelpers"), args, _) => args.foreach(walk(_, env, ctx))
      case FunctionRef(_, _, args, _) =>
        // A function the analysis does not trace into: a whole resource passed to it may be read in any way.
        args.foreach(a => shape(a, env).filter(_.path.isEmpty).foreach(at => wholeTypes += at.root))
        args.foreach(walk(_, env, whole(ctx)))
      // Which element is first depends on the whole list, so the list is read as a value even when the element
      // is only navigated.
      case First(o)      => positional(o, env); walk(o, env, listCtx(ctx))
      case Last(o)       => positional(o, env); walk(o, env, listCtx(ctx))
      case Indexer(l, i) => positional(l, env); walk(l, env, listCtx(ctx)); walk(i, env, whole(ctx))
      // A named precision: the comparison is performed at that precision (LANG-INTERVAL-PRECISION).
      case Before(l, r, p)       => timing(Seq(l, r), p, env, ctx)
      case After(l, r, p)        => timing(Seq(l, r), p, env, ctx)
      case Overlaps(l, r, p)     => timing(Seq(l, r), p, env, ctx)
      case Includes(l, r, p)     => timing(Seq(l, r), p, env, ctx)
      case IncludedIn(l, r, p)   => timing(Seq(l, r), p, env, ctx)
      case Starts(l, r, p)       => timing(Seq(l, r), p, env, ctx)
      case Ends(l, r, p)         => timing(Seq(l, r), p, env, ctx)
      case SameAs(l, r, p)       => timing(Seq(l, r), p, env, ctx)
      case SameOrBefore(l, r, p) => timing(Seq(l, r), p, env, ctx)
      case SameOrAfter(l, r, p)  => timing(Seq(l, r), p, env, ctx)
      case DateFrom(o)                => walk(o, env, ctx.copy(use = Whole, precision = Some("Day")))
      case CalculateAgeAt(l, r, _)    => timing(Seq(l, r), Some("Day"), env, ctx)
      case DifferenceBetween(l, r, p) => timing(Seq(l, r), Some(p).filter(Precisions.contains), env, ctx)
      // These carry a precision through to their operands: an interval's ends, a point moved by a quantity.
      case Start(o)          => walk(o, env, ctx.copy(use = Whole))
      case End(o)            => walk(o, env, ctx.copy(use = Whole))
      case ToDateTimeExpr(o) => walk(o, env, ctx.copy(use = Whole))
      case Add(l, r)         => walk(l, env, ctx.copy(use = Whole)); walk(r, env, whole(ctx))
      case Subtract(l, r)    => walk(l, env, ctx.copy(use = Whole)); walk(r, env, whole(ctx))
      case i: IntervalExpr   => i.children.foreach(walk(_, env, ctx.copy(use = Whole)))
      case other             => other.children.foreach(walk(_, env, whole(ctx)))
    }

    def timing(operands: Seq[Expr], p: Option[String], env: Env, ctx: Ctx): Unit =
      operands.foreach(walk(_, env, ctx.copy(use = Whole, precision = p)))

    defines.foreach { case (name, body) => walk(body, Map.empty, Ctx(name, Whole, None)) }

    val demand = RetrieveDemand.analyze(lib, typeOf)
    val full = wholeTypes.toSet
    // The strictest need where the analysis can't tell: a demanded top-level field no traced path covers is read
    // whole, by no named define.
    demand.foreach {
      case (t, RetrieveDemand.Narrow(fields)) =>
        val heads = recs.get(t).map(_.keySet.map(_.takeWhile(_ != '.')).toSet).getOrElse(Set.empty[String])
        fields.filterNot(f => covers(heads, f) || f == "id").foreach { f =>
          navigate(Seq(At(t, t, "")), f).foreach { at =>
            val r = rec(at)
            r.precisions += None
            r.other = true
            r.whole = FhirModel.primitiveBase(at.fhirType).isEmpty
          }
        }
      case _ => ()
    }
    val retrieves = RetrieveCatalog.analyze(lib).retrieves.groupBy(_.resourceType)
    val types = (recs.keySet ++ retrieves.keySet ++ full).toSeq.sorted
    types.map { t =>
      val paths = recs.getOrElse(t, mutable.Map.empty).toSeq.sortBy(_._1).map { case (path, r) =>
        val temporal = navigate(Seq(At(t, t, "")), path).exists(a => Temporal.contains(a.fhirType))
        val precision =
          if (!temporal) None
          else if (r.precisions.contains(None) || r.precisions.isEmpty) Some("full")
          else Some(r.precisions.flatten.maxBy(Precisions.indexOf(_)))
        PathRead(path, r.defines.toSeq.sorted, r.positional, precision, r.whole, r.tests.toSeq, r.other)
      }
      val needs = retrieves.getOrElse(t, Nil).map(i => RetrieveNeed(i.define, i.codeProperty, i.codeFilter, i.dateProperty))
        .distinct
      t -> TypeNeeds(full.contains(t), paths, needs)
    }.toMap
  }
}
