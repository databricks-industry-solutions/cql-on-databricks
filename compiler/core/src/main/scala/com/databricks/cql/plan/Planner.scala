package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{Case => CqlCase, _}
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.{Schedule, TypeEncoding}
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.sema.{FhirModel, TranslatorType}
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.lower.SqlScalarForms

/** ARCH-PLAN-DAG: builds a library's logical plan. It is a pure function of the library: it emits nothing, plans each
  * IR node once (a node read twice, such as an inlined argument, is one plan node) and plans no define it does not
  * lower. A construct it does not plan yet fails the compile, naming it (EMIT-SQL-LOWERING-KEY).
  *
  * A list a computation iterates is a relation ([[Rel]]), and a list define's value is its array. A query binds its
  * alias to the element of the relation it iterates. A query that reads a binder of an enclosing query is not planned
  * yet.
  *
  * ARCH-TYPE-DIRECTED-LOWER: a node's type is the translator's result type where Load kept one, else the IR typer's
  * (a node a pass built). Each operator takes its form from its operands' types. */
object Planner {
  def plan(lib: Library): LibraryPlan = new Planner(lib).library

  /** The scalar types the plan reads and writes so far. */
  private[plan] def isScalar(t: CqlType): Boolean = t match {
    case BooleanType | IntegerType | LongType | DecimalType | StringType => true
    case _                                                               => false
  }

  /** A FHIR resource or element type of the compiler's model, held as a struct. */
  private[plan] def isResource(t: CqlType): Boolean = t match {
    case NamedType(n) => FhirModel.isModeled(n)
    case _            => false
  }

  /** A value held as a struct: a FHIR type, in the compiler's model or not, or a tuple. */
  private[plan] def isStruct(t: CqlType): Boolean = t match {
    case _: NamedType | _: TupleType => true
    case _                           => false
  }

  /** A list of scalars or resources, or a scalar. */
  private[plan] def isValue(t: CqlType): Boolean = t match {
    case ListType(e) => isScalar(e) || e == AnyType || isResource(e)
    case other       => isScalar(other) || other == AnyType // a value of no known type is a null
  }

  /** FHIRHelpers' conversions of a FHIR primitive to its System value. */
  private val FhirPrimitiveConversions = Set("ToString", "ToBoolean", "ToInteger", "ToDecimal", "ToValue")

  private[plan] def isNumeric(t: CqlType): Boolean = t match {
    case IntegerType | LongType | DecimalType => true
    case _                                    => false
  }
}

/** One planning of `lib`. `timesPlanned` counts the finished plannings of each IR node, for the check that each is
  * one. */
final class Planner(lib: Library) {
  import Planner._

  private val typer = TypeEncoding.typer(TypeEncoding.ctxOf(lib))
  private val planned = new java.util.IdentityHashMap[Expr, Scalar]()
  private val plannedRel = new java.util.IdentityHashMap[Expr, Rel]()
  /** The query binders in scope while a query's clauses are planned: each alias and `let` to its value. */
  private var scope: Map[String, Scalar] = Map.empty
  val timesPlanned = new java.util.IdentityHashMap[Expr, Integer]()

  private val contextNames = lib.contexts.map(_.name).toSet
  private val defines: Seq[ExpressionDef] =
    Schedule.order(lib.statements.collect { case d: ExpressionDef => d }).filterNot(d => contextNames.contains(d.name))
  private val defineNames = defines.map(_.name).toSet
  /** The list defines stored as rows. */
  private val rowsDefines = defines.filter(d => typeOf(d.expression) match {
    case ListType(e) => isResource(e)
    case _           => false
  }).map(_.name).toSet

  lazy val library: LibraryPlan = LibraryPlan(defines.map(define))

  /** Each define's plan, or the construct that refused it. Every define is planned, so a refusal in one does not stop
    * the rest. */
  def eachDefine: Seq[(String, Either[UnsupportedNode, DefinePlan])] =
    defines.map(d => d.name -> (try Right(define(d)) catch { case u: UnsupportedNode => Left(u) }))

