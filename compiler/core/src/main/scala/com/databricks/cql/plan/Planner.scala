package com.databricks.cql.plan

import com.databricks.cql.error.UnsupportedNode
import com.databricks.cql.ir.{Case => CqlCase, _}
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.passes.{Schedule, TypeEncoding}
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.sema.TranslatorType
import com.databricks.cql.transpiler.emit.SqlExpr
import com.databricks.cql.transpiler.lower.SqlScalarForms

/** ARCH-PLAN-DAG: builds a library's logical plan. It is a pure function of the library: it emits nothing, plans each
  * IR node once (a node read twice, such as an inlined argument, is one plan node) and plans no define it does not
  * lower. A construct it does not plan yet fails the compile, naming it (EMIT-SQL-LOWERING-KEY).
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

  private[plan] def isNumeric(t: CqlType): Boolean = t match {
    case IntegerType | LongType | DecimalType => true
    case _                                    => false
  }
}

/** One planning of `lib`. `timesPlanned` counts the plannings of each IR node, for the check that each is one. */
final class Planner(lib: Library) {
  import Planner._

  private val typer = TypeEncoding.typer(TypeEncoding.ctxOf(lib))
  private val planned = new java.util.IdentityHashMap[Expr, Scalar]()
  val timesPlanned = new java.util.IdentityHashMap[Expr, Integer]()

  private val contextNames = lib.contexts.map(_.name).toSet
  private val defines: Seq[ExpressionDef] =
    Schedule.order(lib.statements.collect { case d: ExpressionDef => d }).filterNot(d => contextNames.contains(d.name))
  private val defineNames = defines.map(_.name).toSet

  lazy val library: LibraryPlan = LibraryPlan(defines.map { d =>
    val t = typeOf(d.expression)
    if (!isScalar(t))
      refuse(d.expression, s"define '${d.name}' has type ${t.show}, which the relational lowering does not lower yet")
    DefinePlan(d.name, coerce(scalar(d.expression), t, d.expression))
  })

  private def typeOf(e: Expr): CqlType = e.elmResultType.map(TranslatorType.of(_)).getOrElse(typer(e))

  private def refuse(e: Expr, why: String): Nothing =
    throw UnsupportedNode(e.elmType, s"the relational lowering does not lower ${e.elmType}: $why")

  /** The plan of `e`, built once per IR node. */
  def scalar(e: Expr): Scalar = {
    val hit = planned.get(e)
    if (hit != null) hit
    else {
      timesPlanned.put(e, Integer.valueOf(Option(timesPlanned.get(e)).map(_.intValue).getOrElse(0) + 1))
      val p = planOnce(e)
      planned.put(e, p)
      p
    }
  }

  /** `s` as a value of type `to`: a null takes the type, and a value of another type fails. */
  private def coerce(s: Scalar, to: CqlType, at: Expr): Scalar = (s, to) match {
    case _ if s.tpe == to                       => s
    case (Const(SqlExpr.Null, _), _)            => Const(SqlExpr.Cast(SqlExpr.Null, sqlTypeOf(to, at)), to)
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

    case If(c, t, f) => Op(ScalarOp.CaseWhen, Seq(scalar(c), branch(e, t), branch(e, f)), typeOf(e))
    case CqlCase(None, items, els) =>
      Op(ScalarOp.CaseWhen, items.flatMap(i => Seq(scalar(i.when), branch(e, i.thenExpr))) :+ branch(e, els), typeOf(e))
    // HL7 CQL 1.5.3 Reference, Conditional Operators, Case: with a comparand, an item matches when its value equals
    // the comparand.
    case CqlCase(Some(comparand), items, els) =>
      Op(ScalarOp.CaseWhen,
        items.flatMap(i => Seq(compare(ScalarOp.Equal, e, comparand, i.when), branch(e, i.thenExpr))) :+ branch(e, els),
        typeOf(e))
    // A single list operand is the list overload: its plan refuses the list.
    case Coalesce(args) => Op(ScalarOp.Coalesce, args.map(a => branch(e, a)), typeOf(e))

    case Convert(a, to) =>
      val (from, t) = (scalar(a).tpe, typeOf(e))
      if (!isScalar(t) || !(isScalar(from) || from == AnyType)) refuse(e, s"a conversion from ${from.show} to ${t.show}")
      Op(ScalarOp.Convert(to), Seq(scalar(a)), t)
    // An `As` to a scalar type keeps a value of that type and types a null.
    case As(a, _, _, Nil) if isScalar(typeOf(e)) => coerce(scalar(a), typeOf(e), a)

    case ExpressionRef(name, None) if defineNames.contains(name) => DefineValue(name, typeOf(e))

    case other => refuse(other, "not yet planned")
  }
}
