package com.databricks.cql.it

import com.databricks.cql.env.Config
import com.databricks.cql.ir.{AliasRef, Expr, ExpressionDef, IrNode, QueryLetRef}
import com.databricks.cql.passes.Optimize
import com.databricks.cql.plan.Planner
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner

/** ARCH-PLAN-DAG: over every corpus fixture and measure, the relational planner plans each IR node once. Each define is
  * planned in one planning of its library, and a define the planner refuses does not stop the rest. A query's alias
  * and `let` bindings are planned once too: every read of one is the plan its binding made. The spec needs no Spark
  * server. */
@RunWith(classOf[JUnitRunner])
final class PlanOnceSpec extends AnyFunSuite {

  Corpus.all.foreach { e =>
    test(s"plan once: ${e.label.takeWhile(_ != ':')} (ARCH-PLAN-DAG)") {
      val c = e.mk()
      val config = Differential.evalConfig(c.library).copy(lowering = Config.Lowering.Relational)
      val lib = Optimize.run(Differential.buildLibrary(c), config)
      val planner = new Planner(lib)
      val planned = planner.eachDefine.count(_._2.isRight)
      val counts = planner.timesPlanned
      // A list value may have a scalar plan (its array) and a relation plan (its rows): each is built once.
      val twice = Seq(counts -> "", planner.relsPlanned -> " as a relation").flatMap { case (m, how) =>
        scala.jdk.CollectionConverters.MapHasAsScala(m).asScala.collect {
          case (n, k) if k.intValue != 1 => s"${n.elmType} planned$how ${k.intValue} times"
        }
      }
      assert(twice.isEmpty, s"[${c.library}] ${twice.take(5).mkString("; ")}")
      // Every planned read of a binder is the binder's plan. A read reached twice is one plan node, so the reads of one
      // binder share one plan.
      // Binder names are unique within a define (ARCH-RESOLVED-NAMES), so the reads are grouped by define and name.
      val reads = lib.statements.collect { case d: ExpressionDef => d }.flatMap { d =>
        nodes(d.expression).collect { case r @ (_: AliasRef | _: QueryLetRef) if counts.containsKey(r) => d.name -> r }
      }
      reads.groupBy { case (d, r) => (d, nameOf(r)) }.foreach { case ((d, name), rs) =>
        val plans = rs.map { case (_, r) => planner.scalar(r) }.distinct
        assert(plans.size == 1, s"[${c.library}] in define '$d', $name has ${plans.size} plans")
      }
      info(s"${c.library}: $planned defines planned, ${counts.size} nodes, ${reads.size} binder reads")
    }
  }

  private def nameOf(e: Expr): String = e match {
    case AliasRef(n)    => "alias " + n
    case QueryLetRef(n) => "let " + n
    case other          => other.elmType
  }

  /** Every expression node under `e`, `e` included. */
  private def nodes(e: Expr): Seq[Expr] = e +: e.children.flatMap {
    case x: Expr => nodes(x)
    case _: IrNode => Nil
  }
}
