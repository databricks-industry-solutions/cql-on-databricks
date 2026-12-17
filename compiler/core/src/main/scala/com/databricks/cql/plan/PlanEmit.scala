package com.databricks.cql.plan

import com.databricks.cql.ir.{CqlType, Library}
import com.databricks.cql.ir.CqlType._
import com.databricks.cql.plan.Scalar._
import com.databricks.cql.spark.SystemColumns
import com.databricks.cql.transpiler.emit.{SqlExpr, SqlNames, SqlRel, SqlScript, SqlStmt}
import com.databricks.cql.transpiler.emit.SqlExpr._
import com.databricks.cql.transpiler.lower.{SqlEvalEnv, SqlScalarForms, SqlSites}
import com.databricks.cql.transpiler.lower.SqlFrameLowering.SqlLoweredLibrary
import com.databricks.cql.transpiler.lower.SqlScalarForms._

import scala.collection.mutable

/** ARCH-PLAN-DAG: writes the SQL of a finished [[LibraryPlan]]. The subjects are the base view, as for every
  * lowering. Each define is a view of one row per subject: its value as `__val`, over the base view joined flat to
  * each define it reads. The result has the encoding every reader expects (`SqlLoweredLibrary`). */
object PlanEmit {

  private val Base = "__b"

  def emit(plan: LibraryPlan, lib: Library, env: SqlEvalEnv, target: Option[String]): SqlLoweredLibrary = {
    val prefix = env.config.objectPrefix
    val base = SqlSites.baseView(prefix)
    val stmts = mutable.ArrayBuffer[SqlStmt](SqlStmt.CreateView(base, SqlSites.baseRel(env, lib)))
    plan.defines.foreach { d =>
      val reads = definesRead(d.value)
      val from = reads.foldLeft(SqlRel.AliasRel(SqlRel.TableRef(base), Base): SqlRel) { (acc, r) =>
        SqlRel.Join(acc, SqlRel.AliasRel(SqlRel.TableRef(SqlNames.obj(r, prefix)), alias(r)), SqlRel.JoinKind.LeftOuter,
          using = Seq(SystemColumns.SubjectId))
      }
      stmts += SqlStmt.CreateView(SqlNames.obj(d.name, prefix), SqlRel.Select(
        Seq(SqlRel.Proj(Col(SystemColumns.SubjectId)), SqlRel.Proj(sql(d.value), Some(SystemColumns.Val))), from))
    }
    val tgt = target.orElse(plan.defines.lastOption.map(_.name)).map(SqlNames.obj(_, prefix)).getOrElse(base)
    SqlLoweredLibrary(SqlScript(stmts.toSeq, tgt), plan.defines.map(_.name), objectPrefix = prefix,
      valueTypes = plan.defines.map(d => d.name -> d.value.tpe).toMap)
  }

  /** The alias a define read is joined under. */
  private def alias(define: String): String = "__d_" + SqlNames.sanitize(define)

  /** The defines `s` reads, each once, in first-read order. */
  private def definesRead(s: Scalar): Seq[String] = s match {
    case DefineValue(n, _) => Seq(n)
    case Op(_, args, _)    => args.flatMap(definesRead).distinct
    case _: Const          => Nil
  }

  /** The SQL of `s`. Each operator's form follows the HL7 CQL 1.5.3 Reference, through the forms every lowering
    * shares (`SqlScalarForms`). */
  private def sql(s: Scalar): SqlExpr = s match {
    case Const(c, _)       => c
    case DefineValue(n, _) => Field(Col(alias(n)), SystemColumns.Val)
    case Op(op, args, _)   =>
      lazy val a = sql(args(0))
      lazy val b = sql(args(1))
      op match {
        case ScalarOp.And             => a && b
        case ScalarOp.Or              => a || b
        case ScalarOp.Not             => !a
        case ScalarOp.Xor             => xor(a, b)
        case ScalarOp.Implies         => !a || b
        case ScalarOp.IsTrue          => a <=> bool(true)
        case ScalarOp.IsFalse         => a <=> bool(false)
        case ScalarOp.IsNull          => a.isNull
        case ScalarOp.Equal           => a === b
        case ScalarOp.NotEqual        => a =!= b
        // LANG-EQUIV: String case and whitespace insensitive, Decimal to 2 places, never null.
        case ScalarOp.Equivalent      => equivAt(equivalenceType(args(0).tpe, args(1).tpe))(a, b)
        case ScalarOp.Less            => a < b
        case ScalarOp.Greater         => a > b
        case ScalarOp.LessOrEqual     => a <= b
        case ScalarOp.GreaterOrEqual  => a >= b
        case ScalarOp.Add             => a + b
        case ScalarOp.Subtract        => a - b
        case ScalarOp.Multiply        => a * b
        case ScalarOp.Divide          => divide(a, b)
        case ScalarOp.Modulo          => modulo(a, b)
        case ScalarOp.TruncatedDivide => truncatedDivide(a, b)
        case ScalarOp.Negate          => Prefix("-", a)
        case ScalarOp.Abs             => Call("abs", Seq(a))
        case ScalarOp.Coalesce        => Call("coalesce", args.map(sql))
        case ScalarOp.CaseWhen        =>
          val parts = args.map(sql)
          SqlExpr.Case(parts.init.grouped(2).map(p => p(0) -> p(1)).toSeq, Some(parts.last))
        case ScalarOp.Convert(to)     => SqlScalarForms.castScalar(a, to)
      }
  }

  private def equivalenceType(a: CqlType, b: CqlType): CqlType =
    if (a == StringType && b == StringType) StringType
    else if (a == DecimalType || b == DecimalType) DecimalType
    else a
}
