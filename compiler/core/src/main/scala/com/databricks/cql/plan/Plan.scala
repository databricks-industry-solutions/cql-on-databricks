package com.databricks.cql.plan

import com.databricks.cql.ir.CqlType
import com.databricks.cql.transpiler.emit.SqlExpr

/** ARCH-PLAN-DAG: the relational lowering's logical plan. Each node is an immutable value whose identity is its kind,
  * its parameters and its children, so two equal nodes are one node. The plan holds no statement, no encoding choice
  * and no cut: `PlanEmit` writes SQL from the finished plan. */
sealed trait Scalar {
  /** The node's CQL type, the translator's where it gave one (ARCH-TYPE-DIRECTED-LOWER). */
  def tpe: CqlType
}

object Scalar {
  /** A literal, already in the value encoding (`SqlScalarForms.literal`). A null literal carries its expected type. */
  final case class Const(sql: SqlExpr, tpe: CqlType) extends Scalar

  /** The value of scalar define `name` for the subject being evaluated. */
  final case class DefineValue(name: String, tpe: CqlType) extends Scalar

  /** Operator `op` over `args`. */
  final case class Op(op: ScalarOp, args: Seq[Scalar], tpe: CqlType) extends Scalar
}

/** The scalar operators of the plan. Each has one SQL form, in `PlanEmit`. */
sealed trait ScalarOp

object ScalarOp {
  case object And extends ScalarOp
  case object Or extends ScalarOp
  case object Not extends ScalarOp
  case object Xor extends ScalarOp
  case object Implies extends ScalarOp
  case object IsTrue extends ScalarOp
  case object IsFalse extends ScalarOp
  case object IsNull extends ScalarOp
  case object Equal extends ScalarOp
  case object NotEqual extends ScalarOp
  case object Equivalent extends ScalarOp
  case object Less extends ScalarOp
  case object Greater extends ScalarOp
  case object LessOrEqual extends ScalarOp
  case object GreaterOrEqual extends ScalarOp
  case object Add extends ScalarOp
  case object Subtract extends ScalarOp
  case object Multiply extends ScalarOp
  case object Divide extends ScalarOp
  case object Modulo extends ScalarOp
  case object TruncatedDivide extends ScalarOp
  case object Negate extends ScalarOp
  case object Abs extends ScalarOp
  /** The first operand that is not null. */
  case object Coalesce extends ScalarOp
  /** `args` are condition 1, value 1, condition 2, value 2, and so on, then the value when no condition is true. */
  case object CaseWhen extends ScalarOp
  /** A conversion to CQL type `to` (`{urn:hl7-org:elm-types:r1}Decimal`). */
  final case class Convert(to: String) extends ScalarOp
}

/** A define the plan computes once per subject. */
final case class DefinePlan(name: String, value: Scalar)

/** A library's plan: its defines in dependency order. */
final case class LibraryPlan(defines: Seq[DefinePlan])