  private def define(d: ExpressionDef): DefinePlan = {
    val t = typeOf(d.expression)
    if (!isValue(t))
      refuse(d.expression, s"define '${d.name}' has type ${t.show}, which the relational lowering does not lower yet")
    t match {
      case ListType(e) if isResource(e) => RowsDefine(d.name, rel(d.expression))
      case ListType(_)                  => ValueDefine(d.name, array(rel(d.expression)))
      case _                            => ValueDefine(d.name, coerce(scalar(d.expression), t, d.expression))
    }
  }

  private def typeOf(e: Expr): CqlType = e.elmResultType.map(TranslatorType.of(_)).getOrElse(typer(e))

  private def refuse(e: Expr, why: String): Nothing =
    throw UnsupportedNode(e.elmType, s"the relational lowering does not lower ${e.elmType}: $why")

  /** The plan of `e`, built once per IR node. */
  def scalar(e: Expr): Scalar = once(planned, e)(planOnce(e))

  /** The relation of list `e`, built once per IR node. */
  def rel(e: Expr): Rel = once(plannedRel, e)(relOnce(e))

  private def once[P](memo: java.util.IdentityHashMap[Expr, P], e: Expr)(build: => P): P = {
    val hit = memo.get(e)
    if (hit != null) hit
    else {
      val p = build
      timesPlanned.put(e, Integer.valueOf(Option(timesPlanned.get(e)).map(_.intValue).getOrElse(0) + 1))
      memo.put(e, p)
      p
    }
  }

  /** The element type of list `e`. */
  private def elementOf(e: Expr): CqlType = typeOf(e) match {
    case ListType(t) if isScalar(t) || t == AnyType || isResource(t) => t
    case t => refuse(e, s"a list of type ${t.show}")
  }

  /** A list's value as an array: the array a relation unnests, or its rows nested. */
  private def array(r: Rel): Scalar = r match {
    case Rel.Unnest(list, _) => list
    case _                   => Reduce(Reduction.Nest, r, Nil, ListType(r.elem))
  }

  /** A reduction of list `list` to one value per subject. A list that reads an enclosing query's binder is
    * correlated, which is not planned yet. */
  private def reduce(kind: Reduction, e: Expr, list: Expr, tpe: CqlType, args: Scalar*): Scalar = {
    val r = rel(list)
    if (r.free.nonEmpty) refuse(e, s"a list that reads the enclosing query's ${r.free.mkString(", ")}")
    Reduce(kind, r, args, tpe)
  }

  private def isList(e: Expr): Boolean = typeOf(e).isInstanceOf[ListType]

  /** The relation of list `e`. */
  private def relOnce(e: Expr): Rel = e match {
    case ListExpr(elems) =>
      val t = elementOf(e)
      Rel.Unnest(MakeList(elems.map(x => coerce(scalar(x), t, x)), ListType(t)), t)
    case ExpressionRef(name, None) if rowsDefines.contains(name) => Rel.Rows(name, elementOf(e))
    case ExpressionRef(name, None) if defineNames.contains(name) => Rel.Unnest(DefineValue(name, typeOf(e)), elementOf(e))
    // DATA-RETRIEVER: a retrieve is a scan of its type, filtered by its codes (LANG-TERMINOLOGY) and profile
    // (LANG-RETRIEVE-PROFILE). A date filter on it is not planned yet.
    case r: Retrieve =>
      if (r.dateRange.isDefined || r.periodScanFilter.isDefined) refuse(r, "a retrieve with a date filter")
      r.codes.foreach {
        case ValueSetRef(_, None) | ToList(ValueSetRef(_, None)) | CodeRef(_, None) | ToList(CodeRef(_, None)) => ()
        case other => refuse(r, s"a retrieve filtered by a ${other.elmType}")
      }
      Rel.Scan(r, elementOf(e))
    case NullExpr() | As(NullExpr(), _, _, _) =>
      val t = elementOf(e)
      Rel.Unnest(Const(SqlExpr.Cast(SqlExpr.Null, s"ARRAY<${sqlTypeOf(t, e)}>"), ListType(t)), t)
    case As(a, _, _, Nil) if isList(a) && elementOf(a) == elementOf(e) => rel(a)
    case Distinct(a) if isScalar(elementOf(a)) => Rel.Distinct(rel(a))
    // HL7 CQL 1.5.3 Reference, List Operators, Union: the distinct elements of both, a null list read as empty.
    case Union(a, b) if isScalar(elementOf(e)) =>
      val t = elementOf(e)
      Rel.Distinct(Rel.Concat(coerceRel(rel(a), t, a), coerceRel(rel(b), t, b), t))
    // HL7 CQL 1.5.3 Reference, Type Operators, ToList: a null gives an empty list, a value a list of it.
    case ToList(a) =>
      val t = elementOf(e)
      val one = Rel.Unnest(MakeList(Seq(coerce(scalar(a), t, a)), ListType(t)), t)
      Rel.Filter(one, "$toList", Op(ScalarOp.Not, Seq(Op(ScalarOp.IsNull, Seq(Element("$toList", t)), BooleanType)),
        BooleanType))
    case q: Query if q.sources.size == 1 && isList(q.sources.head.expr) => queryRel(q)
    case other => refuse(other, "a list not yet planned")
  }

  /** `r` with elements of type `t`. */
  private def coerceRel(r: Rel, t: CqlType, at: Expr): Rel =
    if (r.elem == t || r.elem == AnyType) r
    else refuse(at, s"a list of ${r.elem.show} where a list of ${t.show} is expected")

  /** `body` planned with `binds` in scope. */
  private def within[A](binds: (String, Scalar)*)(body: => A): A = {
    val saved = scope
    scope = scope ++ binds
    try body finally scope = saved
  }

  /** LANG-QUERY: a query over one list. `where` filters (LANG-QUERY-WHERE), `let` binds values in the alias's scope
    * (LANG-QUERY-LET), `return` maps and, unless `return all`, keeps distinct values, and `sort` orders
    * (LANG-QUERY-SORT). */
  private def queryRel(q: Query): Rel = {
    if (q.relationships.nonEmpty) refuse(q, "a query with a with or without clause")
    if (q.aggregate.isDefined) refuse(q, "a query with an aggregate clause")
    val src = q.sources.head
    val input = rel(src.expr)
    val x = src.alias
    within(x -> Element(x, input.elem)) {
      val lets = q.lets.foldLeft(Seq.empty[(String, Scalar)]) { (acc, l) =>
        acc :+ (l.identifier -> within(acc: _*)(scalar(l.expr)))
      }
      within(lets: _*) {
        val filtered = q.where.fold(input)(w => Rel.Filter(input, x, coerce(scalar(w), BooleanType, w)))
        val returned = q.returnExpr.fold(filtered) { r =>
          val t = elementOf(q) // the query's type is the list of what it returns
          val mapped = Rel.Map(filtered, x, coerce(scalar(r), t, r), t)
          if (q.returnDistinct) Rel.Distinct(mapped) else mapped
        }
        if (q.sort.isEmpty) returned
        else {
          // A sort after a return orders the returned values; one without orders the source's elements.
          val b = if (q.returnExpr.isDefined) "$sort" else x
          val self = Element(b, returned.elem)
          val keys = q.sort.map {
            case SortItem(dir, None, None) => SortKey(self, dir == "asc")
            case SortItem(dir, Some(k), None) =>
              SortKey(within("$this" -> self)(coerceSortKey(scalar(k), k)), dir == "asc")
            case SortItem(_, _, Some(path)) => refuse(q, s"a sort by the field $path")
          }
          Rel.Sort(returned, b, keys)
        }
      }
    }
  }

  private def coerceSortKey(k: Scalar, at: Expr): Scalar =
    if (isScalar(k.tpe) || k.tpe == AnyType) k else refuse(at, s"a sort key of type ${k.tpe.show}")

  /** `s` as a value of type `to`: a null takes the type, and a value of another type fails. */
  private def coerce(s: Scalar, to: CqlType, at: Expr): Scalar = (s, to) match {
    case (Const(SqlExpr.Null, _), _)            => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(to, at)), to)
    case _ if s.tpe == to                       => s
    case (Const(SqlExpr.Cast(SqlExpr.Null, _), _), _) => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(to, at)), to)
    case _ if s.tpe == AnyType && isScalar(to)  => s
    case _ => refuse(at, s"a ${s.tpe.show} where a ${to.show} is expected")
  }

  private def sqlTypeOf(t: CqlType, at: Expr): String = t match {
    case BooleanType => "BOOLEAN"
    case IntegerType => "INT"
    case LongType    => "BIGINT"
    case DecimalType => "DECIMAL(28,8)"
    case StringType  => "STRING"
    case AnyType     => "STRING"
    case other       => refuse(at, s"a null of type ${other.show}")
  }

  private def op(o: ScalarOp, e: Expr, args: Expr*): Scalar = Op(o, args.map(scalar), typeOf(e))

  /** A comparison or equivalence of two operands of one scalar type. */
  private def compare(o: ScalarOp, e: Expr, a: Expr, b: Expr): Scalar = {
    val (sa, sb) = (scalar(a), scalar(b))
    val t = if (sa.tpe == AnyType) sb.tpe else sa.tpe
    if (!isScalar(t) && t != AnyType) refuse(e, s"a comparison of ${t.show} values")
    Op(o, Seq(coerce(sa, t, a), coerce(sb, t, b)), BooleanType)
  }

  private def arithmetic(o: ScalarOp, e: Expr, args: Expr*): Scalar = {
    val t = typeOf(e)
    if (!isNumeric(t)) refuse(e, s"arithmetic giving ${t.show}")
    Op(o, args.map(a => coerce(scalar(a), t, a)), t)
  }

  /** Operator `o` giving a `out`, over `args`, each a value of its type: a null takes the type, and a value of another
    * type fails. */
  private def typed(o: ScalarOp, out: CqlType, args: (Expr, CqlType)*): Scalar =
    Op(o, args.map { case (a, t) => coerce(scalar(a), t, a) }, out)

  /** TYPE-FHIR-MODEL: element `path` of `src`. A FHIR primitive is its value, so its `value` is itself. The element's
    * type is the translator's, else the FHIR model's for the source's type. */
  private def property(e: Expr, src: Scalar, path: String): Scalar = src.tpe match {
    case t if path == "value" && isScalar(t) => src
    case NamedType(n) if path == "value" && FhirModel.primitiveType(n).exists(isScalar) =>
      coerceAny(src, FhirModel.primitiveType(n).get)
    case t if isStruct(t) =>
      val modeled = t match {
        case NamedType(n) => path.split('.').foldLeft(Option(NamedType(n): CqlType)) {
          case (Some(NamedType(m)), seg) => FhirModel.navType(m, seg)
          case _                         => None
        }
        case _ => None
      }
      val tpe = typeOf(e) match {
        case AnyType => modeled.getOrElse(AnyType)
        case known   => known
      }
      Op(ScalarOp.Field(path), Seq(src), tpe)
    case t => refuse(e, s"the property $path of a ${t.show}")
  }

  /** `s`, read as a value of type `t`. */
  private def coerceAny(s: Scalar, t: CqlType): Scalar = s match {
    case Op(o, args, _)    => Op(o, args, t)
    case Element(a, _)     => Element(a, t)
    case other             => other
  }

  /** `Floor`, `Ceiling` or `Truncate` of a number, giving an Integer. */
  private def toInteger(o: ScalarOp, e: Expr, a: Expr): Scalar = {
    val t = scalar(a).tpe
    if (!isNumeric(t) && t != AnyType) refuse(e, s"${e.elmType} of a ${t.show}")
    Op(o, Seq(coerce(scalar(a), if (t == AnyType) DecimalType else t, a)), IntegerType)
  }

  /** `Predecessor` or `Successor` of an Integer or a Decimal. */
  private def step(o: ScalarOp, e: Expr, a: Expr): Scalar = {
    val t = typeOf(e)
    if (t != IntegerType && t != DecimalType) refuse(e, s"${e.elmType} of a ${t.show}")
    Op(o, Seq(coerce(scalar(a), t, a)), t)
  }

  /** The branches of a conditional, each as a value of the conditional's type. */
  private def branch(e: Expr, b: Expr): Scalar = {
    val t = typeOf(e)
    if (!isScalar(t)) refuse(e, s"a conditional giving ${t.show}")
    coerce(scalar(b), t, b)
  }

  private def planOnce(e: Expr): Scalar = e match {
    case NullExpr()     => Const(SqlExpr.Null, AnyType)
    case l: Literal     =>
      val t = typeOf(l)
      if (!isScalar(t)) refuse(l, s"a ${t.show} literal")
      Const(SqlScalarForms.literal(l), t)

    // LANG-3VL: SQL's three-valued logic is CQL's (EVAL-3VL-VIA-SQL).
    case And(a, b)      => op(ScalarOp.And, e, a, b)
    case Or(a, b)       => op(ScalarOp.Or, e, a, b)
    case Not(a)         => op(ScalarOp.Not, e, a)
    case Xor(a, b)      => op(ScalarOp.Xor, e, a, b)
    case Implies(a, b)  => op(ScalarOp.Implies, e, a, b)
    case IsTrue(a)      => op(ScalarOp.IsTrue, e, a)
    case IsFalse(a)     => op(ScalarOp.IsFalse, e, a)
    case IsNull(a)      =>
      val t = scalar(a).tpe
      if (!isScalar(t) && t != AnyType) refuse(e, s"a null test of a ${t.show}")
      op(ScalarOp.IsNull, e, a)

    case Equal(a, b)          => compare(ScalarOp.Equal, e, a, b)
    case NotEqual(a, b)       => compare(ScalarOp.NotEqual, e, a, b)
    case Equivalent(a, b)     => compare(ScalarOp.Equivalent, e, a, b)
    case Less(a, b)           => compare(ScalarOp.Less, e, a, b)
    case Greater(a, b)        => compare(ScalarOp.Greater, e, a, b)
    case LessOrEqual(a, b)    => compare(ScalarOp.LessOrEqual, e, a, b)
    case GreaterOrEqual(a, b) => compare(ScalarOp.GreaterOrEqual, e, a, b)

    case Add(a, b)             => arithmetic(ScalarOp.Add, e, a, b)
    case Subtract(a, b)        => arithmetic(ScalarOp.Subtract, e, a, b)
    case Multiply(a, b)        => arithmetic(ScalarOp.Multiply, e, a, b)
    case Divide(a, b)          => arithmetic(ScalarOp.Divide, e, a, b)
    case Modulo(a, b)          => arithmetic(ScalarOp.Modulo, e, a, b)
    case TruncatedDivide(a, b) => arithmetic(ScalarOp.TruncatedDivide, e, a, b)
    case Negate(a)             => arithmetic(ScalarOp.Negate, e, a)
    case Abs(a)                => arithmetic(ScalarOp.Abs, e, a)

    case Power(a, b)  => arithmetic(ScalarOp.Power, e, a, b)
    case Exp(a)       => arithmetic(ScalarOp.Exp, e, a)
    case Ln(a)        => arithmetic(ScalarOp.Ln, e, a)
    case Log(a, b)    => arithmetic(ScalarOp.Log, e, a, b)
    case Floor(a)     => toInteger(ScalarOp.Floor, e, a)
    case Ceiling(a)   => toInteger(ScalarOp.Ceiling, e, a)
    case Truncate(a)  => toInteger(ScalarOp.Truncate, e, a)
    case Round(a, precision) =>
      val scale = precision match {
        case None                      => 0
        case Some(Literal(_, Some(p))) => p.toInt
        case Some(p)                   => refuse(p, "a Round precision that is not a literal")
      }
      arithmetic(ScalarOp.Round(scale), e, a)
    case Predecessor(a) => step(ScalarOp.Predecessor, e, a)
    case Successor(a)   => step(ScalarOp.Successor, e, a)
    case MinValue(t) => Const(SqlScalarForms.numberBound(t, min = true).getOrElse(refuse(e, s"MinValue of $t")), typeOf(e))
    case MaxValue(t) => Const(SqlScalarForms.numberBound(t, min = false).getOrElse(refuse(e, s"MaxValue of $t")), typeOf(e))
    // HL7 CQL 1.5.3 Reference, Arithmetic Operators, Precision: the number of digits after a Decimal's point. Only a
    // literal's is known.
    case Precision(l @ Literal(_, Some(raw))) if typeOf(l) == DecimalType =>
      Const(SqlExpr.int(raw.dropWhile(_ != '.').drop(1).count(_.isDigit)), IntegerType)

    case If(c, t, f) => Op(ScalarOp.CaseWhen, Seq(scalar(c), branch(e, t), branch(e, f)), typeOf(e))
    case CqlCase(None, items, els) =>
      Op(ScalarOp.CaseWhen, items.flatMap(i => Seq(scalar(i.when), branch(e, i.thenExpr))) :+ branch(e, els), typeOf(e))
    // HL7 CQL 1.5.3 Reference, Conditional Operators, Case: with a comparand, an item matches when its value equals
    // the comparand.
    case CqlCase(Some(comparand), items, els) =>
      Op(ScalarOp.CaseWhen,
        items.flatMap(i => Seq(compare(ScalarOp.Equal, e, comparand, i.when), branch(e, i.thenExpr))) :+ branch(e, els),
        typeOf(e))
    // HL7 CQL 1.5.3 Reference, Nullological Operators, Coalesce: one list operand gives its first value that is not
    // null.
    case Coalesce(Seq(a)) if isList(a) => reduce(Reduction.FirstNotNull, e, a, elementOf(a))
    case Coalesce(args) => Op(ScalarOp.Coalesce, args.map(a => branch(e, a)), typeOf(e))

    // LANG-STRING: the string operators over String operands. Length of a list is a list operator.
    case Upper(a)         => typed(ScalarOp.Upper, StringType, a -> StringType)
    case Lower(a)         => typed(ScalarOp.Lower, StringType, a -> StringType)
    case Length(a) if typeOf(a) == StringType || typeOf(a) == AnyType =>
      typed(ScalarOp.Length, IntegerType, a -> StringType)
    case StartsWith(a, b) => typed(ScalarOp.StartsWith, BooleanType, a -> StringType, b -> StringType)
    case EndsWith(a, b)   => typed(ScalarOp.EndsWith, BooleanType, a -> StringType, b -> StringType)
    case Substring(s, start, length) =>
      typed(ScalarOp.Substring, StringType, Seq(s -> StringType, start -> IntegerType) ++ length.map(_ -> IntegerType): _*)
    case PositionOf(p, s) => typed(ScalarOp.PositionOf, IntegerType, p -> StringType, s -> StringType)
    case Concatenate(ps)  => typed(ScalarOp.Concatenate, StringType, ps.map(_ -> StringType): _*)

    case Convert(a, to) =>
      val (from, t) = (scalar(a).tpe, typeOf(e))
      if (!isScalar(t) || !(isScalar(from) || from == AnyType)) refuse(e, s"a conversion from ${from.show} to ${t.show}")
      Op(ScalarOp.Convert(to), Seq(scalar(a)), t)
    // An `As` to a scalar type keeps a value of that type and types a null.
    case As(a, _, _, Nil) if isScalar(typeOf(e)) => coerce(scalar(a), typeOf(e), a)

    case ExpressionRef(name, None) if defineNames.contains(name) && !isList(e) => DefineValue(name, typeOf(e))
    case ExpressionRef(name, None) if contextNames.contains(name) => Context(name, typeOf(e))
    // TYPE-FHIR-MODEL: a FHIR primitive is its value, so its `value` is itself, and FHIRHelpers' conversion of one
    // to a System type reads it as it is.
    case FunctionRef(fn, Some("FHIRHelpers"), Seq(a), _) if FhirPrimitiveConversions.contains(fn) && isScalar(scalar(a).tpe) =>
      scalar(a)
    case Property(Some(src), _, path) => property(e, scalar(src), path)
    case Property(None, Some(alias), path) =>
      property(e, scope.getOrElse(alias, refuse(e, s"the alias $alias outside the query that binds it")), path)
    case AliasRef(name)    => scope.getOrElse(name, refuse(e, s"the alias $name outside the query that binds it"))
    case QueryLetRef(name) => scope.getOrElse(name, refuse(e, s"the let $name outside the query that binds it"))

    // LANG-LIST: list operators that give one value. HL7 CQL 1.5.3 Reference, List Operators.
    case Exists(a)       => reduce(Reduction.Exists, e, a, BooleanType)
    case Count(a)        => reduce(Reduction.Count, e, a, IntegerType)
    case First(a)        => reduce(Reduction.First, e, a, elementOf(a))
    case Last(a)         => reduce(Reduction.Last, e, a, elementOf(a))
    case SingletonFrom(a) => reduce(Reduction.Singleton, e, a, elementOf(a))
    case Indexer(a, i) if isList(a) => reduce(Reduction.At, e, a, elementOf(a), coerce(scalar(i), IntegerType, i))
    case In(x, a) if isList(a) => reduce(Reduction.Contains, e, a, BooleanType, coerce(scalar(x), elementOf(a), x))
    case AggregateFunction(op, a) =>
      val kind = op match {
        case AggregateOp.Sum     => Reduction.Sum
        case AggregateOp.Min     => Reduction.Min
        case AggregateOp.Max     => Reduction.Max
        case AggregateOp.Avg     => Reduction.Avg
        case AggregateOp.AllTrue => Reduction.AllTrue
        case AggregateOp.AnyTrue => Reduction.AnyTrue
        case other               => refuse(e, s"the aggregate ${other.elmType}")
      }
      val t = typeOf(e)
      if (!isScalar(t)) refuse(e, s"${op.elmType} giving ${t.show}")
      reduce(kind, e, a, t)

    // LANG-QUERY: a query over one value is that value, null when `where` drops it.
    case q: Query if q.sources.size == 1 && !isList(q.sources.head.expr) && q.relationships.isEmpty &&
        q.aggregate.isEmpty && q.sort.isEmpty =>
      val src = q.sources.head
      val t = typeOf(e)
      if (!isScalar(t)) refuse(e, s"a query over one value giving ${t.show}")
      within(src.alias -> scalar(src.expr)) {
        val lets = q.lets.foldLeft(Seq.empty[(String, Scalar)]) { (acc, l) =>
          acc :+ (l.identifier -> within(acc: _*)(scalar(l.expr)))
        }
        within(lets: _*) {
          val value = coerce(scalar(q.returnExpr.getOrElse(AliasRef(src.alias))), t, e)
          q.where.fold(value) { w =>
            Op(ScalarOp.CaseWhen, Seq(coerce(scalar(w), BooleanType, w), value, Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(t, e)), t)), t)
          }
        }
      }

    case other => refuse(other, "not yet planned")
  }
}
